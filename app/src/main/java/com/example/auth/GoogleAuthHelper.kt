package com.example.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

object GoogleAuthHelper {

    fun attemptAutoSignIn(
        context: Context,
        credentialManager: CredentialManager,
        onAuthSuccess: () -> Unit,
        onUnauthenticated: () -> Unit,
        scope: CoroutineScope
    ) {
        if (Firebase.auth.currentUser != null) {
            onAuthSuccess()
            return
        }

        val activity = context.findActivity()
        if (activity == null) {
            onUnauthenticated()
            return
        }

        val clientId = "YOUR_WEB_CLIENT_ID"

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(true)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(true)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        scope.launch {
            try {
                val result = credentialManager.getCredential(
                    request = request,
                    context = activity
                )
                handleSignInResult(
                    credential = result.credential,
                    onAuthSuccess = onAuthSuccess,
                    onFailure = onUnauthenticated,
                    scope = scope
                )
            } catch (e: GetCredentialCancellationException) {
                onUnauthenticated()
            } catch (e: GetCredentialException) {
                Log.d("GoogleAuthHelper", "Auto sign-in credential unavailable: ${e.message}")
                onUnauthenticated()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.e("GoogleAuthHelper", "Auto sign-in unexpected error", e)
                onUnauthenticated()
            }
        }
    }

    fun signInWithGoogle(
        context: Context,
        credentialManager: CredentialManager,
        onAuthSuccess: () -> Unit,
        onError: (String) -> Unit,
        scope: CoroutineScope
    ) {
        val activity = context.findActivity()
        if (activity == null) {
            onError("Unable to find Activity context")
            return
        }

        val clientId = "YOUR_WEB_CLIENT_ID"

        val googleIdOption = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(clientId)
            .setAutoSelectEnabled(false)
            .build()

        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()

        scope.launch {
            try {
                val result = credentialManager.getCredential(
                    request = request,
                    context = activity
                )
                handleSignInResult(
                    credential = result.credential,
                    onAuthSuccess = onAuthSuccess,
                    onFailure = { onError("Google sign-in failed") },
                    scope = scope
                )
            } catch (e: GetCredentialCancellationException) {
                onError("Sign-in cancelled")
            } catch (e: GetCredentialException) {
                onError(e.message ?: "Google sign-in failed")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                onError(e.message ?: "Unexpected sign-in error")
            }
        }
    }

    private fun handleSignInResult(
        credential: androidx.credentials.Credential,
        onAuthSuccess: () -> Unit,
        onFailure: () -> Unit,
        scope: CoroutineScope
    ) {
        if (
            credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            scope.launch {
                try {
                    val googleIdTokenCredential = GoogleIdTokenCredential.createFrom(credential.data)
                    val firebaseCredential =
                        GoogleAuthProvider.getCredential(googleIdTokenCredential.idToken, null)
                    Firebase.auth.signInWithCredential(firebaseCredential).await()
                    withContext(Dispatchers.Main) {
                        onAuthSuccess()
                    }
                } catch (e: GoogleIdTokenParsingException) {
                    Log.e("GoogleAuthHelper", "Invalid Google ID token", e)
                    withContext(Dispatchers.Main) {
                        onFailure()
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.e("GoogleAuthHelper", "Firebase sign-in failed", e)
                    withContext(Dispatchers.Main) {
                        onFailure()
                    }
                }
            }
        } else {
            onFailure()
        }
    }

    fun signOut(
        context: Context,
        credentialManager: CredentialManager,
        scope: CoroutineScope,
        onComplete: (() -> Unit)? = null
    ) {
        Firebase.auth.signOut()
        scope.launch {
            try {
                withContext(NonCancellable) {
                    credentialManager.clearCredentialState(ClearCredentialStateRequest())
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("GoogleAuthHelper", "Failed to clear credential state", e)
            } finally {
                withContext(Dispatchers.Main) {
                    onComplete?.invoke()
                }
            }
        }
    }
}

