package com.aurex.browser

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat

object AurexDeviceAuth {
    const val RC_DEVICE_CREDENTIAL = 9301
    @Volatile var promptActive: Boolean = false
        private set
    private var pendingLegacyCallback: ((Boolean) -> Unit)? = null
    private var activeCancellation: CancellationSignal? = null

    fun isAvailable(ctx: Context): Boolean =
        (ctx.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isDeviceSecure == true

    fun verify(act: Activity, title: String, subtitle: String, onResult: (Boolean) -> Unit) {
        if (act.isFinishing || act.isDestroyed) { onResult(false); return }
        if (!isAvailable(act)) { onResult(true); return }
        runCatching { activeCancellation?.cancel() }; activeCancellation = null
        pendingLegacyCallback?.invoke(false); pendingLegacyCallback = null
        var done = false
        promptActive = true
        fun finish(ok: Boolean) { if (done) return; done = true; promptActive = false; activeCancellation = null; onResult(ok) }
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                val sig = CancellationSignal(); activeCancellation = sig
                val b = BiometricPrompt.Builder(act).setTitle(title).setSubtitle(subtitle)
                if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(0xFF or 0x8000)
                else { @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true) }
                b.build().authenticate(sig, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = finish(true)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = finish(false)
                })
            } else {
                val km = act.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                @Suppress("DEPRECATION") val intent = km.createConfirmDeviceCredentialIntent(title, subtitle)
                if (intent == null) { finish(false); return }
                pendingLegacyCallback = { ok -> finish(ok) }
                @Suppress("DEPRECATION") act.startActivityForResult(intent, RC_DEVICE_CREDENTIAL)
            }
        } catch (_: Throwable) { finish(false) }
    }

    fun handleActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != RC_DEVICE_CREDENTIAL) return false
        val cb = pendingLegacyCallback; pendingLegacyCallback = null
        cb?.invoke(resultCode == Activity.RESULT_OK)
        return true
    }
}
