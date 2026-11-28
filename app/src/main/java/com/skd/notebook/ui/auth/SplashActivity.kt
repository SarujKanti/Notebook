package com.skd.notebook.ui.auth

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.skd.notebook.ui.BaseActivity
import androidx.core.view.WindowCompat
import com.google.firebase.auth.FirebaseAuth
import com.skd.notebook.R
import com.skd.notebook.ui.MainActivity

@SuppressLint("CustomSplashScreen")
class SplashActivity : BaseActivity() {

    // Nothing private is shown here, so no App Lock prompt (the home screen asks, once).
    override val usesAppLock: Boolean get() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        // Dark gradient screen: match the status bar to the gradient top (honored on Android 14 and below;
        // on newer versions the gradient itself draws behind the bar in the same color).
        window.statusBarColor = androidx.core.content.ContextCompat.getColor(this, R.color.colorSplashTop)
        setContentView(R.layout.activity_splash)

        Handler(Looper.getMainLooper()).postDelayed({
            val isGuest = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(MainActivity.KEY_GUEST_MODE, false)
            val signedInOrGuest = FirebaseAuth.getInstance().currentUser != null || isGuest
            // A sign-in whose account check never finished goes back to the login screen to finish it.
            val next = if (signedInOrGuest && !PendingAccountCheck.isPending(this)) {
                Intent(this, MainActivity::class.java)
            } else {
                Intent(this, LoginActivity::class.java)
            }
            startActivity(next)
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
            finish()
        }, 1800L)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Disable back press during splash
    }
}
