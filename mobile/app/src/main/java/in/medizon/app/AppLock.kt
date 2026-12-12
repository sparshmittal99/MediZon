package `in`.medizon.app

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * App lock, like payment apps: when it's on, opening MediZon asks for the phone's own fingerprint, face or screen lock
 * (PIN, pattern or password). It locks when the app starts fresh after the phone cleared it from memory, and when it
 * comes back after [GRACE_MS] in the background (Home, another app). Coming back from something the app opened itself
 * (camera, file picker, voice input, a UPI app) doesn't count, and neither does reopening after closing it with Back.
 * Only the main screen and App settings are guarded: dose alarms ring and can be answered without unlocking.
 */
object AppLock {
    private const val FILE = "medizon_settings"
    private const val K_ON = "appLock"
    const val GRACE_MS = 30_000L

    /** What the prompt accepts: fingerprint or face, or the screen lock. */
    const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** Unlocked since the app process started (a new process always starts locked). */
    @Volatile private var unlocked = false
    /** When the last guarded screen went to the background; 0 while one is showing. */
    @Volatile private var backgroundAt = 0L
    /** The app sent the user somewhere and expects them back (file picker, UPI...): no lock for that return. */
    @Volatile private var expectingReturn = false
    /** Closed with Back while unlocked: the next open stays unlocked. */
    @Volatile private var closedByBack = false
    @Volatile private var guardedStarted = 0
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    /** No MediZon screen is showing (it was left, or only a dose alarm or a background job is running). */
    fun inBackground(): Boolean = guardedStarted == 0

    fun isOn(c: Context): Boolean = c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(K_ON, false)

    fun setOn(c: Context, on: Boolean) {
        c.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(K_ON, on).apply()
        // The person who just turned it on (or off) has proved it's them
        unlocked = true
        backgroundAt = 0L
    }

    /** The phone has a screen lock (PIN, pattern, password), which the lock falls back on. */
    fun phoneIsSecure(c: Context): Boolean =
        (c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    fun canUse(c: Context): Boolean =
        phoneIsSecure(c) && BiometricManager.from(c).canAuthenticate(AUTHENTICATORS).let {
            it == BiometricManager.BIOMETRIC_SUCCESS || it == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
        }

    /** Call before leaving the app on purpose: the next return isn't treated as coming back from the background. */
    fun expectReturn() { expectingReturn = true }

    /** Longest trip to the camera, a UPI app and the like that still comes back unlocked. */
    private const val EXPECTED_RETURN_MS = 10 * 60_000L

    /** Whether a guarded screen showing now must be unlocked first. Call from its onResume. */
    fun needsUnlock(c: Context): Boolean {
        if (!isOn(c)) { backgroundAt = 0L; expectingReturn = false; closedByBack = false; return false }
        if (unlocked && backgroundAt != 0L && !closedByBack) {
            val away = SystemClock.elapsedRealtime() - backgroundAt
            val allowed = if (expectingReturn) EXPECTED_RETURN_MS else GRACE_MS
            if (away > allowed) unlocked = false
        }
        // Checked: the time away no longer counts
        if (unlocked) { backgroundAt = 0L; expectingReturn = false; closedByBack = false }
        return !unlocked
    }

    /**
     * The user closed the app with Back: opening it again doesn't ask to unlock, however long it was closed. Once the
     * phone clears the app from memory (Recents, Clear all, or Android itself), a new start always asks.
     */
    fun closedWithBack() { if (unlocked) closedByBack = true }

    fun markUnlocked() {
        unlocked = true
        backgroundAt = 0L
        expectingReturn = false
        closedByBack = false
    }

    /** Counts the guarded screens on screen, so the lock knows when the app went to the background (MediZonApplication). */
    fun track(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private fun guarded(a: Activity) = a is MainActivity || a is SettingsActivity
            override fun onActivityStarted(a: Activity) {
                if (!guarded(a)) return
                guardedStarted++
            }
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityStopped(a: Activity) {
                if (!guarded(a)) return
                guardedStarted = maxOf(0, guardedStarted - 1)
                if (guardedStarted == 0 && !a.isChangingConfigurations) {
                    backgroundAt = SystemClock.elapsedRealtime()
                    // Really left (not off to a UPI app, the camera or a picker it opened): a ready update can install
                    if (!expectingReturn) handler.postDelayed({
                        if (guardedStarted == 0 && !expectingReturn) Updater.onAppLeft(app)
                    }, 5_000)
                }
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /**
     * The phone's own prompt: fingerprint / face, or its PIN, pattern or password. [onDone] gets true when it was the
     * owner, false when they cancelled or it failed for good.
     */
    fun prompt(activity: FragmentActivity, title: String, subtitle: String, onDone: (ok: Boolean, error: CharSequence?) -> Unit) {
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onDone(true, null)
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_USER_CANCELED || errorCode == BiometricPrompt.ERROR_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON
                onDone(false, if (cancelled) null else errString)
            }
            // A finger that didn't match: the prompt itself says so and lets them try again
        })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        try {
            prompt.authenticate(info)
        } catch (e: Exception) {
            onDone(false, e.message)
        }
    }
}
