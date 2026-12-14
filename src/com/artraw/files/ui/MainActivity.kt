package com.artraw.files.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.artraw.files.R
import com.artraw.files.ad.AdMobManager
import com.artraw.files.model.FileCategory
import com.artraw.files.model.FileItem
import com.artraw.files.preview.FileViewerHelper
import com.artraw.files.repository.FileRepository
import com.artraw.files.util.AppSecurity
import com.artraw.files.util.EdgeToEdgeHelper
import com.artraw.files.util.Formatters
import com.artraw.files.util.MotionUtils
import com.artraw.files.util.PermissionsHelper
import com.artraw.files.util.SettingsManager
import com.artraw.files.util.UpdateChecker
import com.artraw.files.ui.view.RingProgressView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import java.util.concurrent.Executors

class MainActivity : BaseActivity() {

    private lateinit var repository: FileRepository
    private lateinit var settingsManager: SettingsManager
    private val executor = Executors.newSingleThreadExecutor()
    private val monitorExecutor = Executors.newSingleThreadExecutor()

    private lateinit var layoutPermissionBanner: LinearLayout
    private lateinit var btnGrantPermission: Button
    private lateinit var tvStorageTitle: TextView
    private lateinit var tvStoragePercent: TextView
    private lateinit var tvStorageUsed: TextView
    private lateinit var tvStorageFree: TextView
    private lateinit var ringStorage: RingProgressView
    private lateinit var pbStorageBar: android.widget.ProgressBar
    private lateinit var layoutRecentList: LinearLayout
    private lateinit var tvRecentEmpty: TextView
    private lateinit var adViewContainer: FrameLayout
    private var adView: AdView? = null
    private var isRecentLoading = false
    private var isStorageLoading = false
    private var lastBannerAttemptAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsManager = SettingsManager(this)
        repository = FileRepository(this)

        if (!AppSecurity.verifyIntegrity(this)) {
            Log.w("ARTRAW_SECURITY", "Non-standard environment detected; continuing in safe mode.")
        }

        setContentView(R.layout.activity_main)
        initViews()
        val mainStickyViews = mutableListOf<View>()
        findViewById<View>(R.id.bottomNavigationMain)?.let { mainStickyViews.add(it) }
        adViewContainer?.let { mainStickyViews.add(it) }

        EdgeToEdgeHelper.applyEdgeToEdge(
            activity = this,
            topHeaders = listOf(findViewById(R.id.headerMain)),
            bottomScrollViews = listOf(findViewById(R.id.scrollMainContent)),
            bottomStickyViews = mainStickyViews
        )
        setupListeners()
        initAdMob()
        setupBottomNavigation()
        applyGreeting()
        applyEntranceMotion()

        // Check storage permission on app launch
        checkPermissionsAndLoad()
        requestNotificationPermissionIfNeeded()

        // Check for app updates on startup
        UpdateChecker.checkForUpdates(this)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            val perm = android.Manifest.permission.POST_NOTIFICATIONS
            if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                val prefs = getSharedPreferences("artfiles_prefs", MODE_PRIVATE)
                if (!prefs.getBoolean("asked_notif_perm", false)) {
                    prefs.edit().putBoolean("asked_notif_perm", true).apply()
                    requestPermissions(arrayOf(perm), 1002)
                }
            }
        }
    }

    private fun initViews() {
        layoutPermissionBanner = findViewById(R.id.layoutPermissionBanner)
        btnGrantPermission = findViewById(R.id.btnGrantPermission)
        tvStorageTitle = findViewById(R.id.tvStorageTitle)
        tvStoragePercent = findViewById(R.id.tvStoragePercent)
        tvStorageUsed = findViewById(R.id.tvStorageUsed)
        tvStorageFree = findViewById(R.id.tvStorageFree)
        ringStorage = findViewById(R.id.ringStorage)
        pbStorageBar = findViewById(R.id.pbStorageBar)
        layoutRecentList = findViewById(R.id.layoutRecentList)
        tvRecentEmpty = findViewById(R.id.tvRecentEmpty)
        adViewContainer = findViewById(R.id.adViewContainer)
    }

    private var isAdMobInitializing = false
    private val adRetryHandler = Handler(Looper.getMainLooper())
    private var adRetryRunnable: Runnable? = null
    private var adRetryCount = 0
    private val MAX_AD_RETRIES = 2

    private fun initAdMob() {
        if (!resources.getBoolean(R.bool.admob_enabled)) {
            adViewContainer.visibility = View.GONE
            return
        }

        if (isAdMobInitializing) return
        isAdMobInitializing = true

        AdMobManager.init(this)
        loadBanner()
        AdMobManager.loadInterstitial(this)
        AdMobManager.loadRewardedAd(this)
    }

    private fun loadBanner() {
        lastBannerAttemptAt = System.currentTimeMillis()
        adView = AdMobManager.loadBanner(this, adViewContainer)
    }

    private fun setupListeners() {
        btnGrantPermission.setOnClickListener {
            PermissionsHelper.requestStoragePermission(this, 1001)
        }

        findViewById<View>(R.id.btnSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        findViewById<View>(R.id.cardStorage).setOnClickListener {
            openBrowser(repository.getPrimaryStorageRoot().absolutePath)
        }

        findViewById<View>(R.id.cardDeviceMonitor)?.setOnClickListener {
            startActivity(Intent(this, DeviceMonitorActivity::class.java))
        }

        findViewById<View>(R.id.chipDeviceMonitor)?.setOnClickListener {
            startActivity(Intent(this, DeviceMonitorActivity::class.java))
        }

        findViewById<View>(R.id.chipBrowseAll).setOnClickListener {
            openBrowser(repository.getPrimaryStorageRoot().absolutePath)
        }

        findViewById<View>(R.id.chipRecent).setOnClickListener {
            openCategory("recent")
        }

        findViewById<View>(R.id.chipLargeFiles).setOnClickListener {
            val intent = Intent(this, AnalyzerActivity::class.java).apply {
                putExtra("tab", "large")
            }
            startActivity(intent)
        }

        findViewById<View>(R.id.chipDuplicates).setOnClickListener {
            val intent = Intent(this, AnalyzerActivity::class.java).apply {
                putExtra("tab", "duplicates")
            }
            startActivity(intent)
        }

        findViewById<View>(R.id.btnViewAllRecent).setOnClickListener {
            openCategory("recent")
        }

        findViewById<View>(R.id.catImages).setOnClickListener { openCategory(FileCategory.IMAGES.id) }
        findViewById<View>(R.id.catVideos).setOnClickListener { openCategory(FileCategory.VIDEOS.id) }
        findViewById<View>(R.id.catAudio).setOnClickListener { openCategory(FileCategory.AUDIO.id) }
        findViewById<View>(R.id.catDocuments).setOnClickListener { openCategory(FileCategory.DOCUMENTS.id) }
        findViewById<View>(R.id.catDownloads).setOnClickListener { openCategory(FileCategory.DOWNLOADS.id) }
        findViewById<View>(R.id.catArchives).setOnClickListener { openCategory(FileCategory.ARCHIVES.id) }
        findViewById<View>(R.id.catApks).setOnClickListener { openCategory(FileCategory.APKS.id) }
        findViewById<View>(R.id.catOther).setOnClickListener { openCategory(FileCategory.OTHER.id) }
    }

    private fun openCategory(categoryId: String) {
        try {
            if (categoryId == FileCategory.IMAGES.id) {
                startActivity(Intent(this, com.artraw.files.ui.gallery.SmartGalleryActivity::class.java))
                return
            }
            val intent = Intent(this, CategoryActivity::class.java).apply {
                putExtra("category_id", categoryId)
            }
            startActivity(intent)
        } catch (e: Throwable) {
            Log.e("MainActivity", "openCategory error", e)
            Toast.makeText(this, "Error opening category: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openBrowser(path: String) {
        try {
            val intent = Intent(this, BrowserActivity::class.java).apply {
                putExtra("initial_path", path)
            }
            startActivity(intent)
        } catch (e: Throwable) {
            Log.e("MainActivity", "openBrowser error", e)
            Toast.makeText(this, "Error opening browser: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkPermissionsAndLoad() {
        try {
            val hasPerm = PermissionsHelper.hasStoragePermission(this)
            if (hasPerm) {
                layoutPermissionBanner.visibility = View.GONE
                loadStorageStats()
                loadRecentFiles()
            } else {
                // Launch beautiful PermissionActivity instead of showing inline banner
                PermissionsHelper.requestStoragePermission(this, 1001)
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "checkPermissionsAndLoad error", e)
        }
    }

    private fun animatePercent(target: Int) {
        if (!MotionUtils.enabled(this)) {
            tvStoragePercent.text = "$target%"
            return
        }
        val animator = android.animation.ValueAnimator.ofInt(0, target)
        animator.duration = 720
        animator.interpolator = android.view.animation.DecelerateInterpolator(1.6f)
        animator.addUpdateListener {
            tvStoragePercent.text = "${it.animatedValue}%"
        }
        animator.start()
    }

    private fun animateStorageBar(target: Int) {
        if (!MotionUtils.enabled(this)) {
            pbStorageBar.progress = target
            return
        }
        val animator = android.animation.ValueAnimator.ofInt(0, target)
        animator.duration = 820
        animator.startDelay = 120
        animator.interpolator = android.view.animation.DecelerateInterpolator(1.6f)
        animator.addUpdateListener {
            pbStorageBar.progress = it.animatedValue as Int
        }
        animator.start()
    }

    private fun loadStorageStats() {
        if (isStorageLoading) return
        isStorageLoading = true
        executor.execute {
            try {
                val statsList = repository.getStorageStats()
                val primary = statsList.firstOrNull { !it.isExternalSd } ?: return@execute

                runOnUiThread {
                    isStorageLoading = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    try {
                        tvStorageTitle.text = primary.name
                        ringStorage.setProgress(
                            primary.usedPercent.toFloat(),
                            animate = MotionUtils.enabled(this@MainActivity)
                        )
                        animatePercent(primary.usedPercent)
                        animateStorageBar(primary.usedPercent)

                        val usedStr = Formatters.formatFileSize(primary.usedBytes)
                        val totalStr = Formatters.formatFileSize(primary.totalBytes)
                        val freeStr = Formatters.formatFileSize(primary.freeBytes)

                        tvStorageUsed.text = getString(R.string.storage_used_compact, usedStr, totalStr)
                        tvStorageFree.text = getString(R.string.storage_free, freeStr)
                    } catch (e: Exception) {
                        Log.e("MainActivity", "Error updating storage UI", e)
                    }
                }
            } catch (e: Exception) {
                isStorageLoading = false
                Log.e("MainActivity", "Error calculating storage stats", e)
            }
        }
    }

    private fun loadRecentFiles() {
        if (isRecentLoading) return
        isRecentLoading = true
        executor.execute {
            try {
                val recent = repository.getRecentFiles(limit = 6)
                runOnUiThread {
                    isRecentLoading = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    try {
                        val animateRows = layoutRecentList.childCount <= 1 &&
                            MotionUtils.enabled(this@MainActivity)
                        layoutRecentList.removeAllViews()
                        if (recent.isEmpty()) {
                            tvRecentEmpty.visibility = View.VISIBLE
                            layoutRecentList.addView(tvRecentEmpty)
                            tvRecentEmpty.text = getString(R.string.search_no_results)
                        } else {
                            recent.forEachIndexed { index, item ->
                                val row = LayoutInflater.from(this).inflate(R.layout.item_file_list, layoutRecentList, false)
                                val icon = row.findViewById<ImageView>(R.id.imgFileIcon)
                                val name = row.findViewById<TextView>(R.id.tvFileName)
                                val meta = row.findViewById<TextView>(R.id.tvFileMeta)

                                name.text = item.name
                                meta.text = "${Formatters.formatFileSize(item.size)} • ${Formatters.formatDate(item.lastModified)}"

                                val isApk = item.isApk || item.category == FileCategory.APKS || item.extension.equals("apk", ignoreCase = true)
                                val iconRes = when {
                                    isApk -> R.drawable.ic_apk
                                    item.category == FileCategory.IMAGES -> R.drawable.ic_image
                                    item.category == FileCategory.VIDEOS -> R.drawable.ic_video
                                    item.category == FileCategory.AUDIO -> R.drawable.ic_audio
                                    item.category == FileCategory.DOCUMENTS -> R.drawable.ic_document
                                    item.category == FileCategory.ARCHIVES -> R.drawable.ic_archive
                                    else -> R.drawable.ic_file
                                }
                                icon.imageTintList = null
                                icon.colorFilter = null
                                icon.clearColorFilter()
                                icon.setImageResource(iconRes)
                                if (item.category == FileCategory.IMAGES || item.category == FileCategory.VIDEOS || item.category == FileCategory.AUDIO || isApk) {
                                    com.artraw.files.util.ThumbnailLoader.loadThumbnail(icon, item, targetSize = 120, defaultIconRes = iconRes)
                                }

                                val btnCopy = row.findViewById<ImageView>(R.id.btnItemCopyPath)
                                btnCopy?.setOnClickListener {
                                    com.artraw.files.util.ClipboardHelper.copyPath(this, item.file)
                                }

                                row.setOnClickListener {
                                    if (item.isDirectory) {
                                        openBrowser(item.file.absolutePath)
                                    } else {
                                        FileViewerHelper.openFile(this, item)
                                    }
                                }

                                row.setOnLongClickListener {
                                    com.artraw.files.ui.dialog.FileActionDialog.show(this, item)
                                    true
                                }
                                row.alpha = 1f
                                layoutRecentList.addView(row)
                                if (animateRows) {
                                    MotionUtils.fadeUp(
                                        row,
                                        delayMs = 120L + index * 42L,
                                        distanceDp = 8f
                                    )
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("MainActivity", "Error displaying recent files", e)
                    }
                }
            } catch (e: Exception) {
                isRecentLoading = false
                Log.e("MainActivity", "Error fetching recent files", e)
            }
        }
    }

    private fun setupBottomNavigation() {
        val navItems = listOf(
            R.id.btnNavHome to R.id.tvNavHome,
            R.id.btnNavBrowse to R.id.tvNavBrowse,
            R.id.btnNavAnalysis to R.id.tvNavAnalysis,
            R.id.btnNavSettings to R.id.tvNavSettings
        )

        fun setActive(index: Int, animate: Boolean = true) {
            navItems.forEachIndexed { i, (btnId, tvId) ->
                val isActive = i == index
                val container = findViewById<LinearLayout>(btnId)
                container.setBackgroundResource(
                    if (isActive) R.drawable.bg_clay_dock_active else R.drawable.bg_clay_dock_socket
                )
                val tint = resources.getColor(
                    if (isActive) R.color.aurora_primary else R.color.aurora_text_secondary,
                    null
                )
                for (childIndex in 0 until container.childCount) {
                    val child = container.getChildAt(childIndex)
                    if (child is ImageView) {
                        child.imageTintList = android.content.res.ColorStateList.valueOf(tint)
                        if (isActive && animate) MotionUtils.pop(child)
                    }
                    if (child is TextView) {
                        child.setTextColor(tint)
                        child.setTypeface(
                            child.typeface,
                            if (isActive) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                        )
                    }
                }
                if (isActive && animate) {
                    container.scaleX = 0.94f
                    container.scaleY = 0.94f
                    container.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(260)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
                        .start()
                }
                findViewById<TextView>(tvId).setTextColor(tint)
            }
        }

        setActive(0, animate = false)

        findViewById<LinearLayout>(R.id.btnNavHome).setOnClickListener {
            setActive(0)
        }

        findViewById<LinearLayout>(R.id.btnNavBrowse).setOnClickListener {
            startActivity(Intent(this, BrowserActivity::class.java).apply {
                putExtra("initial_path", repository.getPrimaryStorageRoot().absolutePath)
            })
        }

        findViewById<LinearLayout>(R.id.btnNavAnalysis).setOnClickListener {
            startActivity(Intent(this, ToolboxActivity::class.java))
        }

        findViewById<LinearLayout>(R.id.btnNavSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private fun applyGreeting() {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val greeting = when {
            hour < 5 -> "Late night"
            hour < 12 -> "Good morning"
            hour < 17 -> "Good afternoon"
            hour < 21 -> "Good evening"
            else -> "Good night"
        }
        findViewById<TextView>(R.id.tvHeaderSubtitle)?.text = "$greeting · your files, in order"
    }

    private fun applyEntranceMotion() {
        val quickActions = listOf(
            R.id.chipBrowseAll, R.id.chipRecent, R.id.chipLargeFiles, R.id.chipDuplicates
        )
        val categories = listOf(
            R.id.catImages, R.id.catVideos, R.id.catAudio, R.id.catDocuments,
            R.id.catDownloads, R.id.catArchives, R.id.catApks, R.id.catOther
        )

        // Tactile press feedback everywhere the finger can land.
        findViewById<View>(R.id.cardStorage)?.let { MotionUtils.pressScale(it, 0.99f) }
        findViewById<View>(R.id.cardDeviceMonitor)?.let { MotionUtils.pressScale(it, 0.99f) }
        quickActions.forEach { id ->
            findViewById<View>(id)?.let { MotionUtils.pressScale(it, 0.94f) }
        }
        categories.forEach { id ->
            findViewById<View>(id)?.let { MotionUtils.pressScale(it, 0.95f) }
        }
        findViewById<View>(R.id.btnSettings)?.let { MotionUtils.pressScale(it, 0.9f) }
        findViewById<View>(R.id.btnViewAllRecent)?.let { MotionUtils.pressScale(it, 0.94f) }

        // Reading-order reveal: hero, quick actions, health strip, categories.
        val sequence = mutableListOf<View>()
        findViewById<View>(R.id.cardStorage)?.let { sequence.add(it) }
        quickActions.forEach { id -> findViewById<View>(id)?.let { sequence.add(it) } }
        findViewById<View>(R.id.cardDeviceMonitor)?.let { sequence.add(it) }
        categories.forEach { id -> findViewById<View>(id)?.let { sequence.add(it) } }
        MotionUtils.revealGroup(sequence, startDelayMs = 40L, stepMs = 34L, distanceDp = 14f)
    }

    override fun onResume() {
        super.onResume()
        try {
            adView?.resume()
            val now = System.currentTimeMillis()
            if (adViewContainer.visibility != View.VISIBLE && now - lastBannerAttemptAt > 30_000L) {
                lastBannerAttemptAt = now
                loadBanner()
            }
        } catch (_: Throwable) {}
        checkPermissionsAndLoad()
        updateDeviceMonitorPreview()
    }

    private fun updateDeviceMonitorPreview() {
        // /proc and /sys reads never belong on the main thread.
        monitorExecutor.execute {
            val snapshot = try {
                val thermal = com.artraw.files.monitor.ThermalMonitorManager.getThermalSnapshot(this)
                val cpu = com.artraw.files.monitor.DeviceHardwareHelper.getCpuSnapshot()
                val hasUsage = com.artraw.files.monitor.AppUsageHelper.hasUsagePermission(this)
                Triple(thermal.currentTempCelsius, "${cpu.coreCount} Cores • ${cpu.governor}", hasUsage)
            } catch (_: Throwable) {
                return@execute
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                findViewById<TextView>(R.id.tvMainLiveTempBadge)?.text =
                    "${String.format("%.1f", snapshot.first)}°C"
                findViewById<TextView>(R.id.tvMainCpuSummary)?.text = snapshot.second
                findViewById<TextView>(R.id.tvMainUsageSummary)?.text =
                    if (snapshot.third) "Live Timeline →" else "Tap to Grant →"
            }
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
            adRetryRunnable?.let { adRetryHandler.removeCallbacks(it) }
            adView?.destroy()
            monitorExecutor.shutdownNow()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        checkPermissionsAndLoad()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Standard Android behavior: keep the app running in the background instead of destroying MainActivity
        moveTaskToBack(true)
    }
}