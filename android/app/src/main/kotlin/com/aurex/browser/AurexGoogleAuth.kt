package com.aurex.browser

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

object AurexGoogleAuth {
    const val RC_PICK_ACCOUNT = 9101
    const val RC_DRIVE_CONSENT = 9102

    private const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"
    private const val SCOPE_EMAIL = "https://www.googleapis.com/auth/userinfo.email"
    private const val SCOPE_PROFILE = "https://www.googleapis.com/auth/userinfo.profile"
    private val GMS_SCOPES = listOf(Scope(SCOPE_DRIVE_APPDATA), Scope(SCOPE_EMAIL), Scope(SCOPE_PROFILE))

    private var pendingCallback: ((Map<String, Any?>) -> Unit)? = null
    private var pendingEmail = ""
    private var pendingName = ""
    private var pendingPhoto = ""

    @Suppress("DEPRECATION")
    private fun gso(): GoogleSignInOptions =
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestProfile()
            .requestScopes(Scope(SCOPE_DRIVE_APPDATA))
            .build()

    @Suppress("DEPRECATION")
    fun signIn(act: Activity, onDone: (Map<String, Any?>) -> Unit) {
        if (pendingCallback != null) {
            onDone(mapOf("ok" to false, "cancelled" to true, "error" to "Sign-in already in progress"))
            return
        }
        pendingCallback = onDone
        val client = GoogleSignIn.getClient(act, gso())
        client.signOut().addOnCompleteListener {
            runCatching {
                act.startActivityForResult(client.signInIntent, RC_PICK_ACCOUNT)
            }.onFailure { err ->
                deliver(mapOf("ok" to false, "error" to (err.message ?: "Could not open Google Sign-In")))
            }
        }
    }

    @Suppress("DEPRECATION")
    fun signOut(ctx: Context) {
        runCatching { GoogleSignIn.getClient(ctx.applicationContext, gso()).signOut() }
    }

    fun refreshTokenBlocking(ctx: Context, email: String): String? {
        if (email.isBlank()) return null
        return runCatching {
            val req = AuthorizationRequest.builder()
                .setRequestedScopes(GMS_SCOPES)
                .setAccount(Account(email.trim(), "com.google"))
                .build()
            val res = Tasks.await(
                Identity.getAuthorizationClient(ctx.applicationContext).authorize(req),
                12L,
                TimeUnit.SECONDS
            )
            if (!res.hasResolution()) res.accessToken else null
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    fun handleActivityResult(act: Activity, requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode == RC_PICK_ACCOUNT) {
            if (resultCode != Activity.RESULT_OK || data == null) {
                deliver(mapOf("ok" to false, "cancelled" to true, "error" to "Google Sign-In cancelled"))
                return true
            }
            runCatching {
                GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
            }.onSuccess { acct ->
                pendingEmail = acct.email.orEmpty().trim()
                pendingName = acct.displayName.orEmpty().trim()
                pendingPhoto = acct.photoUrl?.toString().orEmpty().trim()
                val androidAcct = acct.account ?: if (pendingEmail.isNotEmpty()) Account(pendingEmail, "com.google") else null
                if (androidAcct == null) {
                    deliver(mapOf("ok" to false, "error" to "No Google account selected"))
                    return@onSuccess
                }
                val req = AuthorizationRequest.builder()
                    .setRequestedScopes(GMS_SCOPES)
                    .setAccount(androidAcct)
                    .build()
                Identity.getAuthorizationClient(act).authorize(req)
                    .addOnSuccessListener { authRes ->
                        val tok = authRes.accessToken
                        if (!authRes.hasResolution() && !tok.isNullOrBlank()) {
                            deliver(mapOf(
                                "ok" to true,
                                "accessToken" to tok,
                                "email" to pendingEmail,
                                "name" to pendingName,
                                "photo" to pendingPhoto
                            ))
                        } else {
                            val pi = authRes.pendingIntent
                            if (pi != null) {
                                runCatching {
                                    act.startIntentSenderForResult(pi.intentSender, RC_DRIVE_CONSENT, null, 0, 0, 0)
                                }.onFailure { err ->
                                    deliver(mapOf("ok" to false, "error" to (err.message ?: "Consent failed")))
                                }
                            } else {
                                deliver(mapOf("ok" to false, "error" to "Missing Google Drive authorization"))
                            }
                        }
                    }
                    .addOnFailureListener { err ->
                        deliver(mapOf("ok" to false, "error" to (err.message ?: "Authorization failed")))
                    }
            }.onFailure { err ->
                val code = (err as? ApiException)?.statusCode ?: -1
                when (code) {
                    12501 -> deliver(mapOf("ok" to false, "cancelled" to true, "error" to "Google Sign-In cancelled"))
                    7 -> deliver(mapOf("ok" to false, "error" to "No internet connection"))
                    else -> deliver(mapOf("ok" to false, "error" to (err.message ?: "Account selection failed")))
                }
            }
            return true
        }

        if (requestCode == RC_DRIVE_CONSENT) {
            if (resultCode != Activity.RESULT_OK || data == null) {
                deliver(mapOf("ok" to false, "cancelled" to true, "error" to "Drive permission cancelled"))
                return true
            }
            runCatching {
                Identity.getAuthorizationClient(act).getAuthorizationResultFromIntent(data)
            }.onSuccess { res ->
                val tok = res.accessToken
                if (!tok.isNullOrBlank()) {
                    deliver(mapOf(
                        "ok" to true,
                        "accessToken" to tok,
                        "email" to pendingEmail,
                        "name" to pendingName,
                        "photo" to pendingPhoto
                    ))
                } else {
                    deliver(mapOf("ok" to false, "error" to "Empty Google Drive token"))
                }
            }.onFailure { err ->
                deliver(mapOf("ok" to false, "error" to (err.message ?: "Consent error")))
            }
            return true
        }
        return false
    }

    private fun deliver(map: Map<String, Any?>) {
        val cb = pendingCallback
        pendingCallback = null
        cb?.invoke(map)
    }
}
