package com.example.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

enum class AuthAvailability {
    AVAILABLE,
    NOT_ENROLLED,
    UNAVAILABLE
}

data class BiometricCapability(
    val availability: AuthAvailability,
    val supportsStrongBiometric: Boolean,
    val supportsWeakBiometric: Boolean,
    val label: String
)

object BiometricAuthHelper {
    private const val ALLOWED_AUTHENTICATORS =
        BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun checkAvailability(context: Context): AuthAvailability {
        val manager = BiometricManager.from(context)
        return when (manager.canAuthenticate(ALLOWED_AUTHENTICATORS)) {
            BiometricManager.BIOMETRIC_SUCCESS -> AuthAvailability.AVAILABLE
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> AuthAvailability.NOT_ENROLLED
            else -> AuthAvailability.UNAVAILABLE
        }
    }

    fun inspectCapability(context: Context): BiometricCapability {
        val manager = BiometricManager.from(context)
        val availability = checkAvailability(context)
        val strong = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
        val weak = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) ==
            BiometricManager.BIOMETRIC_SUCCESS
        val label = when {
            strong -> "Fingerprint / Face (Strong)"
            weak -> "Face / Biometric Unlock"
            availability == AuthAvailability.AVAILABLE -> "Device PIN / Pattern"
            availability == AuthAvailability.NOT_ENROLLED -> "No Biometric Enrolled"
            else -> "Biometric Sensor Unavailable"
        }
        return BiometricCapability(
            availability = availability,
            supportsStrongBiometric = strong,
            supportsWeakBiometric = weak,
            label = label
        )
    }

    fun authenticate(
        activity: FragmentActivity,
        title: String = "Unlock Alt Vault",
        subtitle: String = "Verify your fingerprint, face, or screen lock to continue",
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (checkAvailability(activity) != AuthAvailability.AVAILABLE) {
            onSuccess()
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    super.onAuthenticationSucceeded(result)
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    if (errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                    ) {
                        onError(errString.toString())
                    }
                }

                override fun onAuthenticationFailed() {
                    super.onAuthenticationFailed()
                    onError("Biometric not recognized. Try again.")
                }
            }
        )

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setConfirmationRequired(true)
            .setAllowedAuthenticators(ALLOWED_AUTHENTICATORS)
            .build()

        prompt.authenticate(promptInfo)
    }
}
