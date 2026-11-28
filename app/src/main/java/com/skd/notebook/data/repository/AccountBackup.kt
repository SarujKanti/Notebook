package com.skd.notebook.data.repository

import android.content.Context
import com.skd.notebook.data.local.NoteDatabase
import com.skd.notebook.data.remote.AccountProblem
import com.skd.notebook.data.remote.ChangesNotSavedException
import com.skd.notebook.data.remote.FirebaseService
import com.skd.notebook.data.remote.ServerNotReachedException
import com.skd.notebook.data.remote.SyncProblem
import com.skd.notebook.data.remote.SyncStatus
import com.skd.notebook.data.sync.CloudSync
import com.skd.notebook.util.NoteImages
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Run before the phone is cleared for a deactivation: makes sure the account holds everything the phone
 * does, so that reactivating later brings it all back.
 */
class AccountBackup(context: Context) {

    private val app = context.applicationContext
    private val noteDao = NoteDatabase.getDatabase(app).noteDao()
    private val repo = CloudSync.repository(app)
    private val firebase = FirebaseService()

    /** Returns once the account is complete; throws if that can't be done now (for example, no connection). */
    suspend fun complete() {
        withTimeoutOrNull(TIME_LIMIT_MS) {
            // The photos of notes still to be sent go too: ones added before signing in were never uploaded.
            NoteImages.upload(app, noteDao.getUnsynced().flatMap { NoteImages.ids(it.imageIds) })
            // Everything the cloud has not confirmed yet (see NoteEntity.needsSync).
            repo.flushUnsynced()
            if (repo.unsyncedCountNow() > 0) throw ChangesNotSavedException(whyNotSaved())
            // Deletions and other changes still queued have to arrive too.
            firebase.awaitPendingWrites()
        } ?: throw ServerNotReachedException()
    }

    private fun whyNotSaved() = when (SyncStatus.state.value?.problem) {
        SyncProblem.PERMISSION -> AccountProblem.NOT_ALLOWED
        SyncProblem.OTHER -> AccountProblem.UNKNOWN
        // Offline, or no answer at all in the time a save waits for one.
        else -> AccountProblem.OFFLINE
    }

    private companion object {
        const val TIME_LIMIT_MS = 45_000L
    }
}
