package com.allfiles.app.ui.common

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.allfiles.app.R

/**
 * Asks for the fingerprint / face or the phone's own PIN, pattern or password (Android's standard unlock screen).
 * The app never sees or stores the PIN.
 */
object AppLock {
    private const val AUTHENTICATORS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

    /** False when the phone has no screen lock at all: then nothing can be locked. */
    fun available(context: Context): Boolean =
        BiometricManager.from(context).canAuthenticate(AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

    /**
     * Shows the unlock screen. [onResult] gets true when unlocked, false when cancelled or failed; it gets
     * [onUnavailable] instead when the phone has no screen lock.
     */
    fun unlock(activity: FragmentActivity, title: String, onUnavailable: () -> Unit, onResult: (Boolean) -> Unit) {
        if (!available(activity)) { onUnavailable(); return }
        val prompt = BiometricPrompt(
            activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
                // A wrong finger: the prompt itself says so and lets the user try again.
                override fun onAuthenticationFailed() {}
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(activity.getString(R.string.lock_prompt_subtitle))
            .setAllowedAuthenticators(AUTHENTICATORS)
            .apply { if (Build.VERSION.SDK_INT >= 30) setConfirmationRequired(false) }
            .build()
        runCatching { prompt.authenticate(info) }.onFailure { onResult(false) }
    }
}
