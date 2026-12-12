package `in`.medizon.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * App updates without the Play Store. The website publishes the newest APK (Admin > App updates);
 * `/api/app/android/latest` says which version it is. When it's newer than this app, a sheet offers it: "Update"
 * downloads it (checked against its SHA-256, its package name and version), then Android's own installer asks to
 * install it over this one. It must be signed with the same key, or Android refuses.
 *
 * The app checks by itself when it opens (at most every few hours); App settings > About checks at once.
 * "Later" hides a version for a day; a required update can't be put off.
 *
 * "Install updates automatically" (App settings, Android 12+): a new version downloads in the background (when the
 * app opens, or when the update push arrives) and installs without asking once MediZon is left, never while it's in
 * use, while a dose alarm rings, or while the user is away in something the app opened (UPI, camera...). Android allows
 * that only when MediZon itself installed the version on the phone, so the first update still asks once; then it's
 * shown the usual way, and later ones install silently.
 */
object Updater {

    class Release(
        val versionCode: Int, val versionName: String, val notes: String, val required: Boolean,
        val size: Long, val sha256: String, val url: String
    )

    private const val PREFS = "medizon_updates"
    private const val CHECK_EVERY_MS = 3 * 60 * 60_000L
    private const val LATER_MS = 24 * 60 * 60_000L

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Silent updates need Android 12 (USER_ACTION_NOT_REQUIRED). */
    fun autoInstallSupported(): Boolean = Build.VERSION.SDK_INT >= 31

    fun autoInstallOn(c: Context): Boolean = autoInstallSupported() && prefs(c).getBoolean("autoInstall", false)

    fun setAutoInstall(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("autoInstall", on).remove("silentFailed").apply()
    }

    /** The sheet on screen now, told when the installer fails (UpdateInstallReceiver). */
    private var onInstallResult: ((ok: Boolean, message: String?) -> Unit)? = null
    @Volatile private var checking = false

    // ------------------------------------------------------------------ checking

    /** Blocking: the newest published version when it's newer than this app, else null. Throws when offline. */
    fun fetchNewer(c: Context): Release? {
        val conn = URL(BuildConfig.BASE_URL + "/api/app/android/latest").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", Api.userAgent(c))
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            if (!j.has("versionCode")) return null
            val r = Release(
                j.getInt("versionCode"), j.optString("versionName"), j.optString("notes"), j.optBoolean("required"),
                j.optLong("size"), j.optString("sha256"), j.getString("url")
            )
            return if (r.versionCode > BuildConfig.VERSION_CODE) r else null
        } finally {
            conn.disconnect()
        }
    }

    /** When the app opens: checks now and then, and offers what it finds unless it was put off. */
    fun autoCheck(activity: AppCompatActivity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (checking || now - prefs.getLong("lastCheck", 0) < CHECK_EVERY_MS) return
        checking = true
        val app = activity.applicationContext
        Thread {
            val found = try { fetchNewer(app) } catch (e: Exception) { null }
            checking = false
            prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            if (found == null) return@Thread
            // Automatic: download now, install once the app is left (unless that version already needed a tap)
            if (autoInstallOn(app) && prefs.getInt("silentFailed", 0) != found.versionCode) {
                prepareSilently(app, found)
                return@Thread
            }
            val putOff = prefs.getInt("laterCode", 0) == found.versionCode && now < prefs.getLong("laterUntil", 0)
            if (putOff && !found.required) return@Thread
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) offer(activity, found)
            }
        }.start()
    }

    /** App settings > Check for updates: [done] gets the newer version, or null when this one is the newest. */
    fun checkNow(activity: AppCompatActivity, done: (Release?, failed: Boolean) -> Unit) {
        val app = activity.applicationContext
        Thread {
            var failed = false
            val found = try { fetchNewer(app) } catch (e: Exception) { failed = true; null }
            if (!failed) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            activity.runOnUiThread { if (!activity.isFinishing && !activity.isDestroyed) done(found, failed) }
        }.start()
    }

    // ------------------------------------------------------------------ the sheet

    private var showing: BottomSheetDialog? = null

    fun offer(activity: AppCompatActivity, r: Release) {
        if (showing?.isShowing == true) return
        val sheet = BottomSheetDialog(activity, R.style.Theme_MediZon_UploadSheet)
        val v = activity.layoutInflater.inflate(R.layout.sheet_update, null)
        sheet.setContentView(v)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        showing = sheet

        val version = v.findViewById<TextView>(R.id.updateVersion)
        val notes = v.findViewById<TextView>(R.id.updateNotes)
        val progress = v.findViewById<ProgressBar>(R.id.updateProgress)
        val status = v.findViewById<TextView>(R.id.updateStatus)
        val later = v.findViewById<Button>(R.id.updateLater)
        val now = v.findViewById<Button>(R.id.updateNow)

        val sizeText = if (r.size > 0) String.format(java.util.Locale.ENGLISH, " · %.1f MB", r.size / 1024.0 / 1024.0) else ""
        version.text = "MediZon ${r.versionName}$sizeText"
        notes.text = r.notes.ifBlank { "A newer version of MediZon is ready, with improvements and fixes." }
        if (r.required) {
            later.visibility = View.GONE
            sheet.setCancelable(false)
            v.findViewById<View>(R.id.updateHandle).visibility = View.INVISIBLE
            status.visibility = View.VISIBLE
            status.text = "This update is needed to keep using MediZon."
        }

        fun state(text: String?, busy: Boolean, button: String?) {
            status.visibility = if (text == null) View.GONE else View.VISIBLE
            status.text = text ?: ""
            progress.visibility = if (busy) View.VISIBLE else View.GONE
            now.isEnabled = button != null
            now.alpha = if (button != null) 1f else 0.5f
            if (button != null) now.text = button
        }

        var apk: File? = null
        var waitingForPermission = false

        fun install() {
            val file = apk ?: return
            if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
                waitingForPermission = true
                state("Allow MediZon to install updates: turn on “Allow from this source”, then come back.", false, "Allow")
                return
            }
            waitingForPermission = false
            state("Installing… Tap Update in the window that opens.", false, null)
            onInstallResult = { ok, message ->
                if (!ok) state(message ?: "The update wasn't installed.", false, "Try again")
            }
            try {
                AppLock.expectReturn()
                startInstall(activity, file)
            } catch (e: Exception) {
                state("The update couldn't be installed: ${e.message ?: "unknown error"}", false, "Try again")
            }
        }

        fun download() {
            state("Downloading…", true, null)
            progress.isIndeterminate = r.size <= 0
            progress.progress = 0
            val app = activity.applicationContext
            Thread {
                val result = try { Result.success(downloadApk(app, r) { pct -> activity.runOnUiThread { progress.isIndeterminate = false; progress.progress = pct } }) }
                    catch (e: Exception) { Result.failure(e) }
                activity.runOnUiThread {
                    if (!sheet.isShowing) return@runOnUiThread
                    result.onSuccess { apk = it; install() }
                    result.onFailure { state(it.message ?: "The download failed. Check the connection and try again.", false, "Try again") }
                }
            }.start()
        }

        now.setOnClickListener {
            when {
                waitingForPermission -> {
                    AppLock.expectReturn()
                    try {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                    } catch (e: Exception) {
                        Toast.makeText(activity, "Open Settings > Apps > MediZon > Install unknown apps", Toast.LENGTH_LONG).show()
                    }
                }
                apk != null -> install()
                else -> download()
            }
        }
        later.setOnClickListener {
            activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("laterCode", r.versionCode).putLong("laterUntil", System.currentTimeMillis() + LATER_MS).apply()
            sheet.dismiss()
        }

        // Back from "Install unknown apps": carry on by itself once it's allowed
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && waitingForPermission && sheet.isShowing &&
                (Build.VERSION.SDK_INT < 26 || activity.packageManager.canRequestPackageInstalls())
            ) install()
        }
        activity.lifecycle.addObserver(observer)
        sheet.setOnDismissListener {
            activity.lifecycle.removeObserver(observer)
            if (showing === sheet) showing = null
            onInstallResult = null
        }
        sheet.show()
    }

    // ------------------------------------------------------------------ automatic updates

    /**
     * Blocking. Downloads [r] in the background and keeps it ready; installs it at once if MediZon isn't on screen,
     * otherwise when it's left ([onAppLeft]). False when the download failed.
     */
    fun prepareSilently(c: Context, r: Release): Boolean {
        val file = try { downloadApk(c, r) { } } catch (e: Exception) { return false }
        prefs(c).edit().putInt("readyCode", r.versionCode).apply()
        if (AppLock.inBackground()) installSilently(c, file, r.versionCode)
        return true
    }

    /** MediZon was left (AppLock): install the update that's ready, if automatic updates are on. */
    fun onAppLeft(c: Context) {
        if (!autoInstallOn(c)) return
        val code = prefs(c).getInt("readyCode", 0)
        if (code <= BuildConfig.VERSION_CODE || prefs(c).getInt("silentFailed", 0) == code) return
        val file = File(File(c.cacheDir, "updates"), "medizon-$code.apk")
        if (!file.isFile) return
        val app = c.applicationContext
        Thread { installSilently(app, file, code) }.start()
    }

    private fun installSilently(c: Context, file: File, code: Int) {
        // Never while it's in use, or while a dose alarm rings: installing closes the app
        if (!AppLock.inBackground() || AlarmService.busy()) return
        prefs(c).edit().putInt("silentInstalling", code).apply()
        try {
            startInstall(c, file, silent = true, code = code)
        } catch (e: Exception) {
            prefs(c).edit().putInt("silentFailed", code).apply()
        }
    }

    /** After this app was replaced (BootReceiver, MY_PACKAGE_REPLACED): tidy up, and say so if it was automatic. */
    fun afterUpdate(c: Context) {
        val p = prefs(c)
        val silent = p.getInt("silentInstalling", 0) == BuildConfig.VERSION_CODE
        p.edit().remove("readyCode").remove("silentInstalling").remove("silentFailed").apply()
        File(c.cacheDir, "updates").listFiles()?.forEach { it.delete() }
        if (silent) {
            Notifications.push(c, "app-updated-${BuildConfig.VERSION_CODE}", "MediZon updated",
                "You're now on version ${BuildConfig.VERSION_NAME}.", "/")
        }
    }

    /** The silent install needs a tap after all (the first time): asked the usual way, by notification or sheet. */
    internal fun silentNeedsTap(c: Context, code: Int, confirm: Intent) {
        prefs(c).edit().putInt("silentFailed", code).apply()
        if (MainActivity.foreground) {
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { c.startActivity(confirm); return } catch (e: Exception) { }
        }
        Notifications.push(c, "app-update-ready-$code", "MediZon update ready",
            "Tap to install the new version. After this one, updates install by themselves.", MainActivity.UPDATE_PATH)
    }

    internal fun silentFailed(c: Context, code: Int) {
        prefs(c).edit().putInt("silentFailed", code).apply()
    }

    // ------------------------------------------------------------------ download and install

    /** Downloads the APK into the app's cache (or reuses one already there) and checks it's the right file. */
    private fun downloadApk(c: Context, r: Release, progress: (Int) -> Unit): File {
        val dir = File(c.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.filter { it.name != "medizon-${r.versionCode}.apk" }?.forEach { it.delete() }
        val file = File(dir, "medizon-${r.versionCode}.apk")
        if (file.exists() && verify(c, file, r)) return file

        val url = if (r.url.startsWith("http")) r.url else BuildConfig.BASE_URL + r.url
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.setRequestProperty("User-Agent", Api.userAgent(c))
            if (conn.responseCode != 200) throw java.io.IOException("The download failed (${conn.responseCode}). Try again.")
            val total = if (r.size > 0) r.size else conn.contentLengthLong
            val tmp = File(dir, file.name + ".part")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (pct != last) { last = pct; progress(pct) }
                        }
                    }
                }
            }
            if (!tmp.renameTo(file)) { tmp.copyTo(file, true); tmp.delete() }
        } finally {
            conn.disconnect()
        }
        if (!verify(c, file, r)) {
            file.delete()
            throw java.io.IOException("The downloaded file didn't check out. Try again.")
        }
        return file
    }

    /** The file is the one published (SHA-256) and really is a newer MediZon. */
    private fun verify(c: Context, file: File, r: Release): Boolean {
        if (r.sha256.isNotBlank()) {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(r.sha256, ignoreCase = true)) return false
        }
        @Suppress("DEPRECATION")
        val info = c.packageManager.getPackageArchiveInfo(file.path, 0) ?: return false
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        return info.packageName == c.packageName && code > BuildConfig.VERSION_CODE
    }

    /** Hands the APK to Android's installer; it asks the user, then replaces this app (UpdateInstallReceiver). */
    private fun startInstall(c: Context, file: File, silent: Boolean = false, code: Int = 0) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName)
            setSize(file.length())
            if (silent && Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("medizon.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val result = Intent(c, UpdateInstallReceiver::class.java).setPackage(c.packageName)
                .putExtra(UpdateInstallReceiver.EXTRA_SILENT, silent).putExtra(UpdateInstallReceiver.EXTRA_CODE, code)
            val pi = PendingIntent.getBroadcast(c, id, result, flags)
            session.commit(pi.intentSender)
        }
    }

    internal fun installResult(c: Context, status: Int, message: String?) {
        val text = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Update cancelled. Tap Try again when you're ready."
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                "This update is signed with a different key, so Android won't install it over the app you have."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough space on the phone for the update."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This update doesn't work on this phone."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "The phone blocked the update."
            else -> "The update wasn't installed" + (if (message.isNullOrBlank()) "." else ": $message")
        }
        val sheet = onInstallResult
        if (sheet != null) ContextCompat.getMainExecutor(c).execute { sheet(false, text) }
        else Toast.makeText(c, text, Toast.LENGTH_LONG).show()
    }
}

/** What Android's installer reports: show its confirmation window, or say why the update failed. */
class UpdateInstallReceiver : BroadcastReceiver() {
    companion object {
        const val EXTRA_SILENT = "in.medizon.app.update.SILENT"
        const val EXTRA_CODE = "in.medizon.app.update.CODE"
    }

    override fun onReceive(c: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (intent.getBooleanExtra(EXTRA_SILENT, false)) {
            val code = intent.getIntExtra(EXTRA_CODE, 0)
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION ->
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let { Updater.silentNeedsTap(c, code, it) }
                PackageInstaller.STATUS_SUCCESS -> { /* replaced; afterUpdate() says so */ }
                else -> Updater.silentFailed(c, code)
            }
            return
        }
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { c.startActivity(confirm) } catch (e: Exception) { Updater.installResult(c, PackageInstaller.STATUS_FAILURE, e.message) }
            }
            PackageInstaller.STATUS_SUCCESS -> { /* Android replaces the app and restarts it */ }
            else -> Updater.installResult(c, status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
