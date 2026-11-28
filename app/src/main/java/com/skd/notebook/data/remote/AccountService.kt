package com.skd.notebook.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** The server did not answer in time. */
class ServerNotReachedException : IOException("The server did not answer in time")

/**
 * The state of the signed-in account itself, kept in the user's own area
 * (`users/{uid}/account/status`) so that every device sees the same answer.
 */
class AccountService {

    private val firestore = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private fun statusRef(): DocumentReference =
        firestore.collection("users")
            .document(auth.currentUser?.uid ?: throw IllegalStateException("No authenticated user"))
            .collection("account")
            .document("status")

    /**
     * Whether this account is deactivated. Asks the server, never the copy on the phone, so that an old
     * answer can't let a deactivated account in. An account that was never deactivated has no record.
     */
    suspend fun isDeactivated(): Boolean = withinTimeLimit {
        statusRef().get(Source.SERVER).await().getBoolean(FIELD_DEACTIVATED) == true
    }

    /**
     * Calls [onDeactivated] when the server says the account is deactivated, for example because that was
     * done on another phone. The copy on this phone is ignored, as it may be out of date. Returns null
     * when nobody is signed in; otherwise remove the registration to stop watching.
     */
    fun watchDeactivation(onDeactivated: () -> Unit): ListenerRegistration? {
        if (auth.currentUser == null) return null
        // Metadata changes too: that is how "the server confirms the copy on the phone" is reported.
        return statusRef().addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, _ ->
            if (snapshot != null && !snapshot.metadata.isFromCache && snapshot.getBoolean(FIELD_DEACTIVATED) == true) {
                onDeactivated()
            }
        }
    }

    /** Marks the account deactivated. Nothing is deleted: notes, folders and photos stay where they are. */
    suspend fun deactivate() = setDeactivated(true)

    /** Brings a deactivated account back into use. */
    suspend fun reactivate() = setDeactivated(false)

    /**
     * A transaction is used because, unlike an ordinary write, it is never queued while offline: it either
     * happens now or fails, so an account can't turn deactivated later, after the user was told it didn't.
     */
    private suspend fun setDeactivated(deactivated: Boolean) {
        val ref = statusRef()
        firestore.runTransaction { transaction ->
            val state = mapOf(FIELD_DEACTIVATED to deactivated, FIELD_CHANGED_AT to System.currentTimeMillis())
            transaction.set(ref, state)
            null
        }.await()
    }

    private suspend fun <T : Any> withinTimeLimit(block: suspend () -> T): T =
        withTimeoutOrNull(SERVER_TIMEOUT_MS) { block() } ?: throw ServerNotReachedException()

    private companion object {
        const val FIELD_DEACTIVATED = "deactivated"
        const val FIELD_CHANGED_AT = "changedAt"
        const val SERVER_TIMEOUT_MS = 15_000L
    }
}
