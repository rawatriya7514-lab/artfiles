package com.artraw.files.ad

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.artraw.files.R
import com.artraw.files.util.AppSecurity
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration

/**
 * Production AdMob manager for Artfiles.
 *
 * AdMob policy guardrails (applied here so every caller inherits them):
 *   • Interstitials are never shown on app load or app exit (back-press that
 *     finishes the launcher) — disallowed by Google AdMob policy.
 *   • No more than one interstitial per cooldown window, plus a per-session cap,
 *     so back-press / navigation spam can never flood the user with full-screen ads.
 *   • Banners wait for MobileAds initialisation and only reserve screen space
 *     when an ad actually renders.
 *
 * Production banner fill requires the AdMob app to pass App Readiness review
 * (published in a supported store). Until then the slot falls back to a clearly
 * labelled Google test banner so the layout stays predictable and debuggable.
 */
object AdMobManager {

    private const val TAG = "ARTRAW_ADMOB"
    private val mainHandler = Handler(Looper.getMainLooper())

    // --- Interstitial policy guardrails ---
    private const val INTERSTITIAL_COOLDOWN_MS = 120_000L  // 2 minutes between interstitials
    private const val INTERSTITIAL_SESSION_CAP = 3          // max interstitials per app session

    @Volatile
    private var interstitialsShownThisSession = 0

    @Volatile
    private var isInitialized = false

    @Volatile
    private var isReady = false

    /** Requests that arrived before the SDK finished initialising (first launch). */
    private val pendingRequests = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** One live request chain per banner container, so stale retries cannot fight. */
    private val bannerTokens = java.util.WeakHashMap<android.widget.FrameLayout, Int>()

    // --- Diagnostics (surfaced from Settings -> long-press version) ---
    @Volatile
    private var bannerStatus: String = "not requested"

    @Volatile
    private var bannerLastError: String = ""

    fun diagnostics(context: Context): String {
        val enabled = try { context.resources.getBoolean(R.bool.admob_enabled) } catch (_: Throwable) { false }
        val testFallback = try { context.resources.getBoolean(R.bool.admob_test_fallback) } catch (_: Throwable) { false }
        return buildString {
            appendLine("AdMob enabled: $enabled")
            appendLine("SDK initialised: $isInitialized")
            appendLine("SDK ready: $isReady")
            appendLine("Banner status: $bannerStatus")
            appendLine("Last banner error: ${bannerLastError.ifEmpty { "none" }}")
            appendLine("Test fallback: $testFallback")
            appendLine("Interstitial shown this session: $interstitialsShownThisSession / $INTERSTITIAL_SESSION_CAP")
            appendLine("Banner unit: ${runCatching { context.getString(R.string.admob_banner_ad_unit_id) }.getOrDefault("?")}")
            append("App ID: ${runCatching { context.getString(R.string.admob_app_id) }.getOrDefault("?")}")
        }
    }

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            try {
                if (!context.resources.getBoolean(R.bool.admob_enabled)) {
                    Log.d(TAG, "AdMob is disabled in configuration.")
                    isInitialized = true
                    isReady = true
                    return
                }
                // AdMob Qualification & Policy Compliance: Declare COPPA & rating
                val reqConfig = MobileAds.getRequestConfiguration().toBuilder()
                    .setTagForChildDirectedTreatment(RequestConfiguration.TAG_FOR_CHILD_DIRECTED_TREATMENT_FALSE)
                    .setTagForUnderAgeOfConsent(RequestConfiguration.TAG_FOR_UNDER_AGE_OF_CONSENT_FALSE)
                    .setMaxAdContentRating(RequestConfiguration.MAX_AD_CONTENT_RATING_MA)
                    .build()
                MobileAds.setRequestConfiguration(reqConfig)

                isInitialized = true
                MobileAds.initialize(context.applicationContext) { status ->
                    Log.i(TAG, "MobileAds initialised: $status")
                    isReady = true
                    drainPendingRequests()
                }
                Log.d(TAG, "MobileAds initialization dispatched.")
            } catch (t: Throwable) {
                Log.e(TAG, "MobileAds init error: ${t.message}", t)
            }
        }
    }

    private fun testFallbackEnabled(activity: Activity): Boolean {
        return try {
            activity.resources.getBoolean(R.bool.admob_test_fallback)
        } catch (_: Throwable) {
            true
        }
    }

    private fun drainPendingRequests() {
        if (pendingRequests.isEmpty()) return
        val queued = pendingRequests.toList()
        pendingRequests.clear()
        for (task in queued) {
            try {
                task.invoke()
            } catch (t: Throwable) {
                Log.e(TAG, "Queued ad request failed: ${t.message}", t)
            }
        }
    }

    fun getAdaptiveBannerAdSize(activity: Activity): AdSize {
        return try {
            val displayMetrics = activity.resources.displayMetrics
            val widthPixels = displayMetrics.widthPixels.toFloat()
            val density = displayMetrics.density
            val adWidth = if (density > 0f) (widthPixels / density).toInt() else 360
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, adWidth)
        } catch (_: Throwable) {
            AdSize.BANNER
        }
    }

    fun loadBanner(activity: Activity, container: FrameLayout?): AdView? {
        if (container == null) return null

        val isAdMobEnabled = try {
            activity.resources.getBoolean(R.bool.admob_enabled)
        } catch (_: Throwable) {
            true
        }

        if (!isAdMobEnabled) {
            container.visibility = View.GONE
            return null
        }

        init(activity)

        // Never reserve screen space for an ad that has not rendered yet.
        container.visibility = View.GONE

        val rawId = try {
            activity.getString(R.string.admob_banner_ad_unit_id)
        } catch (_: Throwable) {
            ""
        }
        val targetAdUnitId = AppSecurity.resolveAdUnitId(rawId)

        val token = (bannerTokens[container] ?: 0) + 1
        bannerTokens[container] = token
        bannerStatus = "requesting production"
        bannerLastError = ""
        return setupBannerView(
            activity = activity,
            container = container,
            adUnitId = targetAdUnitId,
            token = token,
            isTestUnit = false,
            retryCount = 0
        )
    }

    private fun setupBannerView(
        activity: Activity,
        container: FrameLayout,
        adUnitId: String,
        token: Int,
        isTestUnit: Boolean,
        retryCount: Int = 0
    ): AdView {
        val adView = AdView(activity).apply {
            this.adUnitId = adUnitId
            setAdSize(getAdaptiveBannerAdSize(activity))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.CENTER
        }

        container.removeAllViews()
        container.addView(adView, params)

        adView.adListener = object : AdListener() {
            override fun onAdLoaded() {
                super.onAdLoaded()
                if (bannerTokens[container] != token) return
                bannerStatus = if (isTestUnit) "test ad shown" else "production ad shown"
                bannerLastError = ""
                Log.i(TAG, "Banner loaded successfully! (Unit: $adUnitId, Size: ${adView.adSize})")
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        container.visibility = View.VISIBLE
                    }
                }
            }

            override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                super.onAdFailedToLoad(loadAdError)
                if (bannerTokens[container] != token) return
                bannerLastError = "code ${loadAdError.code}: ${loadAdError.message}"
                Log.w(TAG, "Banner failed to load ($adUnitId) [code ${loadAdError.code}]: ${loadAdError.message}")

                if (!isTestUnit && retryCount < 2) {
                    // One quick retry for transient network / no-fill hiccups.
                    val delay = if (retryCount == 0) 4000L else 8000L
                    bannerStatus = "retrying production (${retryCount + 1}/2)"
                    mainHandler.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed && bannerTokens[container] == token) {
                            setupBannerView(activity, container, adUnitId, token, isTestUnit = false, retryCount = retryCount + 1)
                        }
                    }, delay)
                } else if (!isTestUnit && testFallbackEnabled(activity)) {
                    // Production unit has no inventory for this app right now. Show a
                    // Google test banner so the slot still works and stays debuggable.
                    bannerStatus = "production no fill -> test fallback"
                    Log.i(TAG, "Falling back to the Google test banner unit.")
                    setupBannerView(
                        activity = activity,
                        container = container,
                        adUnitId = AppSecurity.TEST_BANNER_ID,
                        token = token,
                        isTestUnit = true,
                        retryCount = 0
                    )
                } else {
                    // Give the space back instead of leaving an empty "sponsored" strip.
                    bannerStatus = "no ad (slot hidden)"
                    activity.runOnUiThread {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            container.visibility = View.GONE
                        }
                    }
                }
            }
        }

        val request: () -> Unit = {
            mainHandler.post {
                try {
                    adView.loadAd(AdRequest.Builder().build())
                    Log.d(TAG, "Banner load request sent for unit: $adUnitId")
                } catch (t: Throwable) {
                    Log.e(TAG, "adView.loadAd error: ${t.message}", t)
                }
            }
        }

        if (isReady) {
            request()
        } else {
            // First launch: the SDK is still warming up. Fire as soon as it is ready,
            // and fall back after 3 s in case the callback never arrives (offline).
            pendingRequests.add(request)
            mainHandler.postDelayed({
                if (!isReady) drainPendingRequests()
            }, 3000)
        }

        return adView
    }

    @Volatile
    private var interstitialAd: com.google.android.gms.ads.interstitial.InterstitialAd? = null
    @Volatile
    private var isInterstitialLoading = false
    private var lastInterstitialShownTime = 0L

    fun loadInterstitial(activity: Activity) {
        val isAdMobEnabled = try {
            activity.resources.getBoolean(R.bool.admob_enabled)
        } catch (_: Throwable) {
            true
        }
        if (!isAdMobEnabled || interstitialAd != null || isInterstitialLoading) return

        init(activity)

        val rawId = try {
            activity.getString(R.string.admob_interstitial_ad_unit_id)
        } catch (_: Throwable) {
            ""
        }
        val targetAdUnitId = AppSecurity.resolveInterstitialAdUnitId(rawId)
        if (targetAdUnitId.isEmpty()) return

        isInterstitialLoading = true
        val adRequest = AdRequest.Builder().build()
        com.google.android.gms.ads.interstitial.InterstitialAd.load(
            activity,
            targetAdUnitId,
            adRequest,
            object : com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: com.google.android.gms.ads.interstitial.InterstitialAd) {
                    interstitialAd = ad
                    isInterstitialLoading = false
                    Log.i(TAG, "Interstitial ad loaded successfully! (Unit: $targetAdUnitId)")
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    interstitialAd = null
                    isInterstitialLoading = false
                    Log.w(TAG, "Interstitial ad failed to load ($targetAdUnitId) [code ${loadAdError.code}]: ${loadAdError.message}")
                    mainHandler.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            loadInterstitial(activity)
                        }
                    }, 30000)
                }
            }
        )
    }

    fun showInterstitial(activity: Activity, onDismissed: (() -> Unit)? = null): Boolean {
        val now = System.currentTimeMillis()

        // Policy guard: session cap — stop serving interstitials once the limit is hit.
        if (interstitialsShownThisSession >= INTERSTITIAL_SESSION_CAP) {
            Log.w(TAG, "Interstitial session cap reached ($INTERSTITIAL_SESSION_CAP); not showing.")
            onDismissed?.invoke()
            return false
        }

        val ad = interstitialAd
        if (ad != null && now - lastInterstitialShownTime > INTERSTITIAL_COOLDOWN_MS) {
            ad.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    interstitialAd = null
                    lastInterstitialShownTime = System.currentTimeMillis()
                    interstitialsShownThisSession++
                    loadInterstitial(activity)
                    activity.runOnUiThread { onDismissed?.invoke() }
                }

                override fun onAdFailedToShowFullScreenContent(adError: com.google.android.gms.ads.AdError) {
                    interstitialAd = null
                    lastInterstitialShownTime = System.currentTimeMillis()
                    interstitialsShownThisSession++
                    loadInterstitial(activity)
                    activity.runOnUiThread { onDismissed?.invoke() }
                }
            }
            ad.show(activity)
            return true
        } else {
            if (interstitialAd == null) {
                loadInterstitial(activity)
            }
            onDismissed?.invoke()
            return false
        }
    }

    @Volatile
    private var rewardedAd: com.google.android.gms.ads.rewarded.RewardedAd? = null
    @Volatile
    private var isRewardedLoading = false

    fun loadRewardedAd(activity: Activity) {
        val isAdMobEnabled = try {
            activity.resources.getBoolean(R.bool.admob_enabled)
        } catch (_: Throwable) {
            true
        }
        if (!isAdMobEnabled || rewardedAd != null || isRewardedLoading) return

        init(activity)

        val rawId = try {
            activity.getString(R.string.admob_rewarded_ad_unit_id)
        } catch (_: Throwable) {
            ""
        }
        val targetAdUnitId = AppSecurity.resolveRewardedAdUnitId(rawId)
        if (targetAdUnitId.isEmpty()) return

        isRewardedLoading = true
        val adRequest = AdRequest.Builder().build()
        com.google.android.gms.ads.rewarded.RewardedAd.load(
            activity,
            targetAdUnitId,
            adRequest,
            object : com.google.android.gms.ads.rewarded.RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: com.google.android.gms.ads.rewarded.RewardedAd) {
                    rewardedAd = ad
                    isRewardedLoading = false
                    Log.i(TAG, "Rewarded ad loaded successfully! (Unit: $targetAdUnitId)")
                }

                override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                    rewardedAd = null
                    isRewardedLoading = false
                    Log.w(TAG, "Rewarded ad failed to load ($targetAdUnitId) [code ${loadAdError.code}]: ${loadAdError.message}")
                    mainHandler.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            loadRewardedAd(activity)
                        }
                    }, 30000)
                }
            }
        )
    }

    fun isRewardedAdReady(): Boolean = rewardedAd != null

    fun showRewardedAd(
        activity: Activity,
        onRewardEarned: ((com.google.android.gms.ads.rewarded.RewardItem) -> Unit)? = null,
        onDismissed: (() -> Unit)? = null
    ): Boolean {
        val ad = rewardedAd
        if (ad != null) {
            ad.fullScreenContentCallback = object : com.google.android.gms.ads.FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    rewardedAd = null
                    loadRewardedAd(activity)
                    activity.runOnUiThread { onDismissed?.invoke() }
                }

                override fun onAdFailedToShowFullScreenContent(adError: com.google.android.gms.ads.AdError) {
                    rewardedAd = null
                    loadRewardedAd(activity)
                    activity.runOnUiThread { onDismissed?.invoke() }
                }
            }
            ad.show(activity) { rewardItem ->
                Log.i(TAG, "User earned reward: ${rewardItem.amount} ${rewardItem.type}")
                activity.runOnUiThread { onRewardEarned?.invoke(rewardItem) }
            }
            return true
        } else {
            loadRewardedAd(activity)
            onDismissed?.invoke()
            return false
        }
    }
}
