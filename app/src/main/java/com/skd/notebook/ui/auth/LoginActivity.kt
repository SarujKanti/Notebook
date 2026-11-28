package com.skd.notebook.ui.auth

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.skd.notebook.ui.BaseActivity
import com.skd.notebook.ui.dismissQuietly
import com.skd.notebook.ui.showAppDialog
import androidx.core.view.WindowCompat
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.material.button.MaterialButton
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.skd.notebook.R
import com.skd.notebook.ui.MainActivity
import com.skd.notebook.widget.WidgetUpdater

class LoginActivity : BaseActivity() {

    // Nothing private is shown here, so no App Lock prompt (the home screen asks, once).
    override val usesAppLock: Boolean get() = false

    private lateinit var auth: FirebaseAuth
    private lateinit var googleSignInClient: GoogleSignInClient

    private lateinit var btnGoogle: MaterialButton
    private lateinit var btnSkip: TextView
    private lateinit var signInSkeleton: View
    private lateinit var tvError: TextView

    /** Checks, after signing in, whether the account is deactivated. */
    private lateinit var gate: AccountGateViewModel
    private var gateDialog: AlertDialog? = null
    private var noticeDialog: AlertDialog? = null

    companion object {
        /** Set when arriving here because the account was just deactivated. */
        const val EXTRA_ACCOUNT_DEACTIVATED = "extra_account_deactivated"
        private const val RC_SIGN_IN = 9001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = FirebaseAuth.getInstance()
        WindowCompat.setDecorFitsSystemWindows(window, true)
        // Dark gradient screen: match the status bar to the gradient top (honored on Android 14 and below;
        // on newer versions the gradient itself draws behind the bar in the same color).
        window.statusBarColor = androidx.core.content.ContextCompat.getColor(this, R.color.colorSplashTop)

        // Signed in already: straight on, unless it was never found out whether the account may be used.
        if (auth.currentUser != null && !PendingAccountCheck.isPending(this)) { goToMain(); return }

        setContentView(R.layout.activity_login)

        btnGoogle   = findViewById(R.id.btnGoogleSignIn)
        btnSkip     = findViewById(R.id.btnSkip)
        signInSkeleton = findViewById(R.id.skeletonSignIn)
        tvError     = findViewById(R.id.tvError)

        btnSkip.setOnClickListener {
            getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(MainActivity.KEY_GUEST_MODE, true).apply()
            WidgetUpdater.refreshPinnedWidget(this)
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                putExtra(MainActivity.EXTRA_SHOW_GUEST_DIALOG, true)
            })
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }

        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.default_web_client_id))
            .requestEmail()
            .build()
        googleSignInClient = GoogleSignIn.getClient(this, gso)

        btnGoogle.setOnClickListener {
            tvError.visibility = View.GONE
            setLoading(true)
            startActivityForResult(googleSignInClient.signInIntent, RC_SIGN_IN)
        }

        gate = ViewModelProvider(this)[AccountGateViewModel::class.java]
        gate.state.observe(this) { showGate(it) }
        // The app was closed before the check finished: finish it now.
        if (PendingAccountCheck.isPending(this) && gate.state.value == AccountGateViewModel.State.Idle) gate.check()
        if (intent.getBooleanExtra(EXTRA_ACCOUNT_DEACTIVATED, false)) showDeactivatedNotice()
    }

    override fun onDestroy() {
        // A recreated screen shows these again; closing them here must not count as an answer.
        gateDialog?.dismissQuietly()
        noticeDialog?.dismissQuietly()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RC_SIGN_IN) {
            val task = GoogleSignIn.getSignedInAccountFromIntent(data)
            try {
                val account    = task.getResult(ApiException::class.java)
                val credential = GoogleAuthProvider.getCredential(account.idToken, null)
                PendingAccountCheck.start(this)
                auth.signInWithCredential(credential)
                    .addOnSuccessListener { gate.check() }
                    .addOnFailureListener { e ->
                        PendingAccountCheck.finish(this)
                        setLoading(false)
                        tvError.text       = e.localizedMessage ?: getString(R.string.sign_in_failed)
                        tvError.visibility = View.VISIBLE
                    }
            } catch (e: ApiException) {
                setLoading(false)
                if (e.statusCode != 0) {          // 0 = user cancelled — silent fail
                    tvError.text       = getString(R.string.sign_in_failed_code_format, e.statusCode)
                    tvError.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun setLoading(show: Boolean) {
        // The button turns into a shimmering bar of the same size while signing in.
        signInSkeleton.visibility = if (show) View.VISIBLE else View.GONE
        btnGoogle.visibility      = if (show) View.GONE else View.VISIBLE
        // Skipping half-way through signing in would leave it unfinished.
        btnSkip.isEnabled = !show
        btnSkip.alpha     = if (show) 0.4f else 0.85f
    }

    // ─── Deactivated accounts ───

    private fun showGate(state: AccountGateViewModel.State) {
        gateDialog?.dismissQuietly()
        gateDialog = null
        if (state != AccountGateViewModel.State.Idle) setLoading(state != AccountGateViewModel.State.Refused)
        when (state) {
            AccountGateViewModel.State.Idle, AccountGateViewModel.State.Working -> Unit
            AccountGateViewModel.State.Deactivated -> gateDialog = askToReactivate()
            is AccountGateViewModel.State.Failed -> gateDialog = showGateFailure(state)
            AccountGateViewModel.State.Allowed -> {
                getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(MainActivity.KEY_GUEST_MODE, false).apply()
                goToMain()
            }
            AccountGateViewModel.State.Refused -> {
                gate.refusalShown()
                // Someone who was using the app as a guest goes back to doing that, notes and all.
                val guest = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean(MainActivity.KEY_GUEST_MODE, false)
                if (guest) goToMain()
            }
        }
    }

    private fun askToReactivate() = showAppDialog(
        title = getString(R.string.reactivate_title),
        subtitle = auth.currentUser?.email,
        icon = R.drawable.ic_account,
        message = getString(R.string.reactivate_message),
        positiveText = getString(R.string.reactivate),
        onPositive = { gate.reactivate() },
        negativeText = getString(R.string.not_now),
        onCancel = { gate.giveUp() },
        cancelable = false
    )

    private fun showGateFailure(failure: AccountGateViewModel.State.Failed) = showAppDialog(
        title = getString(
            if (failure.reactivating) R.string.reactivating_failed_title else R.string.account_check_failed_title
        ),
        icon = R.drawable.ic_info,
        message = getString(failure.problem.message),
        positiveText = getString(R.string.try_again),
        onPositive = { if (failure.reactivating) gate.reactivate() else gate.check() },
        onCancel = { gate.giveUp() },
        cancelable = false
    )

    /** Confirms a deactivation, once; the extra is dropped when the message has been read. */
    private fun showDeactivatedNotice() {
        val read = { intent.removeExtra(EXTRA_ACCOUNT_DEACTIVATED) }
        noticeDialog = showAppDialog(
            title = getString(R.string.account_deactivated_title),
            icon = R.drawable.ic_person_off,
            message = getString(R.string.account_deactivated_message),
            positiveText = getString(R.string.ok),
            onPositive = read,
            negativeText = null,
            onCancel = read
        )
    }

    private fun goToMain() {
        WidgetUpdater.refreshPinnedWidget(this)
        startActivity(Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }
}
