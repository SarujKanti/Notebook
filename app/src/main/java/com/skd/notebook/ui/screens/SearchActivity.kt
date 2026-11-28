package com.skd.notebook.ui.screens

import com.skd.notebook.util.FontStyles
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.skd.notebook.ui.BaseActivity
import androidx.core.view.WindowCompat
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.switchMap
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.skd.notebook.R
import com.skd.notebook.util.fillWidthOnTablet
import com.skd.notebook.util.noteGridColumns
import com.skd.notebook.data.local.NoteEntity
import com.skd.notebook.util.NoteColors
import com.skd.notebook.util.NoteImages
import com.skd.notebook.ui.NoteBody
import com.skd.notebook.ui.NoteAdapter
import com.skd.notebook.ui.NoteViewModel
import com.skd.notebook.util.fitTopInsetAsPadding

class SearchActivity : BaseActivity() {

    companion object {
        /** Holds the recent searches. */
        const val PREFS_NAME = "search_prefs"
        private const val KEY_RECENT = "recent"
        private const val MAX_RECENT = 8
    }

    private lateinit var viewModel: NoteViewModel
    private lateinit var adapter: NoteAdapter
    private lateinit var etSearch: EditText
    private lateinit var btnBack: ImageButton
    private lateinit var btnClear: ImageButton
    private lateinit var recyclerSearch: RecyclerView
    private lateinit var layoutHint: LinearLayout
    private lateinit var tvHintMessage: TextView
    private lateinit var tvResultCount: TextView
    private lateinit var layoutRecent: LinearLayout
    private lateinit var chipsRecent: ChipGroup
    private val query = MutableLiveData("")

    // Currently open note editor sheet (if any) — used to force a save if the
    // activity is paused/finished while it's still showing.
    private var activeNoteDialog: BottomSheetDialog? = null
    private var pendingNoteSave: (() -> Unit)? = null

    private val noteColors = NoteColors.PALETTE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        setContentView(R.layout.activity_search)

        findViewById<View>(R.id.searchBarRow).fitTopInsetAsPadding()
        etSearch       = findViewById(R.id.etSearch)
        btnBack        = findViewById(R.id.btnBack)
        btnClear       = findViewById(R.id.btnClear)
        recyclerSearch = findViewById(R.id.recyclerSearch)
        layoutHint     = findViewById(R.id.layoutHint)
        tvHintMessage  = findViewById(R.id.tvHintMessage)
        tvResultCount  = findViewById(R.id.tvResultCount)
        layoutRecent   = findViewById(R.id.layoutRecent)
        chipsRecent    = findViewById(R.id.chipsRecent)

        viewModel = ViewModelProvider(this)[NoteViewModel::class.java]

        adapter = NoteAdapter(
            onClick     = { note -> saveRecent(query.value.orEmpty()); openNoteEditor(note) },
            onLongClick = { /* no long-press actions in search */ },
            onPinClick  = { note -> viewModel.togglePin(note) }
        )

        val spanCount = noteGridColumns()
        recyclerSearch.layoutManager = StaggeredGridLayoutManager(spanCount, StaggeredGridLayoutManager.VERTICAL)
        recyclerSearch.adapter = adapter
        viewModel.folders.observe(this) { adapter.setFolders(it) }

        // One live query → one results stream. (Observing a fresh LiveData per keystroke used to
        // leave every old observer attached, so a slow older query could overwrite newer results.)
        query.switchMap { q ->
            if (q.isEmpty()) MutableLiveData(emptyList()) else viewModel.searchNotes(q)
        }.observe(this) { results -> showResults(query.value.orEmpty(), results) }

        // ── Search text watcher ──────────────────────────────────────────
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString()?.trim() ?: ""
                btnClear.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
                if (text.isEmpty()) showIdle()
                query.value = text
            }
        })

        // Keyboard "search" key: dismiss the keyboard and remember the query.
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                saveRecent(query.value.orEmpty())
                hideKeyboard()
                true
            } else false
        }

        btnBack.setOnClickListener { finish() }

        btnClear.setOnClickListener {
            etSearch.setText("")
            etSearch.requestFocus()
        }

        findViewById<View>(R.id.btnClearRecent).setOnClickListener {
            prefs.edit().remove(KEY_RECENT).apply()
            showIdle()
        }

        showIdle()

        // Auto-open keyboard
        etSearch.requestFocus()
        etSearch.postDelayed({
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    // Force-save the note editor if it's still open when the app is backgrounded,
    // the activity finishes, or the process is about to be killed.
    override fun onPause() {
        super.onPause()
        if (activeNoteDialog?.isShowing == true) pendingNoteSave?.invoke()
    }

    // ─── Search states ───────────────────────────────────────────────────────

    private val prefs get() = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

    private fun recentSearches(): List<String> =
        prefs.getString(KEY_RECENT, "").orEmpty().split('\n').filter { it.isNotBlank() }

    private fun saveRecent(text: String) {
        val clean = text.trim().replace('\n', ' ')
        if (clean.length < 2) return
        val updated = (listOf(clean) + recentSearches().filterNot { it.equals(clean, ignoreCase = true) })
            .take(MAX_RECENT)
        prefs.edit().putString(KEY_RECENT, updated.joinToString("\n")).apply()
    }

    private fun removeRecent(text: String) {
        prefs.edit().putString(KEY_RECENT, recentSearches().filterNot { it == text }.joinToString("\n")).apply()
        showIdle()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
    }

    /** Empty search box: recent searches if there are any, otherwise the plain hint. */
    private fun showIdle() {
        recyclerSearch.visibility = View.GONE
        tvResultCount.visibility  = View.GONE
        val recents = recentSearches()
        if (recents.isEmpty()) {
            layoutRecent.visibility = View.GONE
            layoutHint.visibility   = View.VISIBLE
            tvHintMessage.text      = getString(R.string.search_hint_idle)
            return
        }
        layoutHint.visibility   = View.GONE
        layoutRecent.visibility = View.VISIBLE
        chipsRecent.removeAllViews()
        recents.forEach { term ->
            chipsRecent.addView(Chip(this).apply {
                text = term
                setChipIconResource(R.drawable.ic_history)
                isCloseIconVisible = true
                contentDescription = term
                setOnClickListener {
                    etSearch.setText(term)
                    etSearch.setSelection(term.length)
                    hideKeyboard()
                }
                setOnCloseIconClickListener { removeRecent(term) }
            })
        }
    }

    private fun showResults(q: String, results: List<NoteEntity>) {
        if (q.isEmpty()) return
        layoutRecent.visibility = View.GONE
        if (results.isEmpty()) {
            recyclerSearch.visibility = View.GONE
            tvResultCount.visibility  = View.GONE
            layoutHint.visibility     = View.VISIBLE
            tvHintMessage.text        = getString(R.string.no_notes_found_format, q)
            return
        }
        layoutHint.visibility     = View.GONE
        recyclerSearch.visibility = View.VISIBLE
        tvResultCount.visibility  = View.VISIBLE
        tvResultCount.text = resources.getQuantityString(R.plurals.search_result_count, results.size, results.size)
        adapter.highlightQuery = q
        adapter.submitList(results) {
            // The same notes can match a longer query; rebind so the marks follow the new text.
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
    }

    private fun openNoteEditor(note: NoteEntity) {
        val dialog = BottomSheetDialog(this)
        val view   = layoutInflater.inflate(R.layout.dialog_add_note, null)

        val dialogRoot = view.findViewById<LinearLayout>(R.id.dialogRoot)
        val etTitle    = view.findViewById<EditText>(R.id.etTitle)
        val btnClose   = view.findViewById<ImageButton>(R.id.btnClose)
        val colorRow   = view.findViewById<LinearLayout>(R.id.colorPickerRow)
        val body       = NoteBody(this, view, etTitle)

        var selectedColor = note.color
        etTitle.setText(note.title)
        body.load(note.description, NoteImages.parse(note.imageIds))
        applyNoteColor(dialogRoot, note.color)

        buildColorPicker(colorRow, selectedColor) { chosen ->
            selectedColor = chosen
            applyNoteColor(dialogRoot, chosen)
        }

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
                viewModel.saveNote(note.copy(title = title, description = page.description, color = selectedColor, imageIds = NoteImages.format(page.images)))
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
    }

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
                setStroke(if (sel) 4 else 2, NoteColors.swatchStroke(this@SearchActivity, sel))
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
