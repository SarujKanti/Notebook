package com.skd.notebook.data.repository

import android.content.Context
import com.skd.notebook.data.local.NoteDatabase
import com.skd.notebook.data.remote.FirebaseService
import com.skd.notebook.data.remote.ServerNotReachedException
import com.skd.notebook.util.NoteImages
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Run before the phone is cleared for a deactivation: makes sure the account holds everything the phone
 * does, so that reactivating later brings it all back.
 */
class AccountBackup(context: Context) {

    private val app = context.applicationContext
    private val db = NoteDatabase.getDatabase(app)
    private val firebase = FirebaseService()

    /** Returns once the account is complete; throws if that can't be done now (for example, no connection). */
    suspend fun complete() {
        withTimeoutOrNull(TIME_LIMIT_MS) {
            // Edits made while offline are still queued: they have to arrive first.
            firebase.awaitPendingWrites()
            uploadMissingNotes()
            uploadMissingFolders()
        } ?: throw ServerNotReachedException()
    }

    /** Notes the account never got, such as ones written before signing in, along with their photos. */
    private suspend fun uploadMissingNotes() {
        val onServer = firebase.getNoteIdsOnServer()
        val missing = db.noteDao().getAllNotesList().filterNot { it.id in onServer }
        if (missing.isEmpty()) return
        NoteImages.upload(app, missing.flatMap { NoteImages.ids(it.imageIds) })
        firebase.saveNotes(missing)
    }

    private suspend fun uploadMissingFolders() {
        val onServer = firebase.getFolderIdsOnServer()
        db.folderDao().getAllFoldersList()
            .filterNot { it.id in onServer }
            .forEach { firebase.saveFolder(it) }
    }

    private companion object {
        const val TIME_LIMIT_MS = 45_000L
    }
}
