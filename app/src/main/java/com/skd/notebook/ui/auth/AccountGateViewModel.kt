package com.skd.notebook.ui.auth

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.skd.notebook.data.remote.AccountProblem
import com.skd.notebook.data.remote.AccountService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Stands between signing in and the notes: a deactivated account gets in only after the user agrees to
 * reactivate it.
 */
class AccountGateViewModel(application: Application) : AndroidViewModel(application) {

    sealed class State {
        object Idle : State()
        /** Checking the account, or reactivating it. */
        object Working : State()
        /** Waiting for the user to choose: reactivate, or not now. */
        object Deactivated : State()
        class Failed(val problem: AccountProblem, val reactivating: Boolean) : State()
        /** Go on to the notes. */
        object Allowed : State()
        /** The sign-in was given up, and the account signed out again. */
        object Refused : State()
    }

    private val account = AccountService()

    private val current = MutableLiveData<State>(State.Idle)
    val state: LiveData<State> get() = current

    /** Finds out whether the signed-in account is deactivated. */
    fun check() = work(reactivating = false) {
        val deactivated = try {
            account.isDeactivated()
        } catch (e: Exception) {
            // If the server's rules don't allow the record to be read, no account can have been marked
            // deactivated either, so nobody is locked out over it.
            if (AccountProblem.of(e) != AccountProblem.NOT_ALLOWED) throw e
            false
        }
        if (deactivated) State.Deactivated else allow()
    }

    /** The user agreed to bring the account back. */
    fun reactivate() = work(reactivating = true) {
        account.reactivate()
        allow()
    }

    /** "Not now", or giving up after a failure: sign out again and leave the account as it was. */
    fun giveUp() {
        Session.signOutOfAccount(getApplication())
        PendingAccountCheck.finish(getApplication())
        current.value = State.Refused
    }

    /** The screen has gone back to how it was before the sign-in. */
    fun refusalShown() {
        if (current.value == State.Refused) current.value = State.Idle
    }

    private fun allow(): State {
        PendingAccountCheck.finish(getApplication())
        return State.Allowed
    }

    private fun work(reactivating: Boolean, task: suspend () -> State) {
        if (current.value == State.Working) return
        current.value = State.Working
        viewModelScope.launch {
            current.value = try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(AccountProblem.of(e), reactivating)
            }
        }
    }
}
