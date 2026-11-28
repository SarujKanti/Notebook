package com.skd.notebook.ui.auth

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.skd.notebook.ui.MainActivity

/**
 * Remembers that someone has signed in but it is not yet known whether the account is deactivated, so that
 * closing the app half-way can't skip the check.
 */
object PendingAccountCheck {

    private const val KEY = "account_check_pending"

    private fun prefs(context: Context) =
        context.getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)

    /** Call before signing in. */
    fun start(context: Context) = prefs(context).edit().putBoolean(KEY, true).apply()

    /** The account was let in, or the sign-in was given up. */
    fun finish(context: Context) = prefs(context).edit().remove(KEY).apply()

    /** True while someone is signed in who may not see any notes yet. */
    fun isPending(context: Context): Boolean =
        FirebaseAuth.getInstance().currentUser != null && prefs(context).getBoolean(KEY, false)
}
