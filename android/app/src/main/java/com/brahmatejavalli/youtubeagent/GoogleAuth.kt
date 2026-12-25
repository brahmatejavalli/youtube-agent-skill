package com.brahmatejavalli.youtubeagent

import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope

/**
 * Google AuthorizationClient flow for Android.
 *
 * Access tokens are kept in memory only. The selected account email is stored so
 * the same channel can be reconnected; no refresh token or client secret is stored.
 */
class GoogleAuth(
    private val activity: Activity,
    private val launchAccountPicker: (Intent) -> Unit,
    private val launchAuthorization: (PendingIntent) -> Unit,
    private val onConnected: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val PREFS_NAME = "google_auth"
        private const val KEY_ACCOUNT_EMAIL = "account_email"

        val SCOPES = listOf(
            Scope("https://www.googleapis.com/auth/youtube.readonly"),
            Scope("https://www.googleapis.com/auth/youtube.upload"),
            Scope("https://www.googleapis.com/auth/youtube.force-ssl"),
            Scope("https://www.googleapis.com/auth/yt-analytics.readonly")
        )

        /** Read the saved email without initializing Google Play services authorization. */
        fun getSavedAccountEmail(activity: Activity): String? =
            activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
                .getString(KEY_ACCOUNT_EMAIL, null)
    }

    private val preferences = activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
    private val client = Identity.getAuthorizationClient(activity)

    var accessToken: String? = null
        private set

    private var pendingAction: ((String) -> Unit)? = null

    val savedAccountEmail: String?
        get() = preferences.getString(KEY_ACCOUNT_EMAIL, null)

    /** Start account selection/authorization. The optional action runs after authorization. */
    fun connect(action: ((String) -> Unit)? = null) {
        pendingAction = action
        val email = savedAccountEmail
        if (email.isNullOrBlank()) {
            chooseAccount()
        } else {
            authorize(Account(email, "com.google"))
        }
    }

    /** Use the current token, or authorize first and then run the requested action. */
    fun withToken(action: (String) -> Unit) {
        val token = accessToken
        if (token != null) {
            action(token)
        } else {
            connect(action)
        }
    }

    private fun chooseAccount() {
        // This picker also grants the app visibility of the selected account on API 26+.
        val intent = AccountManager.newChooseAccountIntent(
            null,
            null,
            arrayOf("com.google"),
            null,
            null,
            null,
            null
        )
        launchAccountPicker(intent)
    }

    fun onAccountResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            pendingAction = null
            onError("Google account selection was cancelled.")
            return
        }
        val email = data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (email.isNullOrBlank()) {
            pendingAction = null
            onError("No Google account was selected.")
            return
        }
        preferences.edit().putString(KEY_ACCOUNT_EMAIL, email).apply()
        authorize(Account(email, "com.google"))
    }

    private fun authorize(account: Account) {
        val request = AuthorizationRequest.builder()
            .setAccount(account)
            .setRequestedScopes(SCOPES)
            .build()

        client.authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent == null) {
                        fail("Google authorization did not return a resolution.")
                    } else {
                        launchAuthorization(pendingIntent)
                    }
                } else {
                    complete(result.accessToken)
                }
            }
            .addOnFailureListener { error ->
                fail(error.message ?: "Google authorization failed. Check the Android OAuth client registration.")
            }
    }

    fun onAuthorizationResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            pendingAction = null
            onError("Google authorization was cancelled.")
            return
        }
        try {
            val result = client.getAuthorizationResultFromIntent(data)
            if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent
                if (pendingIntent == null) {
                    fail("Google authorization did not return a resolution.")
                } else {
                    launchAuthorization(pendingIntent)
                }
            } else {
                complete(result.accessToken)
            }
        } catch (error: Exception) {
            fail(error.message ?: "Could not read the Google authorization result.")
        }
    }

    private fun complete(token: String?) {
        if (token.isNullOrBlank()) {
            fail("Google did not return an access token.")
            return
        }
        accessToken = token
        val action = pendingAction
        pendingAction = null
        onConnected(savedAccountEmail ?: "Google account connected")
        action?.invoke(token)
    }

    private fun fail(message: String) {
        pendingAction = null
        onError(message)
    }

    /** Clear a rejected/expired token so the next authorization gets a fresh one. */
    fun invalidateToken() {
        val oldToken = accessToken ?: return
        accessToken = null
        val request = ClearTokenRequest.builder().setToken(oldToken).build()
        client.clearToken(request)
    }

    /** Revoke Google access when possible and always clear the local connection state. */
    fun disconnect(onComplete: () -> Unit) {
        val email = savedAccountEmail
        accessToken = null
        pendingAction = null
        if (email.isNullOrBlank()) {
            preferences.edit().remove(KEY_ACCOUNT_EMAIL).apply()
            onComplete()
            return
        }

        val request = RevokeAccessRequest.builder()
            .setAccount(Account(email, "com.google"))
            .setScopes(SCOPES)
            .build()
        client.revokeAccess(request)
            .addOnSuccessListener {
                preferences.edit().remove(KEY_ACCOUNT_EMAIL).apply()
                onComplete()
            }
            .addOnFailureListener {
                preferences.edit().remove(KEY_ACCOUNT_EMAIL).apply()
                onComplete()
                onError("Disconnected on this device, but Google could not revoke access. Revoke it in your Google account if needed.")
            }
    }
}
