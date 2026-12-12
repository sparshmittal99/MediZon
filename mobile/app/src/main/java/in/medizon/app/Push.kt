package `in`.medizon.app

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Firebase Cloud Messaging, configured from firebase.properties. Everything is a no-op when it's blank. */
object Push {
    private const val TAG = "MediZonPush"
    private const val WORK = "medizon-push-token"

    val configured: Boolean
        get() = BuildConfig.FIREBASE_API_KEY.isNotBlank() && BuildConfig.FIREBASE_APP_ID.isNotBlank() &&
            BuildConfig.FIREBASE_PROJECT_ID.isNotBlank() && BuildConfig.FIREBASE_SENDER_ID.isNotBlank()

    fun init(c: Context) {
        if (!configured) return
        try {
            if (FirebaseApp.getApps(c).isEmpty()) {
                FirebaseApp.initializeApp(
                    c,
                    FirebaseOptions.Builder()
                        .setApiKey(BuildConfig.FIREBASE_API_KEY)
                        .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                        .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                        .setGcmSenderId(BuildConfig.FIREBASE_SENDER_ID)
                        .build()
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Firebase init failed; push disabled", e)
        }
    }

    private fun ready(c: Context) = configured && FirebaseApp.getApps(c).isNotEmpty()

    /** Fetch the FCM token and send it if it changed / was never sent ([force] = always send). */
    fun ensureToken(c: Context, force: Boolean = false) {
        if (!ready(c) || !Store.isLinked(c)) return
        val app = c.applicationContext
        try {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (!token.isNullOrBlank() && (force || token != Store.lastPushToken(app))) send(app, token)
            }.addOnFailureListener { Log.w(TAG, "getToken failed", it) }
        } catch (e: Exception) {
            Log.w(TAG, "getToken failed", e)
        }
    }

    /** Queue POST /api/app/push-token (retried until there is a network). */
    fun send(c: Context, token: String) {
        if (!Store.isLinked(c)) return
        val req = OneTimeWorkRequestBuilder<PushTokenWorker>()
            .setInputData(workDataOf("token" to token))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(c).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * Called by unlink() before the sync token is cleared: tell the server to forget this device
     * (best effort, own thread), and drop the FCM token.
     */
    fun forget(c: Context, syncToken: String?) {
        WorkManager.getInstance(c).cancelUniqueWork(WORK)
        Store.setLastPushToken(c, null)
        if (syncToken != null) {
            val app = c.applicationContext
            Thread {
                try { Api.postPushToken(app, syncToken, "") } catch (e: Exception) { }
            }.start()
        }
        if (ready(c)) {
            try { FirebaseMessaging.getInstance().deleteToken() } catch (e: Exception) { }
        }
    }
}

class PushTokenWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val token = inputData.getString("token") ?: return@withContext Result.success()
        val sync = Store.token(c) ?: return@withContext Result.success()
        val res = try {
            Api.postPushToken(c, sync, token)
        } catch (e: IOException) {
            return@withContext if (runAttemptCount < 8) Result.retry() else Result.failure()
        }
        when {
            res.code in 200..299 -> { Store.setLastPushToken(c, token); Result.success() }
            res.code == 401 || res.code == 403 -> { Sync.unlink(c); Result.success() }
            res.code in 400..499 -> Result.failure()
            else -> if (runAttemptCount < 8) Result.retry() else Result.failure()
        }
    }
}

/**
 * The "new app version" push with automatic updates on: download it now and install it if MediZon isn't open (else
 * when it's left). If it can't be downloaded, the usual notification is shown instead.
 */
class AutoUpdateWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val c = applicationContext
        val ok = try {
            val newer = Updater.fetchNewer(c) ?: return@withContext Result.success()
            Updater.prepareSilently(c, newer)
        } catch (e: Exception) { false }
        if (!ok) {
            if (runAttemptCount < 2) return@withContext Result.retry()
            Notifications.push(c, inputData.getString("nid") ?: "app-update", inputData.getString("title") ?: "MediZon app update",
                inputData.getString("body") ?: "Tap to update the app.", MainActivity.UPDATE_PATH)
        }
        Result.success()
    }
}

/** Receives data-only FCM messages and FCM token changes. */
class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        if (Store.isLinked(this)) Push.send(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val d = message.data
        if (d.isEmpty()) return
        // A dose was marked (here, on another phone, the website or by the assistant): stop it here too, and show
        // "Dose taken · Metformin" on every phone (on the one that answered it replaces its own, quietly).
        if (d["type"] == "DOSE_DONE") {
            val planId = d["planId"]?.trim()?.toLongOrNull()
            val at = d["at"]?.trim()
            if (planId != null && !at.isNullOrEmpty()) {
                val app = applicationContext
                val title = d["title"]
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    AlarmService.dismissDose(app, planId, at)        // also cancels its 30-minute check
                    if (!title.isNullOrBlank()) Notifications.doseMarkedElsewhere(app, planId, at, title, d["body"] ?: "", d["link"] ?: "")
                }
            }
            return
        }
        // A dose is still unmarked 30 min after its time: show the missed-dose reminder now if this phone has one due
        if (d["type"] == "DOSE_CHECK") {
            val planId = d["planId"]?.trim()?.toLongOrNull()
            val t = try { java.time.OffsetDateTime.parse(d["at"]?.trim()).toInstant().toEpochMilli() } catch (e: Exception) { null }
            if (planId != null && t != null) {
                val app = applicationContext
                android.os.Handler(android.os.Looper.getMainLooper()).post { AlarmScheduler.runFollowUpNow(app, planId, t) }
            }
            return
        }
        // A medicine or reminder changed (on any device): fetch the schedule now so the alarms are right
        // A dose is due now: the server's backup for this phone's own alarm. Rings only if that alarm hasn't already
        // (AlarmReceiver.ring claims each alarm once), then syncs so every later alarm is set again too.
        if (d["type"] == "DOSE_DUE") {
            if (!Store.isLinked(this)) return
            val item = doseDue(d) ?: return
            val app = applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                // Answered on this phone but not sent yet (offline): nothing to ring
                val answered = Store.doseQueue(app).any {
                    it.optLong("planId") == item.planId && it.optString("at") == item.at
                }
                if (!answered) AlarmReceiver.ring(app, item, viaPush = true)
                Sync.syncNow(app)
            }
            return
        }
        if (d["type"] == "SYNC") {
            Sync.syncNow(applicationContext)
            return
        }
        // Shown on the phone whether MediZon is open or closed, like the in-app notification.
        val nid = d["nid"]?.takeIf { it.isNotBlank() } ?: (d["type"] + ":" + d["title"] + ":" + d["body"])
        // A new app version, with automatic updates on: downloaded and installed in the background instead; the
        // notification shows only if that can't be done (AutoUpdateWorker)
        if (d["link"] == MainActivity.UPDATE_PATH && Updater.autoInstallOn(this)) {
            val req = OneTimeWorkRequestBuilder<AutoUpdateWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("nid" to nid, "title" to (d["title"] ?: ""), "body" to (d["body"] ?: "")))
                .build()
            WorkManager.getInstance(this).enqueueUniqueWork("app-auto-update", ExistingWorkPolicy.REPLACE, req)
            return
        }
        Notifications.push(this, nid, d["title"] ?: "", d["body"] ?: "", d["link"] ?: "")
    }

    /** The DOSE_DUE push as the alarm it backs up: same id, time and text as that alarm on the schedule. */
    private fun doseDue(d: Map<String, String>): AlarmItem? {
        val id = d["id"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val planId = d["planId"]?.trim()?.toLongOrNull() ?: return null
        val at = d["at"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val atMillis = try { java.time.OffsetDateTime.parse(at).toInstant().toEpochMilli() } catch (e: Exception) { return null }
        return AlarmItem(
            id = id, kind = "DOSE", planId = planId, reminderId = null, at = at, atMillis = atMillis,
            title = d["title"] ?: "MediZon", body = d["body"] ?: "", path = d["path"] ?: "/",
        )
    }
}
