package com.allfiles.app.auth

import android.app.Activity
import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.GoogleAuthProvider
import com.allfiles.app.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What the UI needs to know about the signed-in user. */
data class Account(val uid: String, val email: String?, val verified: Boolean, val google: Boolean)

/** A sign-in problem, as a message for the user. */
class AuthException(val messageRes: Int, cause: Throwable? = null) : Exception(cause)

/**
 * Firebase Authentication: e-mail + password (with e-mail verification) and Google sign-in through Android's
 * Credential Manager. Accounts are optional: the app works fully without one, except for AI editing.
 *
 * Works only when the build includes app/google-services.json (see README). Without it [available] is false
 * and every screen hides the account features instead of crashing.
 */
class AuthRepository(private val context: Context) {
    val available: Boolean = runCatching { FirebaseApp.getApps(context).isNotEmpty() }.getOrDefault(false)

    private val auth: FirebaseAuth? = if (available) runCatching { FirebaseAuth.getInstance() }.getOrNull() else null

    private val _account = MutableStateFlow(current())
    val account: StateFlow<Account?> = _account

    init {
        auth?.addAuthStateListener { _account.value = current() }
    }

    /** The signed-in account as Firebase last knew it, without asking the server. */
    fun signedInAccount(): Account? = current()

    private fun current(): Account? = auth?.currentUser?.let { u ->
        Account(u.uid, u.email, u.isEmailVerified, u.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID })
    }

    private fun requireAuth() = auth ?: throw AuthException(R.string.auth_not_configured)

    suspend fun signIn(email: String, password: String) = wrap {
        requireAuth().signInWithEmailAndPassword(email.trim(), password).await()
    }

    /** Creates the account and sends the verification e-mail. */
    suspend fun register(email: String, password: String) = wrap {
        val result = requireAuth().createUserWithEmailAndPassword(email.trim(), password).await()
        result.user?.sendEmailVerification()?.await()
    }

    suspend fun resendVerification() = wrap { requireAuth().currentUser?.sendEmailVerification()?.await() }

    suspend fun sendPasswordReset(email: String) = wrap { requireAuth().sendPasswordResetEmail(email.trim()).await() }

    /** Re-reads the user from the server (e.g. after they clicked the link in the verification e-mail). */
    suspend fun reload(): Account? {
        wrap { requireAuth().currentUser?.reload()?.await() }
        return current().also { _account.value = it }
    }

    /** A fresh Firebase ID token for the AI server, or null when not signed in. */
    suspend fun idToken(forceRefresh: Boolean): String? = wrap {
        requireAuth().currentUser?.getIdToken(forceRefresh)?.await()?.token
    }

    suspend fun signInWithGoogle(activity: Activity) = wrap {
        val token = googleIdToken(activity)
        requireAuth().signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
    }

    private suspend fun googleIdToken(activity: Activity): String {
        // The web client id is generated from google-services.json by the Google Services Gradle plugin.
        val id = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (id == 0) throw AuthException(R.string.auth_google_not_configured)
        val option = GetSignInWithGoogleOption.Builder(context.getString(id)).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val result = try {
            CredentialManager.create(activity).getCredential(activity, request)
        } catch (e: GetCredentialCancellationException) {
            throw AuthException(R.string.auth_cancelled, e)
        } catch (e: NoCredentialException) {
            throw AuthException(R.string.auth_no_google_account, e)
        }
        val credential = result.credential
        if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return GoogleIdTokenCredential.createFrom(credential.data).idToken
        }
        throw AuthException(R.string.auth_failed)
    }

    suspend fun signOut() {
        auth?.signOut()
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
        _account.value = null
    }

    /**
     * Deletes the account. Firebase asks for a recent sign-in first, so we sign in again: with the password
     * for e-mail accounts, or through Google for Google accounts.
     */
    suspend fun deleteAccount(activity: Activity, password: String?) = wrap {
        val user = requireAuth().currentUser ?: throw AuthException(R.string.auth_failed)
        val credential = if (current()?.google == true) {
            GoogleAuthProvider.getCredential(googleIdToken(activity), null)
        } else {
            EmailAuthProvider.getCredential(user.email ?: "", password ?: "")
        }
        user.reauthenticate(credential).await()
        user.delete().await()
        signOut()
    }

    /** Runs a Firebase call and turns its errors into messages the user understands. */
    private suspend fun <T> wrap(block: suspend () -> T): T = try {
        block()
    } catch (e: AuthException) {
        throw e
    } catch (e: FirebaseAuthWeakPasswordException) {
        throw AuthException(R.string.auth_weak_password, e)
    } catch (e: FirebaseAuthUserCollisionException) {
        throw AuthException(R.string.auth_email_in_use, e)
    } catch (e: FirebaseAuthInvalidUserException) {
        throw AuthException(R.string.auth_wrong_credentials, e)
    } catch (e: FirebaseAuthInvalidCredentialsException) {
        throw AuthException(if (e.errorCode == "ERROR_INVALID_EMAIL") R.string.auth_bad_email else R.string.auth_wrong_credentials, e)
    } catch (e: FirebaseAuthRecentLoginRequiredException) {
        throw AuthException(R.string.auth_sign_in_again, e)
    } catch (e: FirebaseNetworkException) {
        throw AuthException(R.string.error_no_internet, e)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw AuthException(R.string.auth_failed, e)
    }
}

/** Waits for a Google Play services Task without blocking a thread. */
suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        val e = task.exception
        when {
            e != null -> cont.resumeWithException(e)
            task.isCanceled -> cont.cancel()
            else -> cont.resume(task.result)
        }
    }
}
