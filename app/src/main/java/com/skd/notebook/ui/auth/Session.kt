package com.skd.notebook.ui.auth

import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.auth.FirebaseAuth
import com.skd.notebook.data.local.NoteDatabase
import com.skd.notebook.ui.MainActivity
import com.skd.notebook.ui.screens.SearchActivity
import com.skd.notebook.util.NoteImages
import com.skd.notebook.util.ProfilePhoto
import com.skd.notebook.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Ending the signed-in session. Logout and account deactivation both go through here, so the phone is
 * cleared the same way every time.
 */
object Session {

    // Clearing the phone must finish even though the screen that asked for it is closing.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Signs out and removes the account's notes, folders, photos and picture from this phone (the account
     * keeps its copies). [forgetPersonalDetails] also drops what was typed on this phone about the person:
     * the edited display name and the recent searches.
     */
    fun signOut(context: Context, forgetPersonalDetails: Boolean = false) {
        val app = context.applicationContext
        // First, so nothing more arrives from the account while the phone is being cleared.
        signOutOfAccount(app)
        ProfilePhoto.delete(app) // the picture belongs to the account that just signed out

        val prefs = app.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
        prefs.putBoolean(MainActivity.KEY_GUEST_MODE, false)
        if (forgetPersonalDetails) {
            prefs.remove(MainActivity.KEY_CUSTOM_NAME)
            app.getSharedPreferences(SearchActivity.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
        }
        prefs.apply()
        WidgetUpdater.refreshPinnedWidget(app) // widgets empty out as soon as the session ends

        scope.launch {
            val db = NoteDatabase.getDatabase(app)
            db.noteDao().deleteAll()
            db.folderDao().deleteAll()
            NoteImages.clearLocal(app)
            WidgetUpdater.refreshPinnedWidget(app)
        }
    }

    /** Only signs out of the account, leaving what is on the phone alone. */
    fun signOutOfAccount(context: Context) {
        FirebaseAuth.getInstance().signOut()
        // Google forgets the choice too, so the next sign-in offers the account list again.
        GoogleSignIn.getClient(
            context.applicationContext,
            GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
        ).signOut()
    }

    /** Closes every screen and shows the login screen, which says so if the account was [deactivated]. */
    fun openLogin(context: Context, deactivated: Boolean = false) {
        context.startActivity(Intent(context, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            if (deactivated) putExtra(LoginActivity.EXTRA_ACCOUNT_DEACTIVATED, true)
        })
    }
}
