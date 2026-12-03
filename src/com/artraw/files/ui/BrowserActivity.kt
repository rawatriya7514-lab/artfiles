package com.artraw.files.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import com.artraw.files.R
import com.artraw.files.ad.AdMobManager
import com.artraw.files.model.FileCategory
import com.google.android.gms.ads.AdView
import com.artraw.files.model.FileItem
import com.artraw.files.model.SortDirection
import com.artraw.files.model.SortField
import com.artraw.files.model.SortOption
import com.artraw.files.operations.ClipboardMode
import com.artraw.files.operations.ConflictMode
import com.artraw.files.operations.FileOperationManager
import com.artraw.files.preview.FileViewerHelper
import com.artraw.files.repository.FileRepository
import com.artraw.files.ui.adapter.FileListAdapter
import com.artraw.files.util.EdgeToEdgeHelper
import com.artraw.files.util.Formatters
import com.artraw.files.util.MotionUtils
import com.artraw.files.util.PathSecurity
import com.artraw.files.util.PermissionsHelper
import com.artraw.files.util.SettingsManager
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BrowserActivity : BaseActivity() {

    private lateinit var repository: FileRepository
    private lateinit var settingsManager: SettingsManager
    private val operationManager = FileOperationManager()
    private val executor = Executors.newSingleThreadExecutor()

    private var currentDirectory: File = File("/storage/emulated/0")
    private var allItems: List<FileItem> = emptyList()
    private var displayedItems: List<FileItem> = emptyList()

    private lateinit var toolbarNormal: RelativeLayout
    private lateinit var toolbarSelection: RelativeLayout
    private lateinit var tvCurrentFolderName: TextView
    private lateinit var tvSelectionCount: TextView
    private lateinit var layoutSearchBar: LinearLayout
    private lateinit var etSearchQuery: EditText
    private lateinit var layoutBreadcrumbs: LinearLayout
    private lateinit var layoutPasteBar: RelativeLayout
    private lateinit var tvPasteStatus: TextView
    private lateinit var btnExecutePaste: Button
    private lateinit var btnCancelPaste: Button

    private lateinit var listViewFiles: ListView
    private lateinit var gridViewFiles: GridView
    private lateinit var layoutEmptyState: LinearLayout
    private lateinit var progressLoading: ProgressBar

    private lateinit var listAdapter: FileListAdapter
    private lateinit var gridAdapter: FileListAdapter

    private lateinit var tvPcPathDisplay: TextView
    private var isGridMode: Boolean = false
    private var adViewContainerBrowser: FrameLayout? = null
    private var adView: AdView? = null

    private lateinit var scaleGestureDetector: ScaleGestureDetector
    private var gridColumns: Int = 3
    private var lastScaleTime = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager(this)
        repository = FileRepository(this)
        isGridMode = settingsManager.isGridView

        setContentView(R.layout.activity_browser)

        adViewContainerBrowser = findViewById(R.id.adViewContainerBrowser)

        val stickyViews = mutableListOf<View>()
        findViewById<View>(R.id.bottomNavigationBrowser)?.let { stickyViews.add(it) }
        adViewContainerBrowser?.let { stickyViews.add(it) }

        EdgeToEdgeHelper.applyEdgeToEdge(
            activity = this,
            topSpacers = listOf(findViewById(R.id.statusBarSpacerBrowser)),
            bottomScrollViews = listOf(findViewById(R.id.listViewFiles), findViewById(R.id.gridViewFiles)),
            bottomStickyViews = stickyViews
        )

        val pathArg = intent.getStringExtra("initial_path")
        currentDirectory = if (!pathArg.isNullOrBlank()) File(pathArg) else repository.getPrimaryStorageRoot()

        initViews()
        setupScaleDetector()
        setupListeners()
        loadDirectory(currentDirectory)

        adView = AdMobManager.loadBanner(this, adViewContainerBrowser)
        AdMobManager.loadInterstitial(this)
        setupBottomNavigation()
    }

    private fun setupBottomNavigation() {
        val navItems = listOf(
            R.id.btnNavHomeBrowser to R.id.tvNavHomeBrowser,
            R.id.btnNavBrowseBrowser to R.id.tvNavBrowseBrowser,
            R.id.btnNavAnalysisBrowser to R.id.tvNavAnalysisBrowser,
            R.id.btnNavSettingsBrowser to R.id.tvNavSettingsBrowser
        )

        fun setActive(index: Int) {
            navItems.forEachIndexed { i, (btnId, tvId) ->
                val isActive = i == index
                val container = findViewById<android.widget.LinearLayout>(btnId)
                container.setBackgroundResource(
                    if (isActive) R.drawable.bg_ui_dock_active else R.drawable.bg_ui_dock_socket
                )
                val tint = resources.getColor(
                    if (isActive) R.color.aurora_primary else R.color.aurora_text_secondary,
                    null
                )
                for (childIndex in 0 until container.childCount) {
                    when (val child = container.getChildAt(childIndex)) {
                        is android.widget.ImageView -> child.imageTintList =
                            android.content.res.ColorStateList.valueOf(tint)
                        is android.widget.TextView -> {
                            child.setTextColor(tint)
                            child.setTypeface(
                                child.typeface,
                                if (isActive) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                            )
                        }
                    }
                }
                if (isActive) {
                    container.scaleX = 0.94f
                    container.scaleY = 0.94f
                    container.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(260)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
                        .start()
                }
                findViewById<android.widget.TextView>(tvId).setTextColor(tint)
            }
        }

        setActive(1)

        findViewById<android.widget.LinearLayout>(R.id.btnNavHomeBrowser).setOnClickListener {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }

        findViewById<android.widget.LinearLayout>(R.id.btnNavAnalysisBrowser).setOnClickListener {
            startActivity(Intent(this, ToolboxActivity::class.java))
        }

        findViewById<android.widget.LinearLayout>(R.id.btnNavSettingsBrowser).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun setupScaleDetector() {
        scaleGestureDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val factor = detector.scaleFactor
                val now = System.currentTimeMillis()
                if (now - lastScaleTime < 320) return false

                if (factor > 1.15f && gridColumns > 1) {
                    gridColumns--
                    applyGridColumns(gridColumns)
                    lastScaleTime = now
                    return true
                } else if (factor < 0.85f && gridColumns < 5) {
                    gridColumns++
                    applyGridColumns(gridColumns)
                    lastScaleTime = now
                    return true
                }
                return false
            }
        })
    }

    private fun applyGridColumns(cols: Int, announce: Boolean = true) {
        gridColumns = cols.coerceIn(1, 5)
        settingsManager.gridColumns = gridColumns
        gridViewFiles.numColumns = gridColumns
        val density = resources.displayMetrics.density
        val spacing = when (gridColumns) {
            1 -> (2 * density).toInt()
            2 -> (8 * density).toInt()
            3 -> (6 * density).toInt()
            4 -> (4 * density).toInt()
            else -> (2 * density).toInt()
        }
        gridViewFiles.horizontalSpacing = spacing
        gridViewFiles.verticalSpacing = spacing
        gridAdapter.gridColumns = gridColumns
        gridAdapter.notifyDataSetChanged()

        val label = when (gridColumns) {
            1 -> "1 Column (Single Large)"
            2 -> "2 Columns (Large Preview)"
            3 -> "3 Columns (Standard Grid)"
            4 -> "4 Columns (Compact Grid)"
            else -> "5 Columns (Mini Gallery)"
        }
        if (announce) Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isGridMode && ::scaleGestureDetector.isInitialized && ev.pointerCount >= 2) {
            try {
                scaleGestureDetector.onTouchEvent(ev)
                if (scaleGestureDetector.isInProgress) {
                    val cancelEvent = MotionEvent.obtain(ev)
                    cancelEvent.action = MotionEvent.ACTION_CANCEL
                    gridViewFiles.dispatchTouchEvent(cancelEvent)
                    cancelEvent.recycle()
                    return true
                }
            } catch (_: Throwable) {}
        }
        return try {
            super.dispatchTouchEvent(ev)
        } catch (_: Throwable) {
            false
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            adView?.resume()
        } catch (_: Throwable) {}
        if (::gridAdapter.isInitialized && settingsManager.gridColumns != gridColumns) {
            applyGridColumns(settingsManager.gridColumns, announce = false)
        }
    }

    override fun onPause() {
        try {
            adView?.pause()
        } catch (_: Throwable) {}
        super.onPause()
    }

    override fun onDestroy() {
        try {
            adView?.destroy()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun initViews() {
        toolbarNormal = findViewById(R.id.toolbarNormal)
        toolbarSelection = findViewById(R.id.toolbarSelection)
        tvCurrentFolderName = findViewById(R.id.tvCurrentFolderName)
        tvPcPathDisplay = findViewById(R.id.tvPcPathDisplay)
        tvSelectionCount = findViewById(R.id.tvSelectionCount)
        layoutSearchBar = findViewById(R.id.layoutSearchBar)
        etSearchQuery = findViewById(R.id.etSearchQuery)
        layoutBreadcrumbs = findViewById(R.id.layoutBreadcrumbs)
        layoutPasteBar = findViewById(R.id.layoutPasteBar)
        tvPasteStatus = findViewById(R.id.tvPasteStatus)
        btnExecutePaste = findViewById(R.id.btnExecutePaste)
        btnCancelPaste = findViewById(R.id.btnCancelPaste)

        listViewFiles = findViewById(R.id.listViewFiles)
        gridViewFiles = findViewById(R.id.gridViewFiles)
        layoutEmptyState = findViewById(R.id.layoutEmptyState)
        progressLoading = findViewById(R.id.progressLoading)

        listAdapter = FileListAdapter(this, emptyList(), isGrid = false) { count ->
            updateSelectionUi(count)
        }
        gridAdapter = FileListAdapter(this, emptyList(), isGrid = true) { count ->
            updateSelectionUi(count)
        }

        listViewFiles.adapter = listAdapter
        gridViewFiles.adapter = gridAdapter

        applyGridColumns(settingsManager.gridColumns, announce = false)
        updateViewMode()
    }

    private fun setupListeners() {
        findViewById<View>(R.id.btnBack).setOnClickListener {
            handleBackNavigation()
        }

        findViewById<View>(R.id.btnCloseSelection).setOnClickListener {
            activeAdapter().clearSelection()
        }

        findViewById<View>(R.id.btnRefresh).setOnClickListener {
            loadDirectory(currentDirectory)
        }

        findViewById<View>(R.id.btnViewToggle).setOnClickListener {
            isGridMode = !isGridMode
            settingsManager.isGridView = isGridMode
            updateViewMode()
        }

        findViewById<View>(R.id.btnSort).setOnClickListener {
            showSortDialog()
        }

        findViewById<View>(R.id.btnSearch).setOnClickListener {
            if (layoutSearchBar.visibility == View.VISIBLE) {
                layoutSearchBar.visibility = View.GONE
                etSearchQuery.setText("")
            } else {
                layoutSearchBar.visibility = View.VISIBLE
                etSearchQuery.requestFocus()
            }
        }

        findViewById<View>(R.id.btnClearSearch).setOnClickListener {
            etSearchQuery.setText("")
            layoutSearchBar.visibility = View.GONE
        }

        findViewById<View>(R.id.layoutPcAddressBar).setOnClickListener {
            showTypePathDialog()
        }

        etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterItems(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Direct Folder & File Click (Zero popup blocking for seamless navigation)
        val onItemClick = { position: Int ->
            val adapter = activeAdapter()
            if (position in 0 until adapter.count) {
                val item = adapter.getItem(position)
                if (adapter.isSelectionMode) {
                    adapter.toggleSelection(item)
                } else {
                    if (item.isDirectory) {
                        if (PathSecurity.isAndroidRestrictedStorage(item.file)) {
                            Toast.makeText(this, R.string.perm_restricted_notice, Toast.LENGTH_LONG).show()
                        } else {
                            loadDirectory(item.file)
                        }
                    } else {
                        FileViewerHelper.openFile(this, item)
                    }
                }
            }
        }

        listViewFiles.setOnItemClickListener { _, _, position, _ -> onItemClick(position) }
        gridViewFiles.setOnItemClickListener { _, _, position, _ -> onItemClick(position) }

        // Long Press to trigger full actions dialog & multi-selection
        val onItemLongClick = { position: Int ->
            val adapter = activeAdapter()
            if (position in 0 until adapter.count) {
                val item = adapter.getItem(position)
                if (adapter.isSelectionMode) {
                    adapter.toggleSelection(item)
                } else {
                    com.artraw.files.ui.dialog.FileActionDialog.show(this, item, onOpen = {
                        if (item.isDirectory) {
                            if (PathSecurity.isAndroidRestrictedStorage(item.file)) {
                                Toast.makeText(this, R.string.perm_restricted_notice, Toast.LENGTH_LONG).show()
                            } else {
                                loadDirectory(item.file)
                            }
                        } else {
                            FileViewerHelper.openFile(this, item)
                        }
                    })
                }
            }
            true
        }

        listViewFiles.setOnItemLongClickListener { _, _, position, _ -> onItemLongClick(position) }
        gridViewFiles.setOnItemLongClickListener { _, _, position, _ -> onItemLongClick(position) }

        // Contextual Actions
        findViewById<View>(R.id.btnActionCopy).setOnClickListener {
            val selected = activeAdapter().getSelectedItems()
            operationManager.setClipboard(selected, ClipboardMode.COPY)
            activeAdapter().clearSelection()
            updatePasteBar()
            Toast.makeText(this, "${selected.size} items copied to clipboard", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnActionCut).setOnClickListener {
            val selected = activeAdapter().getSelectedItems()
            operationManager.setClipboard(selected, ClipboardMode.CUT)
            activeAdapter().clearSelection()
            updatePasteBar()
            Toast.makeText(this, "${selected.size} items cut to clipboard", Toast.LENGTH_SHORT).show()
        }

        findViewById<View>(R.id.btnActionShare).setOnClickListener {
            val selected = activeAdapter().getSelectedItems()
            FileViewerHelper.shareFiles(this, selected)
            activeAdapter().clearSelection()
        }

        findViewById<View>(R.id.btnActionCompress)?.setOnClickListener {
            val selected = activeAdapter().getSelectedItems()
            if (selected.isNotEmpty()) {
                showCompressDialog(selected.map { it.file })
            }
        }

        findViewById<View>(R.id.btnActionDelete).setOnClickListener {
            confirmDelete(activeAdapter().getSelectedItems())
        }

        findViewById<View>(R.id.btnActionMore).setOnClickListener {
            showMoreMenu(activeAdapter().getSelectedItems())
        }

        btnExecutePaste.setOnClickListener {
            promptPasteConflictResolution()
        }

        btnCancelPaste.setOnClickListener {
            operationManager.clearClipboard()
            updatePasteBar()
        }

        findViewById<View>(R.id.btnNewFolder)?.setOnClickListener {
            showCreateDialog()
        }

        findViewById<View>(R.id.fabNewFolder)?.setOnClickListener {
            showCreateDialog()
        }

        findViewById<View>(R.id.btnActionSelectAll)?.setOnClickListener {
            activeAdapter().selectAll()
        }

        findViewById<View>(R.id.btnTypePath).setOnClickListener {
            showTypePathDialog()
        }

        findViewById<View>(R.id.btnCopyCurrentPath).setOnClickListener {
            copyToClipboard("Path", currentDirectory.absolutePath)
            Toast.makeText(this, "Current path copied: ${currentDirectory.absolutePath}", Toast.LENGTH_SHORT).show()
        }

        listOf(
            R.id.btnSearch, R.id.btnSort, R.id.btnViewToggle, R.id.btnNewFolder,
            R.id.btnRefresh, R.id.btnBack, R.id.btnCopyCurrentPath
        ).forEach { id ->
            findViewById<View>(id)?.let { MotionUtils.pressScale(it, 0.9f) }
        }
        findViewById<View>(R.id.fabNewFolder)?.let { MotionUtils.pressScale(it, 0.92f) }
    }

    private fun activeAdapter(): FileListAdapter = if (isGridMode) gridAdapter else listAdapter

    private var hasEnteredList = false

    private fun animateListIn() {
        if (hasEnteredList) return
        hasEnteredList = true
        if (!MotionUtils.enabled(this)) return
        val target = if (isGridMode) gridViewFiles else listViewFiles
        val density = resources.displayMetrics.density
        target.alpha = 0f
        target.translationY = 10f * density
        target.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(340)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
            .start()
    }

    private fun updateViewMode() {
        val icon = findViewById<ImageView>(R.id.btnViewToggle)
        if (isGridMode) {
            listViewFiles.visibility = View.GONE
            gridViewFiles.visibility = View.VISIBLE
            icon.setImageResource(R.drawable.ic_list)
        } else {
            listViewFiles.visibility = View.VISIBLE
            gridViewFiles.visibility = View.GONE
            icon.setImageResource(R.drawable.ic_grid)
        }
    }

    private fun loadDirectory(dir: File) {
        currentDirectory = dir
        tvCurrentFolderName.text = if (dir.name.isEmpty()) "Storage" else dir.name
        tvPcPathDisplay.text = dir.absolutePath
        updateBreadcrumbs(dir)
        progressLoading.visibility = View.VISIBLE
        layoutEmptyState.visibility = View.GONE

        executor.execute {
            val items = repository.listFiles(
                directory = dir,
                showHidden = settingsManager.showHiddenFiles,
                sortOption = settingsManager.getSortOption()
            )
            runOnUiThread {
                progressLoading.visibility = View.GONE
                allItems = items
                displayedItems = items
                listAdapter.updateData(items)
                gridAdapter.updateData(items)

                if (items.isEmpty()) {
                    layoutEmptyState.visibility = View.VISIBLE
                } else {
                    layoutEmptyState.visibility = View.GONE
                }
                updatePasteBar()
                animateListIn()
            }
        }
    }

    private fun filterItems(query: String) {
        displayedItems = if (query.isBlank()) {
            allItems
        } else {
            allItems.filter { it.name.contains(query, ignoreCase = true) }
        }
        listAdapter.updateData(displayedItems)
        gridAdapter.updateData(displayedItems)
        layoutEmptyState.visibility = if (displayedItems.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun updateBreadcrumbs(dir: File) {
        layoutBreadcrumbs.removeAllViews()
        val segments = mutableListOf<File>()
        var current: File? = dir
        while (current != null) {
            segments.add(0, current)
            if (current.absolutePath == "/storage/emulated/0" || current.parentFile == null) break
            current = current.parentFile
        }

        for ((index, segment) in segments.withIndex()) {
            val isCurrent = index == segments.size - 1
            val tv = TextView(this)
            tv.text = if (segment.absolutePath == "/storage/emulated/0") "Internal" else segment.name
            tv.setTextColor(if (isCurrent) getColor(R.color.aurora_primary) else getColor(R.color.aurora_text_secondary))
            tv.textSize = 12.5f
            tv.letterSpacing = 0f
            if (isCurrent) {
                tv.typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            tv.setPadding(7, 5, 7, 5)
            tv.setBackgroundResource(R.drawable.ripple_aurora)
            tv.setOnClickListener {
                loadDirectory(segment)
            }
            layoutBreadcrumbs.addView(tv)

            if (index < segments.size - 1) {
                val sep = TextView(this)
                sep.text = "›"
                sep.setTextColor(getColor(R.color.aurora_text_tertiary))
                sep.textSize = 12.5f
                sep.setPadding(1, 4, 1, 4)
                layoutBreadcrumbs.addView(sep)
            }
        }
        val scroll = findViewById<HorizontalScrollView>(R.id.scrollBreadcrumbs)
        scroll?.post { scroll.fullScroll(HorizontalScrollView.FOCUS_RIGHT) }
    }

    private fun updateSelectionUi(selectedCount: Int) {
        val fab = findViewById<View>(R.id.fabNewFolder)
        if (selectedCount > 0) {
            toolbarNormal.visibility = View.GONE
            toolbarSelection.visibility = View.VISIBLE
            fab?.visibility = View.GONE
            val totalBytes = activeAdapter().getSelectedItems().sumOf { it.size }
            tvSelectionCount.text = getString(R.string.selected_items_count, selectedCount, Formatters.formatFileSize(totalBytes))
        } else {
            toolbarSelection.visibility = View.GONE
            toolbarNormal.visibility = View.VISIBLE
            fab?.visibility = View.VISIBLE
        }
    }

    private fun updatePasteBar() {
        val clip = operationManager.getClipboard()
        if (clip != null) {
            layoutPasteBar.visibility = View.VISIBLE
            val count = clip.first.size
            val isCut = (clip.second == ClipboardMode.CUT)
            val modeStr = if (isCut) "move" else "copy"
            tvPasteStatus.text = "$count item(s) ready to $modeStr into this folder"
            btnExecutePaste.text = if (isCut) "Move Here" else "Paste Here"
        } else {
            layoutPasteBar.visibility = View.GONE
        }
    }

    private fun showCreateDialog() {
        val options = arrayOf("New folder", "New file")
        AlertDialog.Builder(this)
            .setTitle("Create")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showNewFolderDialog()
                    1 -> showNewFileDialog()
                }
            }
            .show()
    }

    private fun showNewFileDialog() {
        val input = EditText(this).apply {
            hint = "File name (e.g. notes.txt)"
            setSingleLine()
            setTextColor(getColor(R.color.aurora_text_primary))
            setHintTextColor(getColor(R.color.aurora_text_tertiary))
            background = getDrawable(R.drawable.bg_search_bar)
            setPadding(36, 24, 36, 24)
        }
        val container = FrameLayout(this).apply {
            setPadding(48, 24, 48, 12)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("New File")
            .setView(container)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank() || name.contains("/") || name.contains("\\")) {
                    Toast.makeText(this, "Enter a valid file name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val newFile = File(currentDirectory, name)
                if (newFile.exists()) {
                    Toast.makeText(this, "File already exists", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                try {
                    if (newFile.createNewFile()) {
                        Toast.makeText(this, "Created $name", Toast.LENGTH_SHORT).show()
                        loadDirectory(currentDirectory)
                    } else {
                        Toast.makeText(this, "Could not create file", Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun confirmShred(files: List<FileItem>) {
        if (files.isEmpty()) return
        val total = files.sumOf { it.size }
        AlertDialog.Builder(this)
            .setTitle("Shred ${files.size} file(s)?")
            .setMessage(
                "This overwrites file contents with random data before deleting. " +
                    "It cannot be undone.\n\nTotal: ${Formatters.formatFileSize(total)}"
            )
            .setPositiveButton("Shred") { _, _ ->
                val progress = ProgressDialog(this).apply {
                    setMessage("Shredding securely…")
                    setCancelable(false)
                    show()
                }
                Thread {
                    var ok = 0
                    var failed = 0
                    for (item in files) {
                        if (com.artraw.files.operations.SecureShredder.shred(item.file)) ok++ else failed++
                    }
                    runOnUiThread {
                        try { progress.dismiss() } catch (_: Throwable) {}
                        activeAdapter().clearSelection()
                        loadDirectory(currentDirectory)
                        Toast.makeText(
                            this,
                            "Shredded $ok file(s)${if (failed > 0) ", $failed failed" else ""}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }.start()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showNewFolderDialog() {
        val input = EditText(this).apply {
            hint = "Folder name"
            setSingleLine()
            setTextColor(getColor(R.color.aurora_text_primary))
            setHintTextColor(getColor(R.color.aurora_text_tertiary))
            background = getDrawable(R.drawable.bg_search_bar)
            setPadding(36, 24, 36, 24)
        }

        val container = FrameLayout(this).apply {
            setPadding(48, 24, 48, 12)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("New Folder")
            .setView(container)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(this, "Folder name cannot be empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (name.contains("/") || name.contains("\\") || name.contains(":") || name.contains("*") || name.contains("?")) {
                    Toast.makeText(this, "Invalid characters in folder name", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val newDir = File(currentDirectory, name)
                if (newDir.exists()) {
                    Toast.makeText(this, "Folder already exists", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val created = newDir.mkdirs()
                if (created) {
                    Toast.makeText(this, "Folder created: $name", Toast.LENGTH_SHORT).show()
                    loadDirectory(currentDirectory)
                } else {
                    Toast.makeText(this, "Failed to create folder", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun confirmDelete(items: List<FileItem>) {
        if (items.isEmpty()) return
        val totalSize = items.sumOf { it.size }
        val sizeStr = Formatters.formatFileSize(totalSize)

        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_delete_title)
            .setMessage(getString(R.string.dialog_delete_msg, items.size, sizeStr))
            .setPositiveButton("Move to Trash") { _, _ ->
                com.artraw.files.util.TrashManager.init(this@BrowserActivity)
                var success = 0
                var failed = 0
                for (item in items) {
                    val f = File(item.path)
                    if (com.artraw.files.util.TrashManager.moveToTrash(f)) success++ else failed++
                }
                activeAdapter().clearSelection()
                loadDirectory(currentDirectory)
                Toast.makeText(this, "Moved $success to trash${if (failed > 0) ", $failed failed" else ""}", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Delete Permanently") { _, _ ->
                val result = operationManager.deleteFiles(items)
                activeAdapter().clearSelection()
                loadDirectory(currentDirectory)
                if (result.failedItems.isNotEmpty()) {
                    Toast.makeText(this, "Failed to delete ${result.failedItems.size} items.", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "Deleted ${result.successfulItems.size} items.", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun promptPasteConflictResolution() {
        val options = arrayOf("Replace Existing Files", "Keep Both (Rename Duplicates)", "Skip Conflicts")
        AlertDialog.Builder(this)
            .setTitle("Conflict Handling")
            .setItems(options) { _, which ->
                val mode = when (which) {
                    0 -> ConflictMode.REPLACE
                    1 -> ConflictMode.KEEP_BOTH
                    else -> ConflictMode.SKIP
                }
                executePasteOperation(mode)
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun executePasteOperation(conflictMode: ConflictMode) {
        val cancelFlag = AtomicBoolean(false)
        val progressDialog = ProgressDialog(this).apply {
            setTitle("Processing Files")
            setMessage("Preparing operation…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100
            setCancelable(false)
            setButton(ProgressDialog.BUTTON_NEGATIVE, getString(R.string.btn_cancel)) { _, _ ->
                cancelFlag.set(true)
            }
            show()
        }

        executor.execute {
            val result = operationManager.executePaste(
                destinationDir = currentDirectory,
                conflictMode = conflictMode,
                cancelFlag = cancelFlag
            ) { progress ->
                runOnUiThread {
                    progressDialog.setMessage("Copying: ${progress.currentFileName} (${progress.currentFileIndex}/${progress.totalFiles})")
                    if (progress.totalBytes > 0) {
                        progressDialog.progress = ((progress.bytesTransferred * 100) / progress.totalBytes).toInt()
                    }
                }
            }

            runOnUiThread {
                progressDialog.dismiss()
                loadDirectory(currentDirectory)
                updatePasteBar()

                if (result.canUndo && result.undoAction != null) {
                    AlertDialog.Builder(this)
                        .setTitle("Operation Finished")
                        .setMessage("Moved ${result.successfulItems.size} files.")
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Undo Move") { _, _ ->
                            result.undoAction.invoke()
                            loadDirectory(currentDirectory)
                            Toast.makeText(this, "Move undone.", Toast.LENGTH_SHORT).show()
                        }
                        .show()
                } else {
                    if (result.failedItems.isNotEmpty()) {
                        val firstError = result.failedItems.values.first()
                        Toast.makeText(this, "Errors occurred: $firstError", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, "Operation completed successfully.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun showMoreMenu(items: List<FileItem>) {
        if (items.isEmpty()) return
        val single = items.size == 1
        val encryptedCount = items.count { it.isEncrypted }
        val unencryptedCount = items.count { !it.isEncrypted }
        val options = buildList {
            if (single) {
                add("Copy Path")
                add("Rename")
                add("Details")
                add("Open With")
                val item = items[0]
                if (item.isEncrypted) {
                    add(getString(R.string.action_decrypt))
                } else {
                    add(getString(R.string.action_encrypt))
                }
                add(getString(R.string.action_favorite_add))
            } else {
                add("Copy Paths")
                add("Details")
                add("Batch Rename ($items.count { !it.isDirectory })")
                if (encryptedCount > 0) {
                    add("Decrypt Selected ($encryptedCount)")
                }
                if (unencryptedCount > 0) {
                    add("Encrypt Selected ($unencryptedCount)")
                }
            }
            if (items.any { !it.isDirectory }) {
                add("Shred Permanently")
            }
            add("Select All")
        }

        AlertDialog.Builder(this)
            .setItems(options.toTypedArray()) { _, which ->
                val selected = options[which]
                when (selected) {
                    "Copy Path", "Copy Paths" -> {
                        val paths = items.joinToString("\n") { it.path }
                        copyToClipboard("Path", paths)
                        activeAdapter().clearSelection()
                        Toast.makeText(this, "Path copied to clipboard", Toast.LENGTH_SHORT).show()
                    }
                    "Rename" -> showRenameDialog(items[0])
                    "Details" -> showDetailsDialog(items)
                    "Open With" -> {
                        FileViewerHelper.openFile(this, items[0])
                        activeAdapter().clearSelection()
                    }
                    getString(R.string.action_encrypt) -> {
                        encryptSingleFile(items[0])
                    }
                    getString(R.string.action_decrypt) -> {
                        decryptSingleFile(items[0])
                    }
                    "Encrypt Selected ($unencryptedCount)" -> {
                        encryptMultipleFiles(items.filter { !it.isEncrypted })
                    }
                    "Decrypt Selected ($encryptedCount)" -> {
                        decryptMultipleFiles(items.filter { it.isEncrypted })
                    }
                    selected -> {
                        if (selected.startsWith("Batch Rename")) {
                            showBatchRenameDialog(items.filter { !it.isDirectory })
                        }
                    }
                    getString(R.string.action_favorite_add) -> {
                        toggleFavorite(items[0])
                    }
                    "Select All" -> activeAdapter().selectAll()
                    "Shred Permanently" -> confirmShred(items.filter { !it.isDirectory })
                }
            }
            .show()
    }

    private fun encryptSingleFile(item: FileItem) {
        com.artraw.files.util.FileEncryption.init(this)
        val result = com.artraw.files.util.FileEncryption.encryptFileWithContext(item.file)
        if (result != null) {
            Toast.makeText(this, getString(R.string.encryption_success), Toast.LENGTH_SHORT).show()
            activeAdapter().clearSelection()
            loadDirectory(currentDirectory)
        } else {
            Toast.makeText(this, getString(R.string.encryption_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun decryptSingleFile(item: FileItem) {
        com.artraw.files.util.FileEncryption.init(this)
        val result = com.artraw.files.util.FileEncryption.decryptFileWithContext(item.file)
        if (result != null) {
            Toast.makeText(this, getString(R.string.encryption_decrypt_success), Toast.LENGTH_SHORT).show()
            activeAdapter().clearSelection()
            loadDirectory(currentDirectory)
        } else {
            Toast.makeText(this, getString(R.string.encryption_error), Toast.LENGTH_SHORT).show()
        }
    }

    private fun encryptMultipleFiles(items: List<FileItem>) {
        com.artraw.files.util.FileEncryption.init(this)
        var success = 0
        for (item in items) {
            if (com.artraw.files.util.FileEncryption.encryptFileWithContext(item.file) != null) {
                success++
            }
        }
        Toast.makeText(this, "$success files encrypted", Toast.LENGTH_SHORT).show()
        activeAdapter().clearSelection()
        loadDirectory(currentDirectory)
    }

    private fun decryptMultipleFiles(items: List<FileItem>) {
        com.artraw.files.util.FileEncryption.init(this)
        var success = 0
        for (item in items) {
            if (com.artraw.files.util.FileEncryption.decryptFileWithContext(item.file) != null) {
                success++
            }
        }
        Toast.makeText(this, "$success files decrypted", Toast.LENGTH_SHORT).show()
        activeAdapter().clearSelection()
        loadDirectory(currentDirectory)
    }

    private fun toggleFavorite(item: FileItem) {
        com.artraw.files.util.FavoritesManager.init(this)
        val isNowFavorite = com.artraw.files.util.FavoritesManager.toggleFavorite(item)
        val msg = if (isNowFavorite) "Added to favorites" else "Removed from favorites"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun showRenameDialog(item: FileItem) {
        val input = EditText(this).apply {
            setText(item.name)
            setSelection(item.name.lastIndexOf('.').coerceAtLeast(0))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.action_rename)
            .setView(input)
            .setPositiveButton(R.string.btn_ok) { _, _ ->
                val newName = input.text.toString().trim()
                val (ok, error) = operationManager.renameFile(item, newName)
                if (ok) {
                    activeAdapter().clearSelection()
                    loadDirectory(currentDirectory)
                } else {
                    Toast.makeText(this, error ?: "Rename failed", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showBatchRenameDialog(items: List<FileItem>) {
        if (items.isEmpty()) return
        val input = EditText(this).apply {
            setHint("Add prefix (e.g., 'vacation_')")
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Batch Rename ${items.size} files")
            .setMessage("Enter a prefix to add to each filename. Extension will be preserved.")
            .setView(input)
            .setPositiveButton("Rename All") { _, _ ->
                val prefix = input.text.toString().trim()
                if (prefix.isEmpty()) {
                    Toast.makeText(this, "Prefix cannot be empty", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                var success = 0
                var failed = 0
                for (item in items) {
                    val ext = if (item.isDirectory) "" else {
                        val dot = item.name.lastIndexOf('.')
                        if (dot > 0) item.name.substring(dot) else ""
                    }
                    val baseName = if (item.isDirectory) item.name else item.name.removeSuffix(ext)
                    val newName = prefix + baseName + ext
                    val (ok, error) = operationManager.renameFile(item, newName)
                    if (ok) success++ else failed++
                }
                activeAdapter().clearSelection()
                loadDirectory(currentDirectory)
                Toast.makeText(this, "Renamed $success file(s)${if (failed > 0) ", $failed failed" else ""}", Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showDetailsDialog(items: List<FileItem>) {
        if (items.size == 1) {
            val item = items[0]
            val msg = buildString {
                append("Name: ${item.name}\n\n")
                append("Path: ${item.path}\n\n")
                append("Type: ${if (item.isDirectory) "Folder" else item.mimeType}\n\n")
                append("Size: ${Formatters.formatFileSize(item.size)}\n\n")
                append("Modified: ${Formatters.formatDate(item.lastModified)}\n")
                if (item.isApk) {
                    append("\nPackage: ${item.apkPackageName ?: "Unknown"}\n")
                    append("Version: ${item.apkVersionName ?: "Unknown"}\n")
                }
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.action_details)
                .setMessage(msg)
                .setPositiveButton(R.string.btn_ok, null)
                .setNeutralButton("Copy Path") { _, _ ->
                    copyToClipboard("Path", item.path)
                    Toast.makeText(this, "Path copied: ${item.path}", Toast.LENGTH_SHORT).show()
                }
                .show()
        } else {
            val totalSize = items.sumOf { it.size }
            val folders = items.count { it.isDirectory }
            val files = items.size - folders
            val msg = "Selected: ${items.size} items\n- Files: $files\n- Folders: $folders\nTotal Size: ${Formatters.formatFileSize(totalSize)}"
            AlertDialog.Builder(this)
                .setTitle(R.string.action_details)
                .setMessage(msg)
                .setPositiveButton(R.string.btn_ok, null)
                .setNeutralButton("Copy Paths") { _, _ ->
                    val paths = items.joinToString("\n") { it.path }
                    copyToClipboard("Paths", paths)
                    Toast.makeText(this, "Paths copied to clipboard", Toast.LENGTH_SHORT).show()
                }
                .show()
        }
    }

    private fun showTypePathDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val input = EditText(this).apply {
            setText(currentDirectory.absolutePath)
            setSelection(text.length)
            hint = "e.g. /storage/emulated/0/Download"
        }
        val btnPaste = Button(this).apply {
            text = "Paste from Clipboard"
            setBackgroundResource(R.drawable.bg_button_outlined)
            setTextColor(getColor(R.color.aurora_primary))
            setOnClickListener {
                val clipMgr = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clipData = clipMgr.primaryClip
                if (clipData != null && clipData.itemCount > 0) {
                    val pasted = clipData.getItemAt(0).text?.toString()?.trim()
                    if (!pasted.isNullOrBlank()) {
                        input.setText(pasted)
                        input.setSelection(pasted.length)
                    }
                }
            }
        }
        layout.addView(input)
        layout.addView(btnPaste)

        AlertDialog.Builder(this)
            .setTitle("Go to Path")
            .setView(layout)
            .setPositiveButton("Go") { _, _ ->
                val typed = input.text.toString().trim()
                if (typed.isNotEmpty()) {
                    val target = File(typed)
                    if (target.exists()) {
                        if (target.isDirectory) {
                            if (PathSecurity.isAndroidRestrictedStorage(target)) {
                                Toast.makeText(this, R.string.perm_restricted_notice, Toast.LENGTH_LONG).show()
                            } else {
                                loadDirectory(target)
                            }
                        } else {
                            target.parentFile?.let { loadDirectory(it) }
                            FileViewerHelper.openFile(this, FileItem(file = target))
                        }
                    } else {
                        Toast.makeText(this, "Path does not exist: $typed", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun copyToClipboard(label: String, text: String) {
        val clipMgr = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, text)
        clipMgr.setPrimaryClip(clip)
    }

    private fun showSortDialog() {
        val fields = arrayOf("Name (A to Z)", "Name (Z to A)", "Date (Newest first)", "Date (Oldest first)", "Size (Largest first)", "Size (Smallest first)", "File Type")
        AlertDialog.Builder(this)
            .setTitle(R.string.action_sort)
            .setItems(fields) { _, which ->
                when (which) {
                    0 -> { settingsManager.sortField = SortField.NAME; settingsManager.sortDirection = SortDirection.ASCENDING }
                    1 -> { settingsManager.sortField = SortField.NAME; settingsManager.sortDirection = SortDirection.DESCENDING }
                    2 -> { settingsManager.sortField = SortField.DATE; settingsManager.sortDirection = SortDirection.DESCENDING }
                    3 -> { settingsManager.sortField = SortField.DATE; settingsManager.sortDirection = SortDirection.ASCENDING }
                    4 -> { settingsManager.sortField = SortField.SIZE; settingsManager.sortDirection = SortDirection.DESCENDING }
                    5 -> { settingsManager.sortField = SortField.SIZE; settingsManager.sortDirection = SortDirection.ASCENDING }
                    6 -> { settingsManager.sortField = SortField.TYPE; settingsManager.sortDirection = SortDirection.ASCENDING }
                }
                loadDirectory(currentDirectory)
            }
            .show()
    }

    private fun handleBackNavigation() {
        if (activeAdapter().isSelectionMode) {
            activeAdapter().clearSelection()
            return
        }
        val parent = currentDirectory.parentFile
        val root = repository.getPrimaryStorageRoot()
        val isAtRoot = currentDirectory.absolutePath == root.absolutePath ||
            currentDirectory.absolutePath == "/storage/emulated/0" ||
            currentDirectory.absolutePath == "/sdcard"

        if (parent != null && !isAtRoot) {
            loadDirectory(parent)
        } else {
            AdMobManager.showInterstitial(this) { finish() }
        }
    }

    fun refreshCurrentDirectory() {
        loadDirectory(currentDirectory)
    }

    private fun showCompressDialog(files: List<File>) {
        val input = android.widget.EditText(this).apply {
            val defaultName = if (files.size == 1) "${files[0].nameWithoutExtension}.zip" else "Archive.zip"
            setText(defaultName)
            setSelection(defaultName.indexOf('.'))
            setTextColor(getColor(R.color.text_primary_dark))
            setHintTextColor(getColor(R.color.text_tertiary_dark))
        }

        AlertDialog.Builder(this)
            .setTitle("Compress to ZIP")
            .setMessage("Enter archive name:")
            .setView(input)
            .setPositiveButton("Compress") { _, _ ->
                val rawName = input.text.toString().trim()
                val name = if (rawName.endsWith(".zip", ignoreCase = true)) rawName else "$rawName.zip"
                val destZip = File(currentDirectory, name)
                val progressDialog = android.app.ProgressDialog(this).apply {
                    setTitle("Compressing to ZIP")
                    setMessage("Creating $name...")
                    setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL)
                    max = 100
                    setCancelable(false)
                    show()
                }

                executor.execute {
                    val ok = com.artraw.files.archive.ArchiveManager.compress(files, destZip) { pct, _ ->
                        runOnUiThread { progressDialog.progress = pct }
                    }
                    runOnUiThread {
                        progressDialog.dismiss()
                        if (ok) {
                            Toast.makeText(this@BrowserActivity, "Created: $name", Toast.LENGTH_LONG).show()
                            activeAdapter().clearSelection()
                            loadDirectory(currentDirectory)
                        } else {
                            Toast.makeText(this@BrowserActivity, "Compression failed.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    override fun onBackPressed() {
        handleBackNavigation()
    }
}
