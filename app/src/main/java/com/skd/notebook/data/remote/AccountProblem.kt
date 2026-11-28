package com.skd.notebook.data.remote

import androidx.annotation.StringRes
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreException.Code
import com.skd.notebook.R
import java.io.IOException

/** Some notes or folders could not be saved to the account, for the reason in [problem]. */
class ChangesNotSavedException(val problem: AccountProblem) : IOException("Not everything could be saved to the account")

/** Why something to do with the account did not go through, in terms the user can act on. */
enum class AccountProblem(@StringRes val message: Int) {
    /** No connection, or the server did not answer. */
    OFFLINE(R.string.account_offline_message),
    /** The server's security rules refused it. */
    NOT_ALLOWED(R.string.account_not_allowed_message),
    UNKNOWN(R.string.account_unknown_error_message);

    companion object {
        fun of(error: Throwable): AccountProblem = when (error) {
            is ChangesNotSavedException -> error.problem
            is ServerNotReachedException, is FirebaseNetworkException -> OFFLINE
            is FirebaseFirestoreException -> when (error.code) {
                Code.UNAVAILABLE, Code.DEADLINE_EXCEEDED -> OFFLINE
                Code.PERMISSION_DENIED -> NOT_ALLOWED
                else -> UNKNOWN
            }
            else -> UNKNOWN
        }
    }
}
