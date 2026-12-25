package com.brahmatejavalli.youtubeagent

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope

/**
 * Google authorization using AuthorizationClient's built-in account and consent flow.
 *
 * Access tokens are kept in memory only. No refresh token or client secret is stored.
 */
class GoogleAuth(
    private val activity: Activity,
    private val launchAuthorization: (PendingIntent) -> Unit,
    private val onConnected: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    companion object {
        private const val TAG = "WonderPilotAuth"

        val SCOPES = listOf(
            Scope("https://www.googleapis.com/auth/youtube.readonly"),
            Scope("https://www.googleapis.com/auth/youtube.upload"),
            Scope("https://www.googleapis.com/auth/youtube.force-ssl"),
            Scope("https://www.googleapis.com/auth/yt-analytics.readonly")
        )
    }

    private val client = Identity.getAuthorizationClient(activity)

    var accessToken: String? = null
        private set

    private var pendingAction: ((String) -> Unit)? = null

    /** Start the standard Google account selection and permission flow. */
    fun connect(action: ((String) -> Unit)? = null) {
        pendingAction = action
        authorize()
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

    private fun authorize() {
        val request = AuthorizationRequest.builder()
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
                Log.e(TAG, "Google authorization failed", error)
                fail(error.message ?: "Google authorization failed. Check the Android OAuth client registration.")
            }
    }

    fun onAuthorizationResult(resultCode: Int, data: Intent?) {
        if (resultCode != Activity.RESULT_OK) {
            Log.w(TAG, "Google authorization cancelled with result code $resultCode")
            fail("Google authorization was cancelled. Tap Connect Google to try again.")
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
            Log.e(TAG, "Could not read Google authorization result", error)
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
        onConnected("Google account")
        action?.invoke(token)
    }

    private fun fail(message: String) {
        pendingAction = null
        onError(message)
    }

    /** Clear a rejected or expired token so the next authorization gets a fresh one. */
    fun invalidateToken() {
        val oldToken = accessToken ?: return
        accessToken = null
        val request = ClearTokenRequest.builder().setToken(oldToken).build()
        client.clearToken(request)
    }

    /** Revoke Google access when possible and always clear the local connection state. */
    fun disconnect(onComplete: () -> Unit) {
        accessToken = null
        pendingAction = null
        val request = RevokeAccessRequest.builder()
            .setScopes(SCOPES)
            .build()
        client.revokeAccess(request)
            .addOnSuccessListener {
                onComplete()
            }
            .addOnFailureListener { error ->
                Log.w(TAG, "Could not revoke Google access", error)
                onComplete()
                onError("Disconnected on this device, but Google could not revoke access. Revoke it in your Google account if needed.")
            }
    }
}
