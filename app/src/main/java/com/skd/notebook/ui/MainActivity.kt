package com.skd.notebook.ui

import com.skd.notebook.util.FontStyles
import com.skd.notebook.util.dimenPx
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.core.widget.doAfterTextChanged
import android.widget.ImageView
import android.content.res.ColorStateList
import com.google.android.material.color.MaterialColors
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.WindowCompat
import androidx.drawerlayout.widget.DrawerLayout
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.SimpleItemAnimator
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import com.skd.notebook.R
import com.skd.notebook.util.fillWidthOnTablet
import com.skd.notebook.util.noteGridColumns
import com.skd.notebook.data.local.NoteEntity
import com.skd.notebook.data.remote.AccountService
import com.skd.notebook.data.remote.SyncProblem
import com.skd.notebook.data.remote.SyncStatus
import com.skd.notebook.data.sync.CloudSync
import com.skd.notebook.util.AppSettings
import com.skd.notebook.util.ProfilePhoto
import com.skd.notebook.util.NoteColors
import com.skd.notebook.util.NoteImages
import com.skd.notebook.util.SortOrder
import com.skd.notebook.ui.auth.LoginActivity
import com.skd.notebook.ui.auth.PendingAccountCheck
import com.skd.notebook.ui.auth.Session
import com.skd.notebook.ui.screens.AboutActivity
import com.skd.notebook.ui.screens.ArchiveActivity
import com.skd.notebook.ui.screens.BinActivity
import com.skd.notebook.ui.screens.FoldersActivity
import com.skd.notebook.ui.screens.SearchActivity
import com.skd.notebook.ui.screens.SettingsActivity
import com.skd.notebook.util.appVersionLabel
import com.skd.notebook.util.keepClearOfSystemBars
import com.skd.notebook.util.peekCircleOnScroll
import com.skd.notebook.util.popIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

class MainActivity : BaseActivity() {

    companion object {
        private const val LOGOUT_SYNC_TIMEOUT_MS = 8_000L
        /** Set on the launch intent by the "New Note" widget. */
        const val ACTION_NEW_NOTE = "com.skd.notebook.ACTION_NEW_NOTE"
        /** Note id extra set by the "Pinned Notes" widget when a list item is tapped. */
        const val EXTRA_NOTE_ID = "extra_note_id"
        /** Set by LoginActivity's Skip button so MainActivity shows the local-storage notice once. */
        const val EXTRA_SHOW_GUEST_DIALOG = "extra_show_guest_dialog"

        const val PREFS_NAME = "notebook_prefs"
        /** Whether the user chose "Skip" on the login screen and is browsing without an account. */
        const val KEY_GUEST_MODE = "guest_mode"
        /** The display name the user typed in Edit profile. */
        const val KEY_CUSTOM_NAME = "custom_display_name"
    }

    private lateinit var viewModel: NoteViewModel
    private lateinit var adapter: NoteAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var fabAdd: View
    private lateinit var tvSectionTitle: TextView
    private lateinit var layoutEmpty: LinearLayout
    private lateinit var btnToggleLayout: ImageButton
    private lateinit var btnMenu: ImageButton
    private lateinit var drawerLayout: DrawerLayout
    private lateinit var tvSort: TextView
    private lateinit var skeletonNotes: View
    private lateinit var tvEmptyTitle: TextView
    private lateinit var tvEmptySub: TextView

    /** Which notes the home list shows: everything, or only pinned ones (the pill row). */
    private enum class HomeFilter { ALL, PINNED }
    private var filter = HomeFilter.ALL
    private class HomeChip(val root: View, val count: TextView)
    private val chips = mutableMapOf<String, HomeChip>()

    private var isGridLayout = true
    private var latestNotes: List<NoteEntity> = emptyList()
    private var appliedSort: com.skd.notebook.util.SortOrder? = null
    private var appliedGrid = true
    private var staggeredManager: StaggeredGridLayoutManager? = null

    // Currently open note editor sheet (if any) — used to force a save if the
    // activity is paused/finished while it's still showing.
    private var activeNoteDialog: BottomSheetDialog? = null
    private var pendingNoteSave: (() -> Unit)? = null

    /** Watches, while this screen shows, for the account being deactivated elsewhere. */
    private var deactivationWatch: ListenerRegistration? = null
    private var leavingAccount = false

    // Lets a guest sign in with Google directly from here (drawer item or the
    // guest-mode dialog) without detouring through LoginActivity.
    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val account    = task.getResult(ApiException::class.java)
            val credential = GoogleAuthProvider.getCredential(account.idToken, null)
            PendingAccountCheck.start(this)
            FirebaseAuth.getInstance().signInWithCredential(credential)
                .addOnSuccessListener { onGuestSignedIn() }
                .addOnFailureListener { e ->
                    PendingAccountCheck.finish(this)
                    Snackbar.make(recyclerView, e.localizedMessage ?: getString(R.string.sign_in_failed), Snackbar.LENGTH_LONG).show()
                }
        } catch (e: ApiException) {
            if (e.statusCode != 0) {   // 0 = user cancelled — silent
                Snackbar.make(recyclerView, getString(R.string.sign_in_failed_code_format, e.statusCode), Snackbar.LENGTH_LONG).show()
            }
        }
    }

    /** Same flow as LoginActivity's "Continue with Google" button. */
    private fun startGoogleSignIn() {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.default_web_client_id))
            .requestEmail()
            .build()
        googleSignInLauncher.launch(GoogleSignIn.getClient(this, gso).signInIntent)
    }

    /**
     * The login screen checks the account (it may be deactivated) before anything is sent to it, then comes
     * back here signed in.
     */
    private fun onGuestSignedIn() {
        lifecycleScope.launch {
            // The notes made as a guest are only on this phone: flag them all, so that they are sent to the account.
            viewModel.markEverythingUnsynced()
            goToLogin()
        }
    }

    private val noteColors = NoteColors.PALETTE

    // ─── Lifecycle ───────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A sign-in whose account check never finished goes back to the login screen: no notes until then.
        if (PendingAccountCheck.isPending(this)) {
            goToLogin()
            return
        }
        WindowCompat.setDecorFitsSystemWindows(window, true)
        setContentView(R.layout.activity_main)

        drawerLayout    = findViewById(R.id.drawerLayout)
        recyclerView    = findViewById(R.id.recyclerView)
        fabAdd          = findViewById(R.id.fabAdd)
        tvSectionTitle  = findViewById(R.id.tvSectionTitle)
        layoutEmpty     = findViewById(R.id.layoutEmpty)
        btnToggleLayout = findViewById(R.id.btnToggleLayout)
        btnMenu         = findViewById(R.id.btnMenu)

        viewModel = ViewModelProvider(this)[NoteViewModel::class.java]
        adapter   = NoteAdapter(
            onClick     = { note -> showNoteDialog(note) },
            onLongClick = { /* press and hold now drags the note to a new place (see NoteDragCallback) */ },
            onPinClick  = { note -> viewModel.togglePin(note) },
            onMoreClick = { note -> showNoteActions(note) }
        )

        skeletonNotes = findViewById(R.id.skeletonNotes)
        tvEmptyTitle = findViewById(R.id.tvEmptyTitle)
        tvEmptySub   = findViewById(R.id.tvEmptySub)
        tvSort       = findViewById(R.id.tvSort)

        setupRecyclerView()
        setupSwipeToDelete()
        setupDrawer()
        setupHomeHeader()

        // When sync state changes (spinner on/off), recheck empty state immediately.
        // Without this, if notes list is already empty when isSyncing flips to false,
        // activeNotes.observe never re-fires and "No notes" never appears.
        viewModel.isSyncing.observe(this) { refreshEmptyState() }

        // A new or just-edited note jumps to the top of the list (sorted newest-first), so
        // scroll up to show it. NEVER do this when the list shrank (swipe-to-delete, bin,
        // archive): scrolling while an item is being removed makes the staggered grid
        // blank out until the next update.
        var firstNoteId: String? = null
        var lastCount = -1
        viewModel.activeNotes.observe(this) { unsorted ->
            latestNotes = unsorted
            appliedSort = AppSettings.sortOrder(this)
            updateChipCounts()
            val notes = visibleNotes()
            updateSectionTitle(notes.size)
            val newFirstId = notes.firstOrNull()?.id
            // "Jump to top" only makes sense when the newest note is what sits at the top.
            val noteMovedToTop = appliedSort == com.skd.notebook.util.SortOrder.NEWEST &&
                lastCount >= 0 && notes.size >= lastCount &&
                newFirstId != null && newFirstId != firstNoteId
            firstNoteId = newFirstId
            lastCount = notes.size
            adapter.submitList(notes) {
                // scrollToPosition() called right here is swallowed by the staggered grid
                // while the "move to top" item animation is still in flight, so wait for
                // that layout pass and then anchor position 0 to the very top edge.
                if (noteMovedToTop) recyclerView.post {
                    staggeredManager?.scrollToPositionWithOffset(0, 0)
                }
            }
            refreshEmptyState()
        }

        viewModel.archivedNotes.observe(this) { setChipCount(CHIP_ARCHIVED, it.size) }
        viewModel.folders.observe(this) {
            adapter.setFolders(it)
            setChipCount(CHIP_FOLDERS, it.size)
        }
        viewModel.startRealtimeSync()

        fabAdd.peekCircleOnScroll(recyclerView, findViewById(R.id.fabAddIcon)) { showNoteDialog(null) }
        fabAdd.popIn()
        btnMenu.setOnClickListener         { drawerLayout.openDrawer(GravityCompat.START) }

        // Search pill → open SearchActivity
        findViewById<MaterialCardView>(R.id.cardSearch).setOnClickListener {
            startActivity(Intent(this, SearchActivity::class.java))
            overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        }

        handleWidgetIntent(intent)

        if (intent.getBooleanExtra(EXTRA_SHOW_GUEST_DIALOG, false)) {
            intent.removeExtra(EXTRA_SHOW_GUEST_DIALOG)
            showGuestModeDialog()
        }
    }

    private fun isGuestMode() =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_GUEST_MODE, false)

    override fun onStart() {
        super.onStart()
        val signedOut = FirebaseAuth.getInstance().currentUser == null && !isGuestMode()
        // An account still being checked belongs to the login screen too. It must not be watched from here:
        // signing it out as deactivated would also remove the notes a guest made on this phone.
        if (signedOut || PendingAccountCheck.isPending(this)) {
            goToLogin()
            return
        }
        // Deactivated on another phone? Then this one signs out too.
        deactivationWatch = AccountService().watchDeactivation { leaveDeactivatedAccount() }
    }

    override fun onStop() {
        deactivationWatch?.remove()
        deactivationWatch = null
        super.onStop()
    }

    private fun leaveDeactivatedAccount() {
        if (leavingAccount) return
        leavingAccount = true
        // Save what is being typed while still signed in, so that it reaches the account.
        pendingNoteSave?.invoke()
        activeNoteDialog?.dismiss()
        lifecycleScope.launch {
            withTimeoutOrNull(LAST_SAVE_WAIT_MS) { viewModel.awaitLastSave() }
            // Signing out removes the notes from this phone: send any the account hasn't confirmed first.
            viewModel.syncNow(LOGOUT_SYNC_TIMEOUT_MS)
            Session.signOut(this@MainActivity, forgetPersonalDetails = true)
            Session.openLogin(this@MainActivity, deactivated = true)
            finish()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWidgetIntent(intent)
    }

    // ─── Home screen widget launches ────────────────────────────────────────

    /**
     * Reached either from the "New Note" widget (opens the new-note sheet) or
     * from tapping a note inside the "Pinned Notes" widget (opens that note).
     */
    private fun handleWidgetIntent(intent: Intent) {
        if (intent.action == ACTION_NEW_NOTE) {
            showNoteDialog(null)
            intent.action = null
        }
        val noteId = intent.getStringExtra(EXTRA_NOTE_ID)
        if (noteId != null) {
            intent.removeExtra(EXTRA_NOTE_ID)
            lifecycleScope.launch {
                viewModel.getNoteById(noteId)?.let { showNoteDialog(it) }
            }
        }
    }

    // Reset drawer highlight to "Notes" every time we return to MainActivity
    // (e.g. after pressing back from Folders / Archive / Bin)
    override fun onResume() {
        super.onResume()
        applySettingsChanges()
    }

    /** Picks up a new default sorting / view chosen in Settings while this screen was behind. */
    private fun applySettingsChanges() {
        val sort = AppSettings.sortOrder(this)
        if (appliedSort != null && sort != appliedSort) {
            appliedSort = sort
            // A new sorting always starts from the top of the list, not wherever it was scrolled to.
            // (scrollToPosition is swallowed by the staggered grid mid-update, so wait for the layout.)
            adapter.submitList(visibleNotes()) {
                recyclerView.post { staggeredManager?.scrollToPositionWithOffset(0, 0) }
            }
        }
        updateSortLabel()
        val grid = AppSettings.gridView(this)
        if (grid != appliedGrid) setGridLayout(grid)
    }

    // Force-save the note editor if it's still open when the app is backgrounded,
    // the activity finishes, or the process is about to be killed — onPause is
    // guaranteed to run before any of those, unlike the dialog's dismiss callback.
    override fun onPause() {
        super.onPause()
        if (activeNoteDialog?.isShowing == true) pendingNoteSave?.invoke()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
            drawerLayout.closeDrawer(GravityCompat.START)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ─── Drawer ──────────────────────────────────────────────────────────────

    /** Returns the name to show: custom override → Firebase displayName → email prefix */
    private fun resolvedDisplayName(): String {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val custom = prefs.getString(KEY_CUSTOM_NAME, null)
        if (!custom.isNullOrEmpty()) return custom
        val user = FirebaseAuth.getInstance().currentUser
        return user?.displayName?.takeIf { it.isNotEmpty() }
            ?: user?.email?.substringBefore('@') ?: getString(R.string.user_placeholder)
    }

    // The system photo picker: it hands back only the one image the user taps, so the app needs no
    // storage or media permission (this is what Google Play asks apps to use for one-off picks).
    private var onPhotoPicked: ((Uri) -> Unit)? = null
    private val photoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPhotoPicked?.invoke(uri)
    }

    /** Edit profile: name and picture. Nothing is saved until Save, so Cancel throws changes away. */
    private fun showEditNameDialog(currentName: String, onSaved: (String) -> Unit) {
        val dialog = BottomSheetDialog(this, R.style.ThemeOverlay_NoteBook_GlassSheet).also { it.applyGlassBackdrop() }
        val view   = LayoutInflater.from(dialog.context).inflate(R.layout.dialog_edit_name, null)

        val etName    = view.findViewById<TextInputEditText>(R.id.etEditName)
        val btnClose  = view.findViewById<ImageButton>(R.id.btnEditNameClose)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btnEditNameCancel)
        val btnSave   = view.findViewById<MaterialButton>(R.id.btnEditNameSave)
        val ivAvatar  = view.findViewById<ImageView>(R.id.ivEditAvatar)
        val tvInitial = view.findViewById<TextView>(R.id.tvEditAvatarInitial)
        val btnRemove = view.findViewById<View>(R.id.btnRemovePhoto)

        view.findViewById<TextView>(R.id.tvEditEmail).text = FirebaseAuth.getInstance().currentUser?.email.orEmpty()
        etName.setText(currentName)
        etName.setSelection(etName.text?.length ?: 0)

        // Picture changes wait here until Save.
        var pendingPhoto: Bitmap? = null
        var removePhoto = false

        // Save is only available when there is something to save: a new name or a picture change.
        fun refreshSave() {
            val typed = etName.text?.toString()?.trim().orEmpty()
            btnSave.isEnabled = (typed.isNotEmpty() && typed != currentName) || pendingPhoto != null || removePhoto
        }

        fun renderAvatar() {
            val photo = pendingPhoto ?: if (removePhoto) null else ProfilePhoto.load(this)
            if (photo != null) {
                ivAvatar.setImageBitmap(photo)
                tvInitial.visibility = View.GONE
            } else {
                ivAvatar.setImageDrawable(null)
                tvInitial.text = (etName.text?.toString()?.trim()?.ifEmpty { currentName } ?: currentName)
                    .firstOrNull()?.uppercaseChar()?.toString() ?: "U"
                tvInitial.visibility = View.VISIBLE
            }
            // Remove keeps its place (so the two buttons never jump); it is only usable while there is a picture.
            btnRemove.isEnabled = photo != null
            btnRemove.alpha = if (photo != null) 1f else 0.4f
            refreshSave()
        }
        renderAvatar()
        etName.doAfterTextChanged { renderAvatar() } // the initial in the avatar follows the name as it is typed
        etName.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                if (btnSave.isEnabled) btnSave.performClick()
                true
            } else false
        }

        val choosePhoto = {
            onPhotoPicked = { uri ->
                val bitmap = ProfilePhoto.decode(this, uri)
                if (bitmap == null) {
                    Snackbar.make(view, getString(R.string.picture_open_failed), Snackbar.LENGTH_SHORT).show()
                } else {
                    pendingPhoto = bitmap
                    removePhoto = false
                    renderAvatar()
                }
            }
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        view.findViewById<View>(R.id.avatarBlock).setOnClickListener { choosePhoto() }
        view.findViewById<View>(R.id.btnChangePhoto).setOnClickListener { choosePhoto() }
        btnRemove.setOnClickListener {
            pendingPhoto = null
            removePhoto = true
            renderAvatar()
        }
        dialog.setOnDismissListener { onPhotoPicked = null }

        val dismiss = { dialog.dismiss() }
        btnClose.setOnClickListener  { dismiss() }
        btnCancel.setOnClickListener { dismiss() }

        btnSave.setOnClickListener {
            val newName = etName.text?.toString()?.trim()?.ifEmpty { resolvedDisplayName() } ?: resolvedDisplayName()
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_CUSTOM_NAME, newName).apply()
            when {
                pendingPhoto != null -> ProfilePhoto.save(this, pendingPhoto!!)
                removePhoto -> ProfilePhoto.remove(this)
            }
            onSaved(newName)
            refreshProfilePhoto()
            dismiss()
        }

        dialog.setContentView(view)
        val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        sheet?.let {
            BottomSheetBehavior.from(it).apply {
                state         = BottomSheetBehavior.STATE_EXPANDED
                skipCollapsed = true
            }
        }

        dialog.show()
        FontStyles.applyToTree(dialog.window?.decorView)
    }

    /** Shows the saved picture (if any) in the drawer avatar and the dashboard's top-right button. */
    private fun refreshProfilePhoto() {
        val photo = if (isGuestMode()) null else ProfilePhoto.load(this)
        val header = findViewById<View>(R.id.navHeader)
        val navAvatar = header.findViewById<ImageView>(R.id.ivNavAvatar)
        val navInitial = header.findViewById<View>(R.id.tvNavInitial)
        val profilePhoto = findViewById<ImageView>(R.id.ivProfilePhoto)
        val profileIcon = findViewById<View>(R.id.ivProfileIcon)

        if (photo != null) {
            navAvatar.setImageBitmap(photo)
            profilePhoto.setImageBitmap(photo)
        }
        navAvatar.visibility = if (photo != null) View.VISIBLE else View.GONE
        navInitial.visibility = if (photo != null) View.GONE else View.VISIBLE
        profilePhoto.visibility = if (photo != null) View.VISIBLE else View.GONE
        profileIcon.visibility = if (photo != null) View.GONE else View.VISIBLE
    }

    private fun applyDrawerName(name: String) {
        findViewById<TextView>(R.id.tvNavName).text = name
        findViewById<TextView>(R.id.tvNavInitial).text = name.firstOrNull()?.uppercaseChar()?.toString() ?: "U"
    }

    /**
     * Tapping the profile picture shows it large (name on top, Edit below). A guest has no profile,
     * so they are invited to log in instead.
     */
    private fun openProfilePhoto() {
        if (isGuestMode()) {
            openEditProfile()
            return
        }
        drawerLayout.closeDrawer(GravityCompat.START)
        showProfilePhoto(resolvedDisplayName(), ProfilePhoto.load(this)) { openEditProfile() }
    }

    /** Edit profile for a signed-in user; a guest has no profile, so they are invited to log in. */
    private fun openEditProfile() {
        drawerLayout.closeDrawer(GravityCompat.START)
        if (isGuestMode()) {
            showGuestModeDialog()
            return
        }
        showEditNameDialog(resolvedDisplayName(), ::applyDrawerName)
    }

    /** One menu row. [items] is what its count badge counts (null: no badge). */
    private class NavItem(
        val icon: Int,
        val title: String,
        val items: LiveData<out List<*>>? = null,
        val action: () -> Unit
    )

    private fun setupDrawer() {
        val header       = findViewById<View>(R.id.navHeader)
        val tvName       = header.findViewById<TextView>(R.id.tvNavName)
        val tvEmail      = header.findViewById<TextView>(R.id.tvNavEmail)
        val tvInitial    = header.findViewById<TextView>(R.id.tvNavInitial)
        val ivEditPencil = header.findViewById<View>(R.id.ivNavEditPencil)
        val ivNavAvatar  = header.findViewById<View>(R.id.ivNavAvatar)
        val footer       = findViewById<View>(R.id.navFooter)

        // The drawer is drawn under the status and navigation bars; keep its content clear of them.
        // Measured from the drawer panel itself: the header and footer move as the panel scrolls.
        val panel = findViewById<View>(R.id.navDrawer)
        header.keepClearOfSystemBars(top = true, anchor = panel)
        footer.keepClearOfSystemBars(top = false, bottom = true, anchor = panel)

        findViewById<TextView>(R.id.tvNavVersion).text = getString(R.string.version_format, appVersionLabel())

        val guest = isGuestMode()
        val user = FirebaseAuth.getInstance().currentUser

        fun applyName(name: String) = applyDrawerName(name)

        if (guest) {
            // Guest: no account to attach a name to, so show a fixed placeholder
            // and don't let it be edited/saved as if it were a real profile name.
            applyName(getString(R.string.unknown_user))
            tvEmail.text = ""
            ivEditPencil.visibility = View.GONE
            tvName.isClickable    = false
            tvInitial.isClickable = false
        } else {
            applyName(resolvedDisplayName())
            tvEmail.text = user?.email ?: ""
            ivEditPencil.visibility = View.VISIBLE

            // ── In the drawer, tapping the picture, name or pencil goes straight to Edit profile ─
            val clickToEdit = View.OnClickListener { openEditProfile() }
            tvName.setOnClickListener(clickToEdit)
            tvInitial.setOnClickListener(clickToEdit)
            ivNavAvatar.setOnClickListener(clickToEdit)   // the photo replaces the initial once one is set
            ivEditPencil.setOnClickListener(clickToEdit)
        }

        // "Note" in the text color, "Stack" in the app purple.
        val brand = findViewById<TextView>(R.id.tvNavBrand)
        val brandName = getString(R.string.app_name)
        brand.text = SpannableString(brandName).apply {
            val purple = MaterialColors.getColor(brand, androidx.appcompat.R.attr.colorPrimary)
            setSpan(ForegroundColorSpan(purple), 4, brandName.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        buildDrawerMenu()
        observeSyncState(guest)
        refreshProfilePhoto()
        if (!guest) {
            // After logging in again the picture is on the account, not on this device yet.
            lifecycleScope.launch {
                if (ProfilePhoto.restoreFromCloud(this@MainActivity) != null) refreshProfilePhoto()
            }
        }

        // Bottom button: Logout, or Login for a guest.
        val authTitle = findViewById<TextView>(R.id.tvNavAuth)
        val authIcon  = findViewById<ImageView>(R.id.ivNavAuth)
        authTitle.text = if (guest) getString(R.string.login) else getString(R.string.logout)
        if (guest) {
            authIcon.setImageResource(R.drawable.ic_google)
            authIcon.imageTintList = null
        } else {
            authIcon.setImageResource(R.drawable.ic_logout)
            authIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.drawer_logout_text))
        }
        findViewById<View>(R.id.btnNavAuth).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            if (guest) startGoogleSignIn() else trySignOut()
        }
    }

    /**
     * Notes (selected, as this is the notes screen), Folders, Archived and Bin, each with a live count,
     * then Settings and About, all with the same spacing.
     */
    private fun buildDrawerMenu() {
        val menu = findViewById<LinearLayout>(R.id.navMenu)
        menu.removeAllViews()
        val items = listOf(
            NavItem(R.drawable.ic_notes, getString(R.string.notes), viewModel.activeNotes) { /* already here */ },
            NavItem(R.drawable.ic_folder, getString(R.string.folders_title), viewModel.folders) {
                startActivity(Intent(this, FoldersActivity::class.java))
            },
            NavItem(R.drawable.ic_archive, getString(R.string.archived), viewModel.archivedNotes) {
                startActivity(Intent(this, ArchiveActivity::class.java))
            },
            NavItem(R.drawable.ic_delete, getString(R.string.bin_title), viewModel.binNotes) {
                startActivity(Intent(this, BinActivity::class.java))
            },
            NavItem(R.drawable.ic_settings, getString(R.string.settings)) {
                startActivity(Intent(this, SettingsActivity::class.java))
            },
            NavItem(R.drawable.ic_info, getString(R.string.about)) {
                startActivity(Intent(this, AboutActivity::class.java))
            }
        )
        items.forEachIndexed { index, item ->
            val selected = index == 0
            val row = layoutInflater.inflate(R.layout.item_drawer_row, menu, false)
            row.findViewById<ImageView>(R.id.rowIcon).setImageResource(item.icon)
            row.findViewById<TextView>(R.id.rowTitle).text = item.title

            // The count badge follows the notes, folders, archive and bin as they change.
            val badge = row.findViewById<TextView>(R.id.rowCount)
            item.items?.let { source ->
                badge.visibility = View.VISIBLE
                source.observe(this) { badge.text = it.size.toString() }
            }

            if (selected) {
                row.findViewById<View>(R.id.rowTile).setBackgroundResource(R.drawable.bg_drawer_tile_selected)
                badge.setBackgroundResource(R.drawable.bg_drawer_badge_selected)
                badge.setTextColor(ContextCompat.getColor(this, R.color.colorOnPrimary))
            }
            row.findViewById<View>(R.id.rowContent).setOnClickListener {
                drawerLayout.closeDrawer(GravityCompat.START)
                item.action()
            }
            menu.addView(row)
        }
    }

    // ─── RecyclerView ────────────────────────────────────────────────────────

    private fun setupRecyclerView() {
        isGridLayout = AppSettings.gridView(this)
        appliedGrid = isGridLayout
        val spanCount = if (isGridLayout) noteGridColumns() else 1
        staggeredManager = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL)
        // A note whose place changed is redrawn in place, not cross-faded: the fade copies a card and upsets the grid's spacing.
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
        recyclerView.layoutManager = staggeredManager
        recyclerView.adapter = adapter
    }

    private fun setGridLayout(grid: Boolean) {
        val spanCount = noteGridColumns()
        isGridLayout = grid
        appliedGrid = grid
        staggeredManager?.spanCount = if (grid) spanCount else 1
    }

    // ─── Home header: filter pills, sort, layout ─────────────────────────────

    /** Notes the list should show right now: the active notes, filtered by the chosen pill, then sorted. */
    private fun visibleNotes(): List<NoteEntity> {
        val base = if (filter == HomeFilter.PINNED) latestNotes.filter { it.isPinned } else latestNotes
        return AppSettings.sortOrder(this).apply(base)
    }

    private fun updateSectionTitle(count: Int) {
        val name = if (filter == HomeFilter.PINNED) getString(R.string.pinned) else getString(R.string.my_notes)
        tvSectionTitle.text = getString(R.string.section_title_format, name, count)
    }

    private fun refreshEmptyState() {
        val syncing = viewModel.isSyncing.value ?: true
        val empty   = visibleNotes().isEmpty()
        // Placeholder cards only while there is nothing to show yet; notes already on the phone are just shown.
        skeletonNotes.visibility = if (syncing && empty) View.VISIBLE else View.GONE
        layoutEmpty.visibility  = if (empty && !syncing) View.VISIBLE else View.GONE
        if (filter == HomeFilter.PINNED && latestNotes.isNotEmpty()) {
            tvEmptyTitle.text = getString(R.string.empty_pinned_title)
            tvEmptySub.text   = getString(R.string.empty_pinned_hint)
        } else {
            tvEmptyTitle.text = getString(R.string.empty_notes_title)
            tvEmptySub.text   = getString(R.string.empty_notes_hint)
        }
    }

    private fun setupHomeHeader() {
        // Filter pills (All Notes / Pinned / Folders / Archived) are commented out for now; the layout
        // block in activity_main.xml is commented out too. Remove both comments to bring them back.
        /*
        val row = findViewById<LinearLayout>(R.id.chipRow)
        row.removeAllViews()
        chips.clear()

        fun addChip(key: String, icon: Int, label: String, onClick: () -> Unit) {
            val view = layoutInflater.inflate(R.layout.item_home_chip, row, false)
            view.findViewById<ImageView>(R.id.chipIcon).setImageResource(icon)
            view.findViewById<TextView>(R.id.chipLabel).text = label
            view.setOnClickListener { onClick() }
            row.addView(view)
            chips[key] = HomeChip(view, view.findViewById(R.id.chipCount))
        }
        addChip(CHIP_ALL, R.drawable.ic_stat_notes, getString(R.string.all_notes)) { setFilter(HomeFilter.ALL) }
        addChip(CHIP_PINNED, R.drawable.ic_widget_pin, getString(R.string.pinned)) { setFilter(HomeFilter.PINNED) }
        // Folders and Archived are their own screens, so those pills open them.
        addChip(CHIP_FOLDERS, R.drawable.ic_stat_folder, getString(R.string.folders_title)) {
            startActivity(Intent(this, FoldersActivity::class.java))
        }
        addChip(CHIP_ARCHIVED, R.drawable.ic_stat_archive, getString(R.string.archived)) {
            startActivity(Intent(this, ArchiveActivity::class.java))
        }
        paintChips()
        */

        tvSort.setOnClickListener { showSortDialog() }
        btnToggleLayout.setOnClickListener { showLayoutDialog() }
        findViewById<View>(R.id.btnProfile).setOnClickListener { openProfilePhoto() }
        updateSortLabel()
    }

    private fun setFilter(newFilter: HomeFilter) {
        if (filter == newFilter) return
        filter = newFilter
        paintChips()
        val notes = visibleNotes()
        updateSectionTitle(notes.size)
        adapter.submitList(notes) { recyclerView.scrollToPosition(0) }
        refreshEmptyState()
    }

    /** The pill for the current filter is filled purple; the others are translucent. */
    private fun paintChips() {
        val selected = if (filter == HomeFilter.PINNED) CHIP_PINNED else CHIP_ALL
        chips.forEach { (key, chip) ->
            chip.root.setBackgroundResource(
                if (key == selected) R.drawable.bg_chip_selected else R.drawable.bg_chip_unselected
            )
        }
    }

    private fun setChipCount(key: String, count: Int) {
        chips[key]?.count?.text = count.toString()
    }

    private fun updateChipCounts() {
        setChipCount(CHIP_ALL, latestNotes.size)
        setChipCount(CHIP_PINNED, latestNotes.count { it.isPinned })
    }

    private fun updateSortLabel() {
        tvSort.text = getString(R.string.sort_label_format, AppSettings.sortOrder(this).chip)
    }

    private fun showSortDialog() {
        val orders = SortOrder.values().toList()
        showChoiceDialog(
            title = getString(R.string.sort_notes_title),
            subtitle = getString(R.string.sort_notes_subtitle),
            icon = R.drawable.ic_sort,
            options = orders.map { ChoiceOption(it.label, it.hint, R.drawable.ic_sort) },
            selectedIndex = orders.indexOf(AppSettings.sortOrder(this))
        ) { which ->
            AppSettings.setSortOrder(this, orders[which])
            applySettingsChanges()
        }
    }

    private fun showLayoutDialog() {
        showChoiceDialog(
            title = getString(R.string.layout_title),
            subtitle = getString(R.string.layout_subtitle),
            icon = R.drawable.ic_tune,
            options = listOf(
                ChoiceOption(getString(R.string.grid), getString(R.string.grid_hint), R.drawable.ic_view_module),
                ChoiceOption(getString(R.string.list), getString(R.string.list_hint), R.drawable.ic_view_list)
            ),
            selectedIndex = if (isGridLayout) 0 else 1
        ) { which ->
            val grid = which == 0
            AppSettings.setGridView(this, grid)
            setGridLayout(grid)
        }
    }

    // ─── Swipe → Bin ─────────────────────────────────────────────────────────

    private fun setupSwipeToDelete() {
        val deleteIcon = ContextCompat.getDrawable(this, R.drawable.ic_delete)

        // Rounded to match the note card's own corner radius, instead of a flat
        // rectangle peeking out from behind the card's rounded corners.
        val swipeBg = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.swipe_delete))
            cornerRadius = resources.getDimension(R.dimen.card_corner_radius)
        }

        // Swipe a note sideways to bin it; press and hold, then drag, to move it to a new place.
        val callback = object : NoteDragCallback(
            adapter, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, onDropped = ::onNotesReordered
        ) {
            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // The list can be re-submitted mid-swipe (cloud sync), leaving the holder
                // without a valid position — indexing with NO_POSITION (-1) would crash.
                val position = viewHolder.bindingAdapterPosition
                val note = adapter.currentList.getOrNull(position)
                if (note == null) {
                    adapter.notifyDataSetChanged()
                    return
                }
                confirmMoveToBin(onCancel = { adapter.notifyItemChanged(position) }) {
                    viewModel.moveToBin(note)
                    Snackbar.make(recyclerView, getString(R.string.moved_to_bin), Snackbar.LENGTH_LONG)
                        .setAction(getString(R.string.undo)) { viewModel.restoreFromBin(note) }
                        .show()
                }
            }

            override fun onChildDraw(c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder,
                                     dX: Float, dY: Float, actionState: Int, isActive: Boolean) {
                if (actionState != ItemTouchHelper.ACTION_STATE_SWIPE) {
                    // A note being dragged to a new place: no red "delete" panel behind it.
                    super.onChildDraw(c, rv, vh, dX, dY, actionState, isActive)
                    return
                }
                val item       = vh.itemView
                val iconSize   = deleteIcon?.intrinsicHeight ?: 0
                val iconMargin = (item.height - iconSize) / 2
                val iconTop    = item.top + iconMargin
                val iconBottom = iconTop + iconSize
                // Clamp to the card's own width — in a 2-column staggered grid, an
                // unclamped dX (e.g. during the fling-away animation after release)
                // grows past the item's width and spills into the next column.
                if (dX > 0) {
                    val right = (item.left + dX.toInt()).coerceAtMost(item.right)
                    swipeBg.setBounds(item.left, item.top, right, item.bottom)
                    val iconLeft = item.left + iconMargin
                    deleteIcon?.setBounds(iconLeft, iconTop, iconLeft + iconSize, iconBottom)
                } else if (dX < 0) {
                    val left = (item.right + dX.toInt()).coerceAtLeast(item.left)
                    swipeBg.setBounds(left, item.top, item.right, item.bottom)
                    val iconRight = item.right - iconMargin
                    deleteIcon?.setBounds(iconRight - iconSize, iconTop, iconRight, iconBottom)
                }
                swipeBg.draw(c)
                deleteIcon?.setTint(Color.WHITE)
                deleteIcon?.draw(c)
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recyclerView)
    }

    /** A note was dragged to a new place: remember the order, and switch the sorting to Custom so it stays. */
    private fun onNotesReordered(shown: List<NoteEntity>) {
        val switched = AppSettings.sortOrder(this) != SortOrder.CUSTOM
        AppSettings.setSortOrder(this, SortOrder.CUSTOM)
        appliedSort = SortOrder.CUSTOM // the list is already in this order: not a new sorting to scroll to the top for
        updateSortLabel()
        viewModel.reorder(shown)
        if (switched) Snackbar.make(recyclerView, getString(R.string.order_is_custom), Snackbar.LENGTH_SHORT).show()
    }

    // ─── Note action sheet ───────────────────────────────────────────────────

    private fun showNoteActions(note: NoteEntity) {
        showActionSheet(items = listOf(
            ActionItem(getString(R.string.edit), R.drawable.ic_edit) { showNoteDialog(note) },
            ActionItem(getString(R.string.archive_title), R.drawable.ic_archive) {
                viewModel.archive(note)
                Snackbar.make(recyclerView, getString(R.string.note_archived), Snackbar.LENGTH_SHORT)
                    .setAction(getString(R.string.undo)) { viewModel.unarchive(note) }
                    .show()
            },
            ActionItem(getString(R.string.move_to_folder_action), R.drawable.ic_folder) { showMoveFolderDialog(note) },
            ActionItem(getString(R.string.move_to_bin), R.drawable.ic_delete, destructive = true) {
                confirmMoveToBin {
                    viewModel.moveToBin(note)
                    Snackbar.make(recyclerView, getString(R.string.moved_to_bin), Snackbar.LENGTH_LONG)
                        .setAction(getString(R.string.undo)) { viewModel.restoreFromBin(note) }
                        .show()
                }
            }
        ))
    }

    private fun showMoveFolderDialog(note: NoteEntity) {
        val folders = viewModel.folders.value.orEmpty()
        if (folders.isEmpty()) {
            showAppDialog(
                title = getString(R.string.empty_folders_title),
                icon = R.drawable.ic_folder,
                message = getString(R.string.no_folders_for_move_message),
                positiveText = getString(R.string.got_it),
                negativeText = null
            )
            return
        }
        showActionSheet(
            title = getString(R.string.move_to_folder_title),
            items = folders.map { folder ->
                ActionItem(folder.name, R.drawable.ic_folder) { viewModel.moveToFolder(note, folder.id) }
            }
        )
    }

    // ─── Auth ────────────────────────────────────────────────────────────────

    /** Shown once, right after arriving here via the login screen's Skip button. */
    private fun showGuestModeDialog() {
        showAppDialog(
            title = getString(R.string.guest_title),
            icon = R.drawable.ic_account,
            message = getString(R.string.guest_message),
            positiveText = getString(R.string.login),
            onPositive = { startGoogleSignIn() }
        )
    }

    /**
     * Logging out removes this phone's notes, so first make sure the cloud has them all. If it cannot take them
     * (no connection, refused), say so and let the user choose, instead of quietly losing them.
     */
    private fun trySignOut() {
        if ((viewModel.unsynced.value ?: 0) == 0) {
            signOut()
            return
        }
        if (CloudSync.online.value == false) {
            askToWaitForNetwork()
            return
        }
        val waiting = showAppDialog(
            title = getString(R.string.logout_saving_title),
            icon = R.drawable.ic_logout,
            message = getString(R.string.logout_saving_message),
            positiveText = null,
            negativeText = null,
            cancelable = false
        )
        lifecycleScope.launch {
            val left = viewModel.syncNow(LOGOUT_SYNC_TIMEOUT_MS)
            waiting.dismiss()
            if (left == 0) {
                signOut()
                return@launch
            }
            val reason = when (SyncStatus.state.value?.problem) {
                SyncProblem.PERMISSION -> R.string.sync_reason_permission
                SyncProblem.OFFLINE -> R.string.sync_reason_offline
                else -> R.string.sync_reason_other
            }
            showAppDialog(
                title = getString(R.string.logout_unsynced_title),
                icon = R.drawable.ic_logout,
                message = getString(R.string.logout_unsynced_message, left, getString(reason)),
                destructive = true,
                positiveText = getString(R.string.logout_anyway),
                negativeText = getString(R.string.stay),
                onPositive = { signOut() }
            )
        }
    }

    /**
     * No connection and notes still to send: say so at once (no waiting for an answer that cannot come) and offer
     * to wait for the network instead of losing them.
     */
    private fun askToWaitForNetwork() {
        showAppDialog(
            title = getString(R.string.logout_offline_title),
            icon = R.drawable.ic_logout,
            message = getString(R.string.logout_offline_message, viewModel.unsynced.value ?: 0),
            positiveText = getString(R.string.logout_wait),
            onPositive = { waitForNetworkThenSignOut() }
        )
    }

    /**
     * Keeps the notes safe until the connection is back: as soon as the cloud has them all, logs out by itself.
     * "Log out anyway" gives up waiting; Cancel (or tapping outside) stays logged in.
     */
    private fun waitForNetworkThenSignOut() {
        var done = false
        lateinit var observer: Observer<Int>
        val stopWatching = {
            done = true
            viewModel.unsynced.removeObserver(observer)
        }
        val waiting = showAppDialog(
            title = getString(R.string.logout_waiting_title),
            icon = R.drawable.ic_logout,
            message = getString(R.string.logout_waiting_message),
            destructive = true,
            positiveText = getString(R.string.logout_anyway),
            onPositive = {
                stopWatching()
                signOut()
            },
            onCancel = { stopWatching() }
        )
        observer = Observer { left ->
            if (left == 0 && !done) {
                stopWatching()
                waiting.dismiss()
                signOut()
            }
        }
        viewModel.unsynced.observe(this, observer)
        CloudSync.flushSoon(this) // the connection may already be back
    }

    private var shownSyncBlockedDialog = false

    /** The line under the email in the drawer, and - once - an explanation if the cloud refuses the notes. */
    private fun observeSyncState(guest: Boolean) {
        val line = findViewById<TextView>(R.id.tvNavSync)
        if (guest) {
            line.text = getString(R.string.sync_status_local)
            return
        }
        fun show(textRes: Int, dot: Int) {
            line.text = SpannableString("●  " + getString(textRes)).apply {
                setSpan(ForegroundColorSpan(dot), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val refresh = {
            when {
                SyncStatus.state.value?.problem != null -> show(R.string.sync_status_problem, 0xFFFF8A80.toInt())
                (viewModel.unsynced.value ?: 0) > 0 && CloudSync.online.value == false ->
                    show(R.string.sync_status_waiting, 0xFFFFD180.toInt()) // saved on the phone; goes up once the connection is back
                (viewModel.unsynced.value ?: 0) > 0 -> show(R.string.sync_status_syncing, 0xFFFFD180.toInt())
                else -> show(R.string.sync_status_synced, 0xFF69F0AE.toInt())
            }
        }
        SyncStatus.state.observe(this) { state ->
            refresh()
            if (state.problem == SyncProblem.PERMISSION && !shownSyncBlockedDialog) {
                shownSyncBlockedDialog = true
                showAppDialog(
                    title = getString(R.string.sync_denied_title),
                    icon = R.drawable.ic_lock,
                    message = getString(R.string.sync_denied_message),
                    positiveText = getString(R.string.got_it),
                    negativeText = null
                )
            }
        }
        viewModel.unsynced.observe(this) { refresh() }
        CloudSync.online.observe(this) { refresh() }
    }

    private fun signOut() {
        Session.signOut(this)
        goToLogin()
    }

    private fun goToLogin() {
        startActivity(Intent(this, LoginActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        })
        finish()
    }

    // ─── Add / Edit note dialog ───────────────────────────────────────────────

    private fun showNoteDialog(existingNote: NoteEntity?) {
        val dialog = BottomSheetDialog(this)
        val view   = layoutInflater.inflate(R.layout.dialog_add_note, null)

        val dialogRoot = view.findViewById<LinearLayout>(R.id.dialogRoot)
        val etTitle    = view.findViewById<EditText>(R.id.etTitle)
        val btnClose   = view.findViewById<ImageButton>(R.id.btnClose)
        val colorRow   = view.findViewById<LinearLayout>(R.id.colorPickerRow)
        val body       = NoteBody(this, view, etTitle)

        var selectedColor = existingNote?.color ?: ""

        existingNote?.let {
            etTitle.setText(it.title)
            body.load(it.description, NoteImages.parse(it.imageIds))
            applyNoteColor(dialogRoot, it.color)
        }

        buildColorPicker(colorRow, selectedColor) { chosen ->
            selectedColor = chosen
            applyNoteColor(dialogRoot, chosen)
        }

        val noteId = existingNote?.id ?: UUID.randomUUID().toString()
        // Saving stamps the note with the current time, which moves it to the top of the list,
        // so only save when the content really changed since it was opened / last saved.
        // The note as it stands: title, text, color, and the photos with their places and heights.
        fun noteState(): List<Any> {
            val page = body.snapshot()
            return listOf(etTitle.text.toString().trim(), page.description, selectedColor, page.images)
        }
        var lastSaved = noteState()
        val save: () -> Unit = {
            val title = etTitle.text.toString().trim()
            val page  = body.snapshot()
            val current = noteState()
            if ((title.isNotEmpty() || page.description.isNotEmpty() || page.images.isNotEmpty()) && current != lastSaved) {
                lastSaved = current
                val note = (existingNote ?: NoteEntity(id = noteId))
                    .copy(title = title, description = page.description, color = selectedColor, imageIds = NoteImages.format(page.images))
                viewModel.saveNote(note)
            }
        }

        btnClose.setOnClickListener { dialog.dismiss() }

        // Auto-save on dismiss (back press, swipe down, tap outside, or the close arrow).
        // Also re-armed via onPause() below in case the activity is backgrounded or
        // finished while this sheet is still open — dismiss alone doesn't cover that.
        dialog.setOnDismissListener {
            save()
            activeNoteDialog = null
            pendingNoteSave = null
        }

        dialog.setContentView(view)
        val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        sheet?.let {
            it.layoutParams?.height = ViewGroup.LayoutParams.MATCH_PARENT
            val behavior = BottomSheetBehavior.from(it)
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
            behavior.fillWidthOnTablet(this)
            behavior.isDraggable = false // swiping down in a long note must scroll it, not close the sheet
        }
        activeNoteDialog = dialog
        pendingNoteSave = save
        dialog.show()
        FontStyles.applyToTree(dialog.window?.decorView)
        body.focusEnd()
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private fun applyNoteColor(root: LinearLayout, hex: String) {
        root.setBackgroundColor(NoteColors.background(this, hex))
    }

    private fun buildColorPicker(container: LinearLayout, currentColor: String, onPick: (String) -> Unit) {
        val sizePx   = resources.getDimensionPixelSize(R.dimen.color_circle_size)
        val marginPx = resources.getDimensionPixelSize(R.dimen.color_circle_margin)

        noteColors.forEach { hex ->
            val v = View(this)
            v.layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).also {
                it.setMargins(marginPx, marginPx, marginPx, marginPx)
            }
            val fill  = NoteColors.swatch(this, hex)
            val shape = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                val sel = hex == currentColor
                setStroke(if (sel) 4 else 2, NoteColors.swatchStroke(this@MainActivity, sel))
            }
            v.background = shape
            v.setOnClickListener {
                onPick(hex)
                for (i in 0 until container.childCount) {
                    val child    = container.getChildAt(i)
                    val childHex = noteColors.getOrNull(i) ?: ""
                    val nowSel   = childHex == hex
                    (child.background as? GradientDrawable)?.setStroke(
                        if (nowSel) 4 else 2, NoteColors.swatchStroke(this, nowSel)
                    )
                }
            }
            container.addView(v)
        }
    }
}

/** How long signing out of a deactivated account waits for the note being typed to be saved. */
private const val LAST_SAVE_WAIT_MS = 5_000L
private const val CHIP_ALL = "all"
private const val CHIP_PINNED = "pinned"
private const val CHIP_FOLDERS = "folders"
private const val CHIP_ARCHIVED = "archived"
