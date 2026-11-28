package com.skd.notebook.ui.screens

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.skd.notebook.data.remote.AccountProblem
import com.skd.notebook.data.remote.AccountService
import com.skd.notebook.data.repository.AccountBackup
import com.skd.notebook.ui.auth.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Deactivates the account. Kept in a view model so that turning the phone while it works neither stops it
 * nor starts it a second time.
 */
class DeactivationViewModel(application: Application) : AndroidViewModel(application) {

    sealed class State {
        object Idle : State()
        object Working : State()
        /** Nothing changed: the account is still active and the phone still has everything. */
        class Failed(val problem: AccountProblem) : State()
        /** Deactivated and signed out. */
        object Done : State()
    }

    private val account = AccountService()
    private val backup = AccountBackup(application)

    private val current = MutableLiveData<State>(State.Idle)
    val state: LiveData<State> get() = current

    /**
     * In this order, so that nothing can be lost: everything on the phone goes to the account, then the
     * account is marked deactivated, and only once the server has confirmed that is the phone cleared.
     */
    fun deactivate() {
        if (current.value == State.Working) return
        current.value = State.Working
        viewModelScope.launch {
            current.value = try {
                // Asked first because it fails quickly and changes nothing when there is no connection.
                account.isDeactivated()
                backup.complete()
                // Once the change is on its way, signing out has to follow even if the screen is closed.
                withContext(NonCancellable) {
                    account.deactivate()
                    Session.signOut(getApplication(), forgetPersonalDetails = true)
                }
                State.Done
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed(AccountProblem.of(e))
            }
        }
    }

    /** The failure has been shown to the user. */
    fun failureShown() {
        if (current.value is State.Failed) current.value = State.Idle
    }
}
