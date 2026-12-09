package com.meshlink.app.ui.admin

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import com.meshlink.app.R

/**
 * Uses platform [BiometricPrompt] / [KeyguardManager] on Android 9+ to gate saved admin token
 * unlock when biometric or device credential authentication is enrolled.
 */
object BiometricUnlockHelper {

    fun isDeviceAuthenticationAvailable(context: Context): Boolean {
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bm = context.getSystemService(BiometricManager::class.java)
            val result = bm?.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            if (result == BiometricManager.BIOMETRIC_SUCCESS) return true
        }
        return km?.isDeviceSecure == true
    }

    @Suppress("DEPRECATION")
    fun authenticateIfEnrolled(
        context: Context,
        title: String = context.getString(R.string.biometric_title),
        subtitle: String = context.getString(R.string.biometric_subtitle),
        onAuthenticated: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !isDeviceAuthenticationAvailable(context)) {
            onAuthenticated()
            return
        }

        val executor = ContextCompat.getMainExecutor(context)
        val signal = CancellationSignal()
        val builder = BiometricPrompt.Builder(context)
            .setTitle(title)
            .setSubtitle(subtitle)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setDeviceCredentialAllowed(true)
        } else {
            builder.setNegativeButton(context.getString(R.string.common_cancel), executor) { _, _ ->
                onError(context.getString(R.string.biometric_cancelled))
            }
        }

        builder.build().authenticate(
            signal,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onAuthenticated()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onError(errString?.toString() ?: context.getString(R.string.biometric_failed))
                }
            },
        )
    }
}
