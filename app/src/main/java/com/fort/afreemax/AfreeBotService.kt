package com.fort.afreemax

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.random.Random

class AfreeBotService : AccessibilityService() {

    companion object {
        @Volatile var instance: AfreeBotService? = null
    }

    private enum class Step {
        WAIT_AFREE_LOAD,
        SHORTS_FEED,
        PROFILE_GRID,
        PROFILE_SHORT_PLAYER,
        VIDEOS_FEED,
        VIDEO_PLAYER
    }

    private enum class FollowButtonState {
        CAN_FOLLOW,
        ALREADY_FOLLOWING,
        UNKNOWN
    }

    private data class AfreeWindowTarget(
        val root: AccessibilityNodeInfo?,
        val bounds: Rect,
        val rootBounds: Rect,
        val isFloating: Boolean,
        val focusedIsAfree: Boolean
    )

    private val handler = Handler(Looper.getMainLooper())
    private val overlayTimerTick = object : Runnable {
        override fun run() {
            if (!BotTelemetry.botRunning) return
            updateOverlayUi()
            handler.postDelayed(this, 1000L)
        }
    }
    private val autoResumeWatchdog = object : Runnable {
        override fun run() {
            if (!BotTelemetry.botAutoPaused || BotTelemetry.botRunning) return
            val cfg = BotConfig.load(this@AfreeBotService)
            if (resolveAfreeWindow(cfg) != null) {
                resumeFromAutoPause()
                return
            }
            handler.postDelayed(this, 650L)
        }
    }
    private var overlayView: LinearLayout? = null
    private var overlayLabel: TextView? = null
    private var overlayBtn: Button? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var stepScheduled = false
    private var resumePending = false

    private var activeWindowRect = Rect()
    private var activeRootRect = Rect()
    private var lastCropRect = Rect()
    private var screenshotSecureBlocked = false
    private var activeWindowIsFloating = false
    private var focusedIsAfree = true
    private var activeAfreeRoot: AccessibilityNodeInfo? = null

    private var currentStep = Step.WAIT_AFREE_LOAD
    private val visitedProfiles = LinkedHashSet<String>()
    private val recentAuthorFingerprints = ArrayDeque<IntArray>(12)
    private var profileTileIdx = 0
    private var profileVideosDone = 0
    private var profileConsecutiveLiked = 0
    private var profileGridScrolls = 0
    private var profileWaitRetries = 0
    private var profilePlayerWaitRetries = 0
    private var profileFirstTileTappedAtMs = 0L
    private var videoWaitRetries = 0
    private var videoFeedWaitRetries = 0
    private var shortsWaitRetries = 0
    private var startupWaitAttempts = 0
    private var sameCardScrollRetries = 0
    private var measuredVideoCardPitchPx = 0f
    private var currentTopCardBottomPx = 0
    private var lastCompletedCardSig: String? = null
    private var lastCompletedCardFp: IntArray? = null
    private var currentVideoSig: String? = null
    private var currentVideoFp: IntArray? = null
    private var lastProfileGridFp: IntArray? = null
    private var unknownScreenRetries = 0
    private var lastAiShortTag = "IA"
    private var lastAuthorVisualFp: IntArray? = null
    private var profileOpenTapRetried = false
    private var lastScreenshotAtMs = 0L
    private var minScreenshotIntervalMs = 130L
    private var launchGraceUntilMs = 0L
    private var outsideAfreeCount = 0
    private var lastLicenseCheckMs = 0L
    private val popupErrorTimestampsMs = ArrayDeque<Long>()
    private var lastPopupCountedAtMs = 0L
    private var samePopupDismissAttempts = 0
    private var skipProfileOpenForCurrentShort = false
    private var abortVideoToFeedPending = false
    private var abortVideoBackAttempts = 0
    private var activeBotMode = 1

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val dp = DeviceProfile.detect(this)
        activeBotMode = BotConfig.load(this).botMode
        BotTelemetry.log("AfreeMax v1.9.7 Turbo + Bot Follow · ${dp.summaryLabel()}")
        showFloatingOverlay()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = overlayView
        val params = overlayParams
        if (view != null && params != null) {
            try {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                val full = DeviceProfile.fullScreenMetrics(this)
                val maxX = (full.first - 140).coerceAtLeast(16)
                val maxY = (full.second - 100).coerceAtLeast(24)
                params.x = params.x.coerceIn(8, maxX)
                params.y = params.y.coerceIn(24, maxY)
                wm.updateViewLayout(view, params)
                val orientLabel = if (newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE) "Paysage" else "Portrait"
                BotTelemetry.log("Rotation détectée : $orientLabel (${full.first}×${full.second})")
                updateOverlayUi()
            } catch (_: Exception) {
            }
        }
    }

    private fun isTransientSystemPackage(pkg: String): Boolean {
        val low = pkg.lowercase()
        return low == "com.android.systemui" ||
            low == "android" ||
            low.contains("permission") ||
            low.contains("inputmethod") ||
            low.contains("gboard") ||
            low.contains("keyboard") ||
            low.contains("miui.security") ||
            low.contains("lbe.security")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val et = event.eventType
        if (et != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            et != AccessibilityEvent.TYPE_WINDOWS_CHANGED
        ) return

        val cfg = BotConfig.load(this)
        val evPkg = event.packageName?.toString() ?: ""

        if (BotTelemetry.botAutoPaused && !BotTelemetry.botRunning) {
            if (!resumePending && (isTargetAfreePackage(evPkg, cfg) || resolveAfreeWindow(cfg) != null)) {
                resumePending = true
                handler.postDelayed({
                    resumePending = false
                    if (BotTelemetry.botAutoPaused && !BotTelemetry.botRunning && resolveAfreeWindow(cfg) != null) {
                        resumeFromAutoPause()
                    }
                }, 480L)
            }
            return
        }

        if (!BotTelemetry.botRunning) return
        if (evPkg.isNotEmpty() && isTransientSystemPackage(evPkg)) return

        if (System.currentTimeMillis() > launchGraceUntilMs &&
            !isTargetAfreePackage(evPkg, cfg) &&
            resolveAfreeWindow(cfg) == null
        ) {
            handler.postDelayed({
                if (!BotTelemetry.botRunning) return@postDelayed
                if (System.currentTimeMillis() > launchGraceUntilMs && resolveAfreeWindow(cfg) == null) {
                    autoPauseTask("Pause auto : hors d'AFree")
                }
            }, 380L)
        }
    }

    override fun onInterrupt() {
        stopTask("Service interrompu")
    }

    override fun onDestroy() {
        stopTask("Service arrêté")
        removeFloatingOverlay()
        instance = null
        super.onDestroy()
    }

    private fun isTargetAfreePackage(pkg: String, cfg: BotConfig): Boolean {
        if (pkg.isEmpty()) return false
        return pkg == cfg.targetPackage || pkg.contains("afree", ignoreCase = true)
    }

    private fun resolveAfreeWindow(cfg: BotConfig): AfreeWindowTarget? {
        val full = DeviceProfile.fullScreenMetrics(this)
        val fullW = full.first.coerceAtLeast(320)
        val fullH = full.second.coerceAtLeast(320)

        val activeRoot = rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString() ?: ""
        val focusedIsAfreeNow = isTargetAfreePackage(activePkg, cfg)

        var bestTarget: AfreeWindowTarget? = null
        var bestArea = -1L

        try {
            val winList = windows
            if (winList != null) {
                for (win in winList) {
                    if (win.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val wRoot = win.root ?: continue
                    val pkg = wRoot.packageName?.toString() ?: ""
                    if (!isTargetAfreePackage(pkg, cfg)) continue
                    val r = Rect()
                    win.getBoundsInScreen(r)
                    if (r.width() < 140 || r.height() < 180) continue
                    val rr = Rect()
                    wRoot.getBoundsInScreen(rr)
                    if (rr.width() < 80 || rr.height() < 80) rr.set(r)
                    val area = r.width().toLong() * r.height().toLong()
                    val looksFloating = (r.width() < (fullW * 0.88f).toInt() || r.height() < (fullH * 0.82f).toInt())
                    val target = AfreeWindowTarget(
                        root = wRoot,
                        bounds = r,
                        rootBounds = rr,
                        isFloating = looksFloating,
                        focusedIsAfree = focusedIsAfreeNow || win.isFocused || win.isActive
                    )
                    if (win.isFocused || bestTarget == null || area > bestArea) {
                        bestTarget = target
                        bestArea = area
                        if (win.isFocused) break
                    }
                }
            }
        } catch (_: Exception) {
        }

        if (bestTarget != null) return bestTarget

        if (activeRoot != null && focusedIsAfreeNow) {
            val r = Rect()
            activeRoot.getBoundsInScreen(r)
            if (r.width() < 140 || r.height() < 180) {
                r.set(0, 0, fullW, fullH)
            }
            val looksFloating = (r.width() < (fullW * 0.88f).toInt() || r.height() < (fullH * 0.82f).toInt())
            return AfreeWindowTarget(
                root = activeRoot,
                bounds = r,
                rootBounds = Rect(r),
                isFloating = looksFloating,
                focusedIsAfree = true
            )
        }
        return null
    }

    private fun applyActiveWindowTarget(target: AfreeWindowTarget) {
        activeAfreeRoot = target.root
        activeWindowRect.set(target.bounds)
        activeRootRect.set(target.rootBounds)
        activeWindowIsFloating = target.isFloating
        focusedIsAfree = target.focusedIsAfree
    }

    private fun currentAfreeRoot(cfg: BotConfig = BotConfig.load(this)): AccessibilityNodeInfo? {
        val target = resolveAfreeWindow(cfg) ?: return null
        applyActiveWindowTarget(target)
        return target.root
    }

    private fun nodeBoundsLocal(n: AccessibilityNodeInfo, out: Rect) {
        n.getBoundsInScreen(out)
        val winW = activeWindowRect.width()
        val winH = activeWindowRect.height()
        if (winW <= 0 || winH <= 0) return

        val rootW = activeRootRect.width()
        val rootH = activeRootRect.height()
        if (activeWindowIsFloating && rootW > 0 && rootH > 0) {
            // Cas 1 (MIUI/HyperOS freeform mis à l'échelle) : les nœuds sont en coordonnées virtuelles (ex. 1080x2400)
            // alors que la fenêtre flottante à l'écran mesure ex. 540x960.
            val scaledX = abs(rootW - winW) > (winW * 0.12f)
            val scaledY = abs(rootH - winH) > (winH * 0.12f)
            if (scaledX || scaledY) {
                val l = ((out.left - activeRootRect.left).toFloat() * winW / rootW).toInt()
                val t = ((out.top - activeRootRect.top).toFloat() * winH / rootH).toInt()
                val r = ((out.right - activeRootRect.left).toFloat() * winW / rootW).toInt()
                val b = ((out.bottom - activeRootRect.top).toFloat() * winH / rootH).toInt()
                out.set(l, t, r, b)
                return
            }
            // Cas 2 : certaines ROMs retournent des nœuds déjà relatifs à (0,0) dans la fenêtre flottante
            if (activeRootRect.left <= 8 && activeRootRect.top <= 8 &&
                (activeWindowRect.left > 24 || activeWindowRect.top > 24)
            ) {
                return
            }
        }
        out.offset(-activeWindowRect.left, -activeWindowRect.top)
    }

    private fun abortIfOutsideAfree(cfg: BotConfig): Boolean {
        if (!BotTelemetry.botRunning) return true
        val target = resolveAfreeWindow(cfg)
        if (target == null) {
            if (System.currentTimeMillis() > launchGraceUntilMs) {
                autoPauseTask("Pause auto : hors d'AFree")
            }
            return true
        }
        applyActiveWindowTarget(target)
        return false
    }

    private fun autoPauseTask(reason: String = "Pause auto : hors d'AFree") {
        if (!BotTelemetry.botRunning && BotTelemetry.botAutoPaused) return
        BotTelemetry.botRunning = false
        BotTelemetry.markPaused()
        BotTelemetry.statusText = "$reason (reprise auto)"
        BotTelemetry.aiScreenText = "IA Vision : En pause auto"
        stepScheduled = false
        resumePending = false
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed(autoResumeWatchdog, 650L)
        BotTelemetry.log("Bot en pause auto : $reason")
        updateOverlayUi()
    }

    private fun resumeFromAutoPause() {
        if (!BotTelemetry.botAutoPaused || BotTelemetry.botRunning) return
        if (!FirebaseLicenseClient.isAccessAllowedLocally(this)) {
            stopTask("Abonnement expiré ou accès non autorisé")
            return
        }
        val cfg = BotConfig.load(this)
        val target = resolveAfreeWindow(cfg) ?: return
        applyActiveWindowTarget(target)
        resumePending = false
        handler.removeCallbacks(autoResumeWatchdog)
        lastLicenseCheckMs = android.os.SystemClock.elapsedRealtime()
        outsideAfreeCount = 0
        BotTelemetry.botRunning = true
        BotTelemetry.markStarted(resetElapsed = false)
        handler.removeCallbacks(overlayTimerTick)
        handler.postDelayed(overlayTimerTick, 1000L)
        val tag = if (target.isFloating) "flottant" else "écran"
        BotTelemetry.statusText = "Reprise auto ($tag)..."
        BotTelemetry.log("Reprise auto sur AFree ($tag) — timer conservé")
        updateOverlayUi()
        scheduleNextStep(420L)
    }

    fun startTask(launchApp: Boolean = true) {
        val cfg = BotConfig.load(this)
        if (BotTelemetry.botRunning) return
        if (!FirebaseLicenseClient.isAccessAllowedLocally(this)) {
            val snap = FirebaseLicenseClient.currentSnapshot(this)
            BotTelemetry.statusText = "Accès bloqué : ${snap.remainingLabel()}"
            BotTelemetry.log("Démarrage refusé : ${snap.message}")
            updateOverlayUi()
            return
        }
        handler.removeCallbacks(autoResumeWatchdog)
        resumePending = false
        lastLicenseCheckMs = android.os.SystemClock.elapsedRealtime()
        BotTelemetry.botRunning = true
        BotTelemetry.markStarted(resetElapsed = true)
        handler.removeCallbacks(overlayTimerTick)
        handler.postDelayed(overlayTimerTick, 1000L)
        profileTileIdx = 0
        profileVideosDone = 0
        profileConsecutiveLiked = 0
        profileGridScrolls = 0
        profileWaitRetries = 0
        profilePlayerWaitRetries = 0
        profileFirstTileTappedAtMs = 0L
        videoWaitRetries = 0
        videoFeedWaitRetries = 0
        shortsWaitRetries = 0
        startupWaitAttempts = 0
        sameCardScrollRetries = 0
        measuredVideoCardPitchPx = 0f
        currentTopCardBottomPx = 0
        lastCompletedCardSig = null
        lastCompletedCardFp = null
        currentVideoSig = null
        currentVideoFp = null
        lastProfileGridFp = null
        recentAuthorFingerprints.clear()
        lastAuthorVisualFp = null
        profileOpenTapRetried = false
        unknownScreenRetries = 0
        lastAiShortTag = "IA"
        outsideAfreeCount = 0
        popupErrorTimestampsMs.clear()
        lastPopupCountedAtMs = 0L
        samePopupDismissAttempts = 0
        skipProfileOpenForCurrentShort = false
        abortVideoToFeedPending = false
        abortVideoBackAttempts = 0
        launchGraceUntilMs = System.currentTimeMillis() + 20000L
        currentStep = Step.WAIT_AFREE_LOAD
        activeBotMode = cfg.botMode

        val modeName = when (cfg.botMode) {
            1 -> "Shorts + Profil"
            2 -> "Onglet Vidéos"
            3 -> "Follow uniquement"
            else -> "Shorts rapide"
        }
        val aiTag = if (cfg.enableVisionAi) " [IA Vision]" else ""
        BotTelemetry.log("Démarré ($modeName$aiTag) — attente d'AFree...")
        BotTelemetry.aiScreenText = if (cfg.enableVisionAi) "IA Vision : Démarrage..." else "IA Vision : Désactivée"
        updateOverlayUi()

        val existingWin = resolveAfreeWindow(cfg)
        val alreadyInsideAfree = existingWin != null
        if (existingWin != null) {
            applyActiveWindowTarget(existingWin)
        }

        if (!alreadyInsideAfree && launchApp) {
            BotTelemetry.statusText = "Ouverture d'AFree..."
            updateOverlayUi()
            val launched = tryLaunchTargetPackage(cfg.targetPackage)
            if (!launched) {
                stopTask("AFree introuvable — ouvre AFree puis appuie sur GO")
                return
            }
        }

        scheduleNextStep(if (alreadyInsideAfree) 220L else 1200L)
    }

    private fun tryLaunchTargetPackage(pkg: String): Boolean {
        try {
            val direct = packageManager.getLaunchIntentForPackage(pkg)
            if (direct != null) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                startActivity(direct)
                return true
            }
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(pkg)
            }
            val resolved = packageManager.queryIntentActivities(mainIntent, 0).firstOrNull()
            if (resolved != null) {
                val explicit = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setClassName(resolved.activityInfo.packageName, resolved.activityInfo.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(explicit)
                return true
            }
        } catch (e: Exception) {
            BotTelemetry.log("Erreur lancement $pkg : ${e.message}")
        }
        return false
    }

    fun stopTask(reason: String = "Arrêt manuel") {
        if (!BotTelemetry.botRunning && !BotTelemetry.botAutoPaused && BotTelemetry.statusText == reason) return
        BotTelemetry.botRunning = false
        BotTelemetry.markStopped()
        resumePending = false
        BotTelemetry.statusText = reason
        BotTelemetry.aiScreenText = "IA Vision : En veille"
        stepScheduled = false
        handler.removeCallbacksAndMessages(null)
        BotTelemetry.log("Bot arrêté : $reason")
        updateOverlayUi()
    }

    private fun scheduleNextStep(delayMs: Long) {
        if (!BotTelemetry.botRunning || stepScheduled) return
        stepScheduled = true
        handler.postDelayed({
            stepScheduled = false
            runSingleStep()
        }, delayMs)
    }

    private fun captureAiAnalysis(
        cfg: BotConfig,
        dp: DeviceProfile,
        throttleRetriesLeft: Int = 3,
        hintCheck: Triple<Float, Float, Pair<Int, Int>>? = null,
        onReady: (AiScreenAnalysis?) -> Unit
    ) {
        if (!cfg.enableVisionAi || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onReady(null)
            return
        }
        val elapsed = System.currentTimeMillis() - lastScreenshotAtMs
        if (elapsed in 0 until minScreenshotIntervalMs) {
            handler.postDelayed({
                if (BotTelemetry.botRunning) captureAiAnalysis(cfg, dp, throttleRetriesLeft, hintCheck, onReady)
            }, minScreenshotIntervalMs - elapsed)
            return
        }
        val cropRect = Rect(activeWindowRect)
        val isFloatCrop = activeWindowIsFloating
        lastScreenshotAtMs = System.currentTimeMillis()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var analysis: AiScreenAnalysis? = null
                        var softBmp: Bitmap? = null
                        var croppedBmp: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            if (hw != null) {
                                softBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                            if (softBmp != null) {
                                var targetBmp: Bitmap = softBmp
                                if (cropRect.width() >= 140 && cropRect.height() >= 180 &&
                                    (isFloatCrop || cropRect.width() < softBmp.width - 8 || cropRect.height() < softBmp.height - 8)
                                ) {
                                    val cL = cropRect.left.coerceIn(0, (softBmp.width - 2).coerceAtLeast(0))
                                    val cT = cropRect.top.coerceIn(0, (softBmp.height - 2).coerceAtLeast(0))
                                    val cW = cropRect.width().coerceAtMost(softBmp.width - cL)
                                    val cH = cropRect.height().coerceAtMost(softBmp.height - cT)
                                    if (cW >= 120 && cH >= 150) {
                                        croppedBmp = Bitmap.createBitmap(softBmp, cL, cT, cW, cH)
                                        targetBmp = croppedBmp
                                        lastCropRect.set(cL, cT, cL + cW, cT + cH)
                                    } else {
                                        lastCropRect.set(0, 0, softBmp.width, softBmp.height)
                                    }
                                } else {
                                    lastCropRect.set(0, 0, softBmp.width, softBmp.height)
                                }
                                val analyzeDp = if (targetBmp.width != dp.widthPx || targetBmp.height != dp.heightPx) {
                                    DeviceProfile.forBounds(
                                        this@AfreeBotService,
                                        Rect(lastCropRect.left, lastCropRect.top, lastCropRect.left + targetBmp.width, lastCropRect.top + targetBmp.height),
                                        isFloatCrop
                                    )
                                } else {
                                    dp
                                }
                                screenshotSecureBlocked = false
                                analysis = VisionAiEngine.analyze(targetBmp, analyzeDp, hintCheck)
                                lastAiShortTag = analysis.shortTag
                                BotTelemetry.aiScreenText = "IA Vision : ${analysis.confidenceNote}"
                            }
                        } catch (_: Exception) {
                        } finally {
                            try {
                                screenshot.hardwareBuffer.close()
                            } catch (_: Exception) {
                            }
                            croppedBmp?.recycle()
                            softBmp?.recycle()
                        }
                        handler.post { onReady(analysis) }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && throttleRetriesLeft > 0) {
                            minScreenshotIntervalMs = (minScreenshotIntervalMs + 110L).coerceAtMost(520L)
                            val waitMs = minScreenshotIntervalMs.coerceAtLeast(240L)
                            handler.postDelayed({
                                if (BotTelemetry.botRunning) captureAiAnalysis(cfg, dp, throttleRetriesLeft - 1, hintCheck, onReady)
                            }, waitMs)
                        } else {
                            if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                                screenshotSecureBlocked = true
                            }
                            handler.post { onReady(null) }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            onReady(null)
        }
    }

    private fun runSingleStep() {
        if (!BotTelemetry.botRunning) return
        val cfg = BotConfig.load(this)
        activeBotMode = cfg.botMode

        val activeLimitCounter = if (cfg.botMode == 3) BotTelemetry.followsCount.get() else BotTelemetry.likesCount.get()
        if (cfg.sessionLimit > 0 && activeLimitCounter >= cfg.sessionLimit) {
            val unit = if (cfg.botMode == 3) "follows" else "likes"
            stopTask("Limite de ${cfg.sessionLimit} $unit atteinte")
            return
        }

        val winTarget = resolveAfreeWindow(cfg)
        if (winTarget == null) {
            if (System.currentTimeMillis() < launchGraceUntilMs) {
                BotTelemetry.statusText = "Ouverture d'AFree..."
                updateOverlayUi()
                scheduleNextStep(700L)
                return
            }
            outsideAfreeCount++
            if (outsideAfreeCount >= 2) {
                autoPauseTask("Pause auto : hors d'AFree")
                return
            }
            scheduleNextStep(420L)
            return
        }

        val root = winTarget.root
        applyActiveWindowTarget(winTarget)

        outsideAfreeCount = 0
        if (currentStep != Step.WAIT_AFREE_LOAD) {
            launchGraceUntilMs = 0L
        }

        val dp = if (winTarget.isFloating) {
            DeviceProfile.forBounds(this, winTarget.bounds, true)
        } else {
            DeviceProfile.detect(this)
        }
        val w = dp.widthPx
        val h = dp.heightPx

        captureAiAnalysis(cfg, dp) { ai ->
            if (!BotTelemetry.botRunning) return@captureAiAnalysis
            val freshRoot = currentAfreeRoot(cfg) ?: root
            val popupOkPos = detectErrorPopupOkTarget(freshRoot, ai, w, h, dp)
            if (popupOkPos != null) {
                handleErrorPopupOk(popupOkPos) {
                    scheduleNextStep(260L)
                }
                return@captureAiAnalysis
            }
            if (ai?.screen == AiScreenType.COMMENTS_SHEET || isCommentsSheetVisible(freshRoot, h)) {
                BotTelemetry.log("Feuille Commentaires détectée → RETOUR")
                BotTelemetry.statusText = "Commentaires fermés → RETOUR"
                updateOverlayUi()
                performSafeBack(cfg)
                scheduleNextStep(480L)
                return@captureAiAnalysis
            }
            when (currentStep) {
                Step.WAIT_AFREE_LOAD -> stepWaitAfreeLoad(cfg, freshRoot, ai, w, h, dp)
                Step.SHORTS_FEED -> stepShortsFeed(cfg, freshRoot, ai, w, h, dp)
                Step.PROFILE_GRID -> stepProfileGrid(cfg, freshRoot, ai, w, h, dp)
                Step.PROFILE_SHORT_PLAYER -> stepProfileShortPlayer(cfg, freshRoot, ai, w, h, dp)
                Step.VIDEOS_FEED -> stepVideosFeed(cfg, freshRoot, ai, w, h, dp)
                Step.VIDEO_PLAYER -> stepVideoPlayer(cfg, freshRoot, ai, w, h, dp)
            }
        }
    }

    private fun findDialogOkByAccessibility(
        root: AccessibilityNodeInfo?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<Float, Float>? {
        if (root == null) return null
        val rect = Rect()
        val errorPhrases = listOf(
            "unable to", "impossible", "check your connection", "vérifiez votre connexion",
            "connection", "connexion", "try again", "réessayer", "interrupted", "interromp",
            "failed", "échec", "something went wrong", "une erreur", "error", "erreur",
            "timeout", "timed out", "too many", "trop de", "rate limit", "network", "réseau",
            "offline", "hors ligne", "refresh the video", "serveur", "server"
        )
        val okLabels = setOf(
            "ok", "d'accord", "fermer", "close", "compris", "got it",
            "dismiss", "continuer", "continue", "ignorer"
        )

        var hasErrorText = false
        var bestOkCenter: Pair<Float, Float>? = null
        var bestContainerRect: Rect? = null
        val minBtnW = (24f * dp.density).toInt()
        val minBtnH = (20f * dp.density).toInt()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).trim()
            val low = txt.lowercase()

            if (low.isNotEmpty() && rect.centerY() in (h * 0.16f).toInt()..(h * 0.78f).toInt()) {
                if (errorPhrases.any { low.contains(it) }) {
                    hasErrorText = true
                }
            }

            if (low in okLabels &&
                rect.centerY() in (h * 0.30f).toInt()..(h * 0.84f).toInt() &&
                rect.width() in minBtnW..(w * 0.58f).toInt() &&
                rect.height() in minBtnH..(h * 0.16f).toInt()
            ) {
                bestOkCenter = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
            }

            if (rect.width() in (w * 0.50f).toInt()..(w * 0.96f).toInt() &&
                rect.height() in (h * 0.12f).toInt()..(h * 0.52f).toInt() &&
                rect.centerY() in (h * 0.30f).toInt()..(h * 0.72f).toInt() &&
                bestContainerRect == null
            ) {
                bestContainerRect = Rect(rect)
            }

            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }

        if (bestOkCenter != null && (hasErrorText || bestContainerRect != null)) {
            return bestOkCenter
        }
        if (hasErrorText && bestContainerRect != null) {
            return Pair(
                (bestContainerRect.right - bestContainerRect.width() * 0.14f).coerceIn(w * 0.40f, w * 0.90f),
                (bestContainerRect.bottom - bestContainerRect.height() * 0.14f).coerceIn(h * 0.34f, h * 0.78f)
            )
        }
        return null
    }

    private fun detectErrorPopupOkTarget(
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<Float, Float>? {
        return findDialogOkByAccessibility(root, w, h, dp) ?: ai?.popupOkPos
    }

    private fun handleErrorPopupOk(
        okPos: Pair<Float, Float>,
        onResume: () -> Unit
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        while (popupErrorTimestampsMs.isNotEmpty() && now - popupErrorTimestampsMs.first() > 120_000L) {
            popupErrorTimestampsMs.removeFirst()
        }
        if (now - lastPopupCountedAtMs > 2_500L) {
            lastPopupCountedAtMs = now
            samePopupDismissAttempts = 0
            popupErrorTimestampsMs.addLast(now)
        }
        samePopupDismissAttempts++
        val countInWindow = popupErrorTimestampsMs.size
        val extraBackoffMs = if (countInWindow >= 3) {
            BotTelemetry.log("Réseau instable ($countInWindow alertes) → fermeture popup & reprise auto")
            1400L
        } else {
            BotTelemetry.log("Notification erreur ($countInWindow/3) → clic OK & reprise")
            420L
        }
        BotTelemetry.statusText = "Popup ($countInWindow) → OK"
        updateOverlayUi()

        val cfg = BotConfig.load(this)
        if (samePopupDismissAttempts <= 2) {
            performAiTap(okPos.first, okPos.second, 6f, 4f) {
                handler.postDelayed({
                    if (!abortIfOutsideAfree(cfg)) onResume()
                }, extraBackoffMs)
            }
        } else {
            performSafeBack(cfg)
            handler.postDelayed({
                if (!abortIfOutsideAfree(cfg)) onResume()
            }, extraBackoffMs)
        }
    }

    private fun stepWaitAfreeLoad(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        val aiLoaded = ai != null && ai.screen != AiScreenType.LOADING_SPLASH && ai.screen != AiScreenType.UNKNOWN
        val loaded = aiLoaded || isAfreeContentLoaded(root, w, h)
        if (!loaded && startupWaitAttempts < 28) {
            startupWaitAttempts++
            BotTelemetry.statusText = "Chargement d'AFree..."
            updateOverlayUi()
            scheduleNextStep(500L)
            return
        }

        launchGraceUntilMs = 0L
        BotTelemetry.log("AFree prêt ✓ (${ai?.confidenceNote ?: "UI"})")
        val nextMainStep = if (cfg.botMode == 2) Step.VIDEOS_FEED else Step.SHORTS_FEED

        if (cfg.autoTapShorts) {
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                if (cfg.botMode == 2) {
                    if (ai?.screen == AiScreenType.VIDEOS_FEED && ai.activeMainTab == 1) {
                        currentStep = Step.VIDEOS_FEED
                        scheduleNextStep(220L)
                    } else {
                        val aiPos = ai?.videosTabPos
                        tapTab("Vidéos", cfg.videosTabXPercent, cfg.videosTabYPercent, w, h, aiPos)
                        currentStep = Step.VIDEOS_FEED
                        scheduleNextStep(dp.playerLoadDelayMs + 160L)
                    }
                } else {
                    if (ai?.screen == AiScreenType.SHORTS_FEED && ai.activeMainTab == 0) {
                        currentStep = Step.SHORTS_FEED
                        scheduleNextStep(220L)
                    } else {
                        val aiPos = ai?.shortsTabPos
                        tapTab("Shorts", cfg.shortsXPercent, cfg.shortsYPercent, w, h, aiPos)
                        currentStep = Step.SHORTS_FEED
                        scheduleNextStep(dp.playerLoadDelayMs)
                    }
                }
            }, 280L)
        } else {
            currentStep = nextMainStep
            scheduleNextStep(260L)
        }
    }

    private fun confirmLikeAttempt(
        cfg: BotConfig,
        dp: DeviceProfile,
        expectVideoPlayer: Boolean,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        nearTolPx: Int,
        labelPrefix: String,
        verifyWait: Long,
        attempt: Int,
        stabilityCheckPending: Boolean = false,
        requireStabilityCheck: Boolean = false,
        recheckDone: Boolean = false,
        throttleRetries: Int = 0,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        val maxVerifyAttempts = 3
        if (abortIfOutsideAfree(cfg)) return
        val curRoot = currentAfreeRoot(cfg)
        val quickPopupOk = findDialogOkByAccessibility(curRoot, dp.widthPx, dp.heightPx, dp)
        if (quickPopupOk != null) {
            handleErrorPopupOk(quickPopupOk) { onDone(false) }
            return
        }
        if (isCommentsSheetVisible(curRoot, dp.heightPx)) {
            BotTelemetry.log("$labelPrefix : commentaires ouverts par erreur → RETOUR")
            performSafeBack(cfg)
            handler.postDelayed({ onDone(false) }, 320L)
            return
        }
        if (isProfileWallVisible(curRoot)) {
            BotTelemetry.log("$labelPrefix : profil ouvert → annulation essai suivant")
            onDone(false)
            return
        }

        val finishConfirmed = { targetX: Float, targetY: Float ->
            if (requireStabilityCheck && !stabilityCheckPending) {
                BotTelemetry.statusText = "$labelPrefix : vérif maintien..."
                updateOverlayUi()
                handler.postDelayed({
                    confirmLikeAttempt(cfg, dp, expectVideoPlayer, targetX, targetY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, true, requireStabilityCheck, false, 0, onDone)
                }, verifyWait)
            } else {
                popupErrorTimestampsMs.clear()
                val likes = BotTelemetry.likesCount.incrementAndGet()
                BotTelemetry.statusText = "$labelPrefix liké ✓ (#$likes)"
                updateOverlayUi()
                onDone(true)
            }
        }

        if (isLikeNodeAlreadySelected(curRoot, likeX.toInt(), likeY.toInt(), nearTolPx)) {
            finishConfirmed(likeX, likeY)
            return
        }

        // Voie rapide sécurisée : vérifier les pixels orange sans jamais re-cliquer à l'aveugle si l'UI tarde ou si la capture a été bridée
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked && attempt == 1 && !requireStabilityCheck) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX + 10, radiusY + 10) { isOrange, _, captured ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                val rNow = currentAfreeRoot(cfg)
                val popupOk = findDialogOkByAccessibility(rNow, dp.widthPx, dp.heightPx, dp)
                if (popupOk != null) {
                    handleErrorPopupOk(popupOk) { onDone(false) }
                    return@checkHeartOrWhiteHeader
                }
                if (isOrange || isLikeNodeAlreadySelected(rNow, likeX.toInt(), likeY.toInt(), nearTolPx)) {
                    finishConfirmed(likeX, likeY)
                } else if (!captured && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, false, requireStabilityCheck, recheckDone, throttleRetries + 1, onDone)
                    }, 300L)
                } else if (!recheckDone) {
                    // Attendre une 2e lecture silencieuse (+280 ms) SANS appuyer : évite de déliker si le cœur finit de devenir orange
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, false, requireStabilityCheck, true, 0, onDone)
                    }, 280L)
                } else if (captured || screenshotSecureBlocked) {
                    val nextAttempt = attempt + 1
                    BotTelemetry.log("$labelPrefix : cœur encore blanc → essai $nextAttempt/$maxVerifyAttempts")
                    BotTelemetry.statusText = "$labelPrefix : essai $nextAttempt/$maxVerifyAttempts..."
                    updateOverlayUi()
                    performAiTap(likeX, likeY, 4f, 4f) {
                        handler.postDelayed({
                            confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, nextAttempt, false, requireStabilityCheck, false, 0, onDone)
                        }, verifyWait + 120L)
                    }
                } else {
                    onDone(false)
                }
            }
            return
        }

        if (cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            val hint = Triple(likeX, likeY, Pair(radiusX + 12, radiusY + 12))
            captureAiAnalysis(cfg, dp, hintCheck = hint) { freshAi ->
                if (abortIfOutsideAfree(cfg)) return@captureAiAnalysis
                val freshRoot = currentAfreeRoot(cfg) ?: curRoot
                val popupOk = detectErrorPopupOkTarget(freshRoot, freshAi, dp.widthPx, dp.heightPx, dp)
                if (popupOk != null) {
                    handleErrorPopupOk(popupOk) { onDone(false) }
                    return@captureAiAnalysis
                }
                if (freshAi?.screen == AiScreenType.COMMENTS_SHEET || isCommentsSheetVisible(freshRoot, dp.heightPx)) {
                    BotTelemetry.log("$labelPrefix : feuille commentaires → RETOUR")
                    performSafeBack(cfg)
                    handler.postDelayed({ onDone(false) }, 320L)
                    return@captureAiAnalysis
                }
                if (freshAi != null && (freshAi.screen == AiScreenType.PROFILE_WALL || isProfileWallVisible(freshRoot))) {
                    BotTelemetry.log("$labelPrefix : profil ouvert → annulation essai suivant")
                    onDone(false)
                    return@captureAiAnalysis
                }
                if (freshAi == null && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, stabilityCheckPending, requireStabilityCheck, recheckDone, throttleRetries + 1, onDone)
                    }, 320L)
                    return@captureAiAnalysis
                }
                val aiHeart = if (expectVideoPlayer) freshAi?.videoHeartPos else freshAi?.shortHeartPos
                val aiOrange = if (expectVideoPlayer) (freshAi?.videoHeartOrange == true) else (freshAi?.shortHeartOrange == true)
                val safeAiHeart = if (aiHeart != null &&
                    abs(aiHeart.first - likeX) <= dp.widthPx * 0.14f &&
                    abs(aiHeart.second - likeY) <= dp.heightPx * 0.10f
                ) aiHeart else null
                val targetPos = safeAiHeart ?: Pair(likeX, likeY)
                val confirmedOrange = aiOrange || (freshAi?.hintOrange == true) ||
                    isLikeNodeAlreadySelected(freshRoot, targetPos.first.toInt(), targetPos.second.toInt(), nearTolPx)
                if (confirmedOrange) {
                    finishConfirmed(targetPos.first, targetPos.second)
                } else if (!recheckDone) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, targetPos.first, targetPos.second, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, stabilityCheckPending, requireStabilityCheck, true, 0, onDone)
                    }, 280L)
                } else if (attempt < maxVerifyAttempts && (freshAi != null || screenshotSecureBlocked)) {
                    val nextAttempt = attempt + 1
                    val reason = if (stabilityCheckPending) "délike auto détecté" else "cœur encore blanc"
                    BotTelemetry.log("$labelPrefix : $reason → essai $nextAttempt/$maxVerifyAttempts")
                    BotTelemetry.statusText = "$labelPrefix : essai $nextAttempt/$maxVerifyAttempts..."
                    updateOverlayUi()
                    performAiTap(targetPos.first, targetPos.second, 5f, 5f) {
                        handler.postDelayed({
                            confirmLikeAttempt(cfg, dp, expectVideoPlayer, targetPos.first, targetPos.second, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, nextAttempt, false, requireStabilityCheck, false, 0, onDone)
                        }, verifyWait + 120L)
                    }
                } else {
                    BotTelemetry.log("$labelPrefix : non confirmé après $maxVerifyAttempts essais")
                    BotTelemetry.statusText = "$labelPrefix : échec ($maxVerifyAttempts essais)"
                    updateOverlayUi()
                    onDone(false)
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX + 6, radiusY + 6) { isOrange, _, captured ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                val rNow = currentAfreeRoot(cfg)
                val popupOk = findDialogOkByAccessibility(rNow, dp.widthPx, dp.heightPx, dp)
                if (popupOk != null) {
                    handleErrorPopupOk(popupOk) { onDone(false) }
                    return@checkHeartOrWhiteHeader
                }
                if (isOrange || isLikeNodeAlreadySelected(rNow, likeX.toInt(), likeY.toInt(), nearTolPx)) {
                    finishConfirmed(likeX, likeY)
                } else if (!captured && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, stabilityCheckPending, requireStabilityCheck, recheckDone, throttleRetries + 1, onDone)
                    }, 300L)
                } else if (!recheckDone) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, attempt, stabilityCheckPending, requireStabilityCheck, true, 0, onDone)
                    }, 280L)
                } else if (attempt < maxVerifyAttempts && (captured || screenshotSecureBlocked)) {
                    val nextAttempt = attempt + 1
                    val reason = if (stabilityCheckPending) "délike auto détecté" else "cœur encore blanc"
                    BotTelemetry.log("$labelPrefix : $reason → essai $nextAttempt/$maxVerifyAttempts")
                    BotTelemetry.statusText = "$labelPrefix : essai $nextAttempt/$maxVerifyAttempts..."
                    updateOverlayUi()
                    performAiTap(likeX, likeY, 5f, 5f) {
                        handler.postDelayed({
                            confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, nextAttempt, false, requireStabilityCheck, false, 0, onDone)
                        }, verifyWait + 120L)
                    }
                } else {
                    BotTelemetry.log("$labelPrefix : non confirmé après $maxVerifyAttempts essais")
                    BotTelemetry.statusText = "$labelPrefix : échec ($maxVerifyAttempts essais)"
                    updateOverlayUi()
                    onDone(false)
                }
            }
        } else {
            val likes = BotTelemetry.likesCount.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix liké (#$likes)"
            updateOverlayUi()
            onDone(true)
        }
    }

    private fun likeWithVerification(
        cfg: BotConfig,
        dp: DeviceProfile,
        expectVideoPlayer: Boolean,
        root: AccessibilityNodeInfo?,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        nearTolPx: Int,
        preCheckedOrange: Boolean?,
        labelPrefix: String,
        requireStabilityCheck: Boolean = false,
        preCheckRetries: Int = 0,
        onAlreadyLiked: () -> Unit,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        val verifyWait = cfg.postLikeDelayMs.coerceIn(180L, 1500L)

        val doFirstTap = {
            if (!abortIfOutsideAfree(cfg)) {
                performAiTap(likeX, likeY, 5f, 5f) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, dp, expectVideoPlayer, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, 1, false, requireStabilityCheck, false, 0, onDone)
                    }, verifyWait)
                }
            }
        }

        if (cfg.skipAlreadyLiked && isLikeNodeAlreadySelected(root, likeX.toInt(), likeY.toInt(), nearTolPx)) {
            BotTelemetry.skippedAlreadyLiked.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix : déjà liké"
            updateOverlayUi()
            onAlreadyLiked()
            return
        }

        if (cfg.skipAlreadyLiked && preCheckedOrange != null) {
            if (preCheckedOrange) {
                BotTelemetry.skippedAlreadyLiked.incrementAndGet()
                BotTelemetry.statusText = "$labelPrefix : déjà liké"
                updateOverlayUi()
                onAlreadyLiked()
            } else {
                doFirstTap()
            }
            return
        }

        if (cfg.skipAlreadyLiked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX + 6, radiusY + 6) { isOrange, _, captured ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                if (isOrange) {
                    BotTelemetry.skippedAlreadyLiked.incrementAndGet()
                    BotTelemetry.statusText = "$labelPrefix : déjà liké"
                    updateOverlayUi()
                    onAlreadyLiked()
                } else if (!captured && !screenshotSecureBlocked && preCheckRetries < 2) {
                    handler.postDelayed({
                        likeWithVerification(
                            cfg, dp, expectVideoPlayer, currentAfreeRoot(cfg) ?: root,
                            likeX, likeY, radiusX, radiusY, nearTolPx, preCheckedOrange,
                            labelPrefix, requireStabilityCheck, preCheckRetries + 1,
                            onAlreadyLiked, onDone
                        )
                    }, 320L)
                } else if (captured || screenshotSecureBlocked) {
                    doFirstTap()
                } else {
                    // Capture toujours bridée par la ROM → ne pas cliquer à l'aveugle (risque de déliker)
                    BotTelemetry.statusText = "$labelPrefix : attente capture → suivant"
                    updateOverlayUi()
                    onAlreadyLiked()
                }
            }
        } else {
            doFirstTap()
        }
    }

    private fun stepShortsFeed(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        if (ai?.screen == AiScreenType.PROFILE_WALL || isProfileWallVisible(root)) {
            currentStep = Step.PROFILE_GRID
            scheduleNextStep(250L)
            return
        }
        if (ai?.screen == AiScreenType.VIDEOS_FEED && cfg.autoTapShorts) {
            tapTab("Shorts", cfg.shortsXPercent, cfg.shortsYPercent, w, h, ai.shortsTabPos)
            scheduleNextStep(dp.playerLoadDelayMs)
            return
        }
        if (skipProfileOpenForCurrentShort) {
            skipProfileOpenForCurrentShort = false
            BotTelemetry.statusText = "Short déjà traité → suivant"
            updateOverlayUi()
            performScrollNext(w, h, dp) {
                scheduleNextStep(360L)
            }
            return
        }

        val currentHandle = extractShortHandle(root, w, h)
        if (ai?.screen == AiScreenType.LOADING_SPLASH ||
            (ai != null && ai.screen == AiScreenType.UNKNOWN) ||
            (ai == null && !isMainFeedBottomBarVisible(root, h) && currentHandle == null)
        ) {
            if (shortsWaitRetries < 6) {
                shortsWaitRetries++
                BotTelemetry.statusText = "IA analyse Shorts..."
                updateOverlayUi()
                scheduleNextStep(380L)
                return
            }
        }
        shortsWaitRetries = 0

        val accHeartPos = findShortHeartByAccessibility(root, w, h, dp)
        val visualHeartPos = ai?.shortHeartPos
        val validatedHeartPos = when {
            visualHeartPos != null && accHeartPos != null -> {
                val closeToVisual = abs(accHeartPos.first - visualHeartPos.first) <= w * 0.09f &&
                    abs(accHeartPos.second - visualHeartPos.second) <= h * 0.10f
                if (closeToVisual) visualHeartPos else accHeartPos
            }
            visualHeartPos != null -> visualHeartPos
            else -> accHeartPos
        }

        // En mode IA Vision autonome, attendre que l'IA localise vraiment le cœur au lieu de cliquer à l'aveugle (inutile en mode Follow uniquement)
        if (cfg.botMode != 3 && cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ai != null && validatedHeartPos == null) {
            if (unknownScreenRetries < 3) {
                unknownScreenRetries++
                BotTelemetry.statusText = "IA cherche le cœur..."
                updateOverlayUi()
                scheduleNextStep(340L)
                return
            }
        }
        unknownScreenRetries = 0

        val heartPos = validatedHeartPos ?: Pair(w * cfg.likeXPercent / 100f, h * cfg.likeYPercent / 100f)
        val likeX = heartPos.first
        val likeY = heartPos.second
        // Ne jamais jeter ai.shortHeartOrange : si l'IA a déjà vu le cœur orange sur cette frame, on saute immédiatement
        val preOrange: Boolean? = when {
            ai?.shortHeartOrange == true -> true
            ai != null && visualHeartPos != null && !ai.shortHeartOrange && validatedHeartPos == visualHeartPos -> false
            else -> null
        }

        val finishShortAndNext = {
            if (!abortIfOutsideAfree(cfg)) {
                if (cfg.botMode == 1 || cfg.botMode == 3) {
                    val authorFp = ai?.shortAuthorFingerprint
                    val sameAuthorByText = currentHandle != null && visitedProfiles.contains(currentHandle)
                    // Uniquement si aucun @pseudo texte n'est lisible, vérifier si c'est EXACTEMENT le même écran immédiat (anti-scroll raté)
                    val sameAuthorByVision = currentHandle == null && authorFp != null && lastAuthorVisualFp != null &&
                        authorFp.indices.count { abs(authorFp[it] - lastAuthorVisualFp!![it]) <= 8 } >= (authorFp.size * 0.96f).toInt()
                    if (sameAuthorByText || sameAuthorByVision) {
                        BotTelemetry.log("Créateur déjà traité (${currentHandle ?: "doublon immédiat"}) → Short suivant")
                        performScrollNext(w, h, dp) {
                            scheduleNextStep(randomWait(cfg).coerceAtMost(520L))
                        }
                    } else {
                        if (currentHandle != null) {
                            if (visitedProfiles.size > 400) visitedProfiles.clear()
                            visitedProfiles.add(currentHandle)
                        }
                        lastAuthorVisualFp = authorFp
                        profileOpenTapRetried = false
                        BotTelemetry.profilesVisited.incrementAndGet()
                        BotTelemetry.statusText = "Ouverture profil ${currentHandle ?: ""}"
                        updateOverlayUi()
                        profileTileIdx = 0
                        profileVideosDone = 0
                        profileConsecutiveLiked = 0
                        profileGridScrolls = 0
                        profileWaitRetries = 0
                        profilePlayerWaitRetries = 0
                        lastProfileGridFp = null
                        val authorPos = findAuthorHandleCenter(root, w, h)
                            ?: ai?.authorPos
                            ?: Pair(w * cfg.authorXPercent / 100f, h * cfg.authorYPercent / 100f)
                        performAiTap(authorPos.first, authorPos.second, 8f, 5f) {
                            currentStep = Step.PROFILE_GRID
                            scheduleNextStep(dp.playerLoadDelayMs)
                        }
                    }
                } else {
                    performScrollNext(w, h, dp) {
                        scheduleNextStep(randomWait(cfg))
                    }
                }
            }
        }

        // Mode 3 = Bot Follow uniquement : ouvrir directement le profil sans jamais liker le Short
        if (cfg.botMode == 3) {
            finishShortAndNext()
            return
        }

        likeWithVerification(
            cfg = cfg,
            dp = dp,
            expectVideoPlayer = false,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = dp.shortRadiusX,
            radiusY = dp.shortRadiusY,
            nearTolPx = dp.nodeNearTolerancePx,
            preCheckedOrange = preOrange,
            labelPrefix = "Short",
            onAlreadyLiked = { finishShortAndNext() },
            onDone = { _ -> finishShortAndNext() }
        )
    }

    private fun stepProfileGrid(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        if (isMessageScreenVisible(root, h)) {
            BotTelemetry.log("Écran Message ouvert par erreur → RETOUR profil")
            performSafeBack(cfg)
            scheduleNextStep(460L)
            return
        }
        if (ai?.screen == AiScreenType.LOADING_SPLASH) {
            if (profileWaitRetries < 12) {
                profileWaitRetries++
                BotTelemetry.statusText = "Chargement profil..."
                updateOverlayUi()
                scheduleNextStep(450L)
                return
            }
        }
        val isProfile = ai?.screen == AiScreenType.PROFILE_WALL || isProfileWallVisible(root)
        if (!isProfile) {
            if (!profileOpenTapRetried && (ai?.screen == AiScreenType.SHORTS_FEED || isMainFeedBottomBarVisible(root, h))) {
                profileOpenTapRetried = true
                val retryPos = ai?.authorPos ?: Pair(w * cfg.authorXPercent / 100f, h * cfg.authorYPercent / 100f)
                BotTelemetry.log("Clic profil manqué → 2ème essai sur l'auteur")
                performAiTap(retryPos.first, retryPos.second, 6f, 4f) {
                    scheduleNextStep(dp.playerLoadDelayMs + 180L)
                }
                return
            }
            if (profileWaitRetries < 5) {
                profileWaitRetries++
                scheduleNextStep(360L)
                return
            }
            profileOpenTapRetried = false
            BotTelemetry.log("Profil non détecté → Short suivant")
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h, dp) {
                scheduleNextStep(360L)
            }
            return
        }
        profileOpenTapRetried = false
        profileWaitRetries = 0

        if (cfg.botMode == 3) {
            stepFollowProfile(cfg, root, ai, w, h, dp)
            return
        }

        if (isProfileEmpty(root, ai, w, h, dp)) {
            BotTelemetry.log("Profil vide (0 vidéo) → sortie rapide")
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        if (ai != null && ai.profileTiles.isNotEmpty() && profileTileIdx % 6 >= ai.profileTiles.size) {
            BotTelemetry.log("Toutes les tuiles visibles traitées (${ai.profileTiles.size}) → retour")
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        // Vérifier avec l'IA si le scroll du mur profil a réellement avancé (sinon fin de mur)
        if (profileTileIdx >= 6 && profileTileIdx % 6 == 0 && lastProfileGridFp != null && ai?.profileGridFingerprint != null) {
            val gridSame = VisionAiEngine.fingerprintSimilarity(ai.profileGridFingerprint, lastProfileGridFp) >= 0.87f
            if (gridSame) {
                BotTelemetry.log("IA : fin du mur profil atteinte → retour aux Shorts")
                exitProfileToShorts(cfg, w, h, dp)
                return
            }
        }

        val reachedLimit = cfg.maxVideosPerProfile > 0 && profileVideosDone >= cfg.maxVideosPerProfile
        if (reachedLimit || profileConsecutiveLiked >= 2 || profileGridScrolls >= 6) {
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        if (profileTileIdx > 0 && profileTileIdx % 6 == 0) {
            profileGridScrolls++
            lastProfileGridFp = ai?.profileGridFingerprint
            BotTelemetry.statusText = "IA scroll mur profil..."
            updateOverlayUi()
            val tileH = (w / 3f) * 1.55f
            val scrollDist = (tileH * 2f + dp.touchSlopPx).coerceIn(h * 0.30f, h * 0.56f)
            val startX = w * (0.44f + Random.nextFloat() * 0.12f)
            val y1 = (dp.usableBottomPx - 40f * dp.density).coerceIn(h * 0.65f, h * 0.85f)
            val y2 = (y1 - scrollDist).coerceAtLeast(dp.statusBarPx + h * 0.18f)
            performZeroFlingSwipe(startX, y1, startX + (Random.nextFloat() - 0.5f) * 16f, y2, 250L, 120L) {
                scheduleNextStep(260L)
            }
        } else {
            lastProfileGridFp = ai?.profileGridFingerprint
            openCurrentProfileTile(cfg, root, ai, w, h, dp)
        }
    }

    private fun findProfileTilePos(
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        cfg: BotConfig,
        slot: Int,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<Float, Float> {
        // Priorité absolue à l'IA Vision lorsque les tuiles sont repérées visuellement
        if (ai != null && ai.profileTiles.size > slot) {
            return ai.profileTiles[slot]
        }

        val col = slot % 3
        val row = slot / 3
        if (root != null) {
            val rect = Rect()
            val candidates = ArrayList<Rect>()
            var subTabBottom = -1
            val minTileW = (w * 0.24f).toInt()
            val maxTileW = (w * 0.38f).toInt()
            val minTileH = (w * 0.24f).toInt()
            val maxTileH = (h * 0.34f).toInt()
            val minTileTop = maxOf(dp.statusBarPx + (h * 0.28f).toInt(), (h * 0.43f).toInt())

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                nodeBoundsLocal(n, rect)
                val txt = nodeTextAll(n).lowercase()
                if ((txt == "shorts" || txt == "vidéos") && rect.centerY() in (h * 0.24f).toInt()..(h * 0.52f).toInt()) {
                    if (subTabBottom == -1 || rect.bottom > subTabBottom) subTabBottom = rect.bottom
                }
                if (rect.width() in minTileW..maxTileW &&
                    rect.height() in minTileH..maxTileH &&
                    rect.top >= minTileTop &&
                    rect.bottom <= dp.usableBottomPx
                ) {
                    val minDist = (28f * dp.density).toInt()
                    val already = candidates.any {
                        abs(it.centerX() - rect.centerX()) < minDist && abs(it.centerY() - rect.centerY()) < minDist
                    }
                    if (!already) candidates.add(Rect(rect))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            if (candidates.size > slot) {
                val rowBand = (55f * dp.density).toInt().coerceAtLeast(40)
                val sorted = candidates.sortedWith(compareBy<Rect>({ it.top / rowBand }, { it.left }))
                val chosen = sorted[slot]
                return Pair(chosen.centerX().toFloat(), chosen.centerY().toFloat())
            }

            if (subTabBottom > 0) {
                val tileW = w / 3f
                val tileH = tileW * 1.55f
                val tx = tileW * (col + 0.5f)
                val ty = (subTabBottom + (10f * dp.density) + tileH * (row + 0.5f))
                    .coerceIn(h * 0.46f, dp.usableBottomPx - 20f * dp.density)
                return Pair(tx, ty)
            }
        }

        val colsX = floatArrayOf(0.17f, 0.50f, 0.83f)
        val rowsY = floatArrayOf(cfg.profileRow1YPercent / 100f, cfg.profileRow2YPercent / 100f)
        return Pair(w * colsX[col], h * rowsY[row])
    }

    private fun openCurrentProfileTile(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        val slot = profileTileIdx % 6
        val pos = findProfileTilePos(root, ai, cfg, slot, w, h, dp)
        profilePlayerWaitRetries = 0
        if (profileTileIdx == 0) {
            profileFirstTileTappedAtMs = android.os.SystemClock.elapsedRealtime()
        }

        BotTelemetry.statusText = "IA → Vidéo profil #${profileTileIdx + 1}"
        updateOverlayUi()
        performAiTap(pos.first, pos.second, 12f, 16f) {
            currentStep = Step.PROFILE_SHORT_PLAYER
            scheduleNextStep(dp.playerLoadDelayMs + 60L)
        }
    }

    private fun verifyProfileLikeHoldAndExit(
        cfg: BotConfig,
        dp: DeviceProfile,
        hx: Float,
        hy: Float,
        holdRound: Int,
        recoverAttempts: Int,
        throttleRetries: Int = 0,
        onFinished: (stayedOrange: Boolean) -> Unit
    ) {
        if (abortIfOutsideAfree(cfg)) return
        val curRoot = currentAfreeRoot(cfg)
        val quickPopupOk = findDialogOkByAccessibility(curRoot, dp.widthPx, dp.heightPx, dp)
        if (quickPopupOk != null) {
            handleErrorPopupOk(quickPopupOk) { onFinished(false) }
            return
        }
        if (isCommentsSheetVisible(curRoot, dp.heightPx)) {
            performSafeBack(cfg)
            handler.postDelayed({ onFinished(false) }, 320L)
            return
        }
        if (isProfileWallVisible(curRoot)) {
            onFinished(true)
            return
        }

        val rX = dp.shortRadiusX + 12
        val rY = dp.shortRadiusY + 12

        val handleCheckResult = { stillOrange: Boolean, tapX: Float, tapY: Float ->
            if (!abortIfOutsideAfree(cfg)) {
                if (stillOrange) {
                    BotTelemetry.log("Short profil maintenu ✓ → retour grille")
                    onFinished(true)
                } else if (recoverAttempts < 2) {
                    val nextRec = recoverAttempts + 1
                    BotTelemetry.log("Short profil déliké → re-like $nextRec/2")
                    BotTelemetry.statusText = "Re-like Short profil ($nextRec/2)..."
                    updateOverlayUi()
                    performAiTap(tapX, tapY, 4f, 4f) {
                        handler.postDelayed({
                            verifyProfileLikeHoldAndExit(cfg, dp, tapX, tapY, 1, nextRec, 0, onFinished)
                        }, 560L)
                    }
                } else {
                    BotTelemetry.log("Short profil instable après 2 reprises → retour")
                    onFinished(false)
                }
            }
        }

        if (cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            val hint = Triple(hx, hy, Pair(rX, rY))
            captureAiAnalysis(cfg, dp, hintCheck = hint) { freshAi ->
                if (abortIfOutsideAfree(cfg)) return@captureAiAnalysis
                val freshRoot = currentAfreeRoot(cfg) ?: curRoot
                if (freshAi?.screen == AiScreenType.PROFILE_WALL || isProfileWallVisible(freshRoot)) {
                    onFinished(true)
                    return@captureAiAnalysis
                }
                if (freshAi == null && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        verifyProfileLikeHoldAndExit(cfg, dp, hx, hy, holdRound, recoverAttempts, throttleRetries + 1, onFinished)
                    }, 320L)
                    return@captureAiAnalysis
                }
                val aiHeart = freshAi?.shortHeartPos
                val safeAiHeart = if (aiHeart != null &&
                    abs(aiHeart.first - hx) <= dp.widthPx * 0.14f &&
                    abs(aiHeart.second - hy) <= dp.heightPx * 0.12f
                ) aiHeart else null
                val tx = safeAiHeart?.first ?: hx
                val ty = safeAiHeart?.second ?: hy
                val stillOrange = (freshAi?.shortHeartOrange == true) ||
                    (freshAi?.hintOrange == true) ||
                    isLikeNodeAlreadySelected(freshRoot, tx.toInt(), ty.toInt(), dp.nodeNearTolerancePx)
                handleCheckResult(stillOrange, tx, ty)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            checkHeartOrWhiteHeader(hx.toInt(), hy.toInt(), 1, 1, rX, rY) { isOrange, _, captured ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                if (!captured && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        verifyProfileLikeHoldAndExit(cfg, dp, hx, hy, holdRound, recoverAttempts, throttleRetries + 1, onFinished)
                    }, 320L)
                    return@checkHeartOrWhiteHeader
                }
                val stillOrange = isOrange ||
                    isLikeNodeAlreadySelected(currentAfreeRoot(cfg), hx.toInt(), hy.toInt(), dp.nodeNearTolerancePx)
                handleCheckResult(stillOrange, hx, hy)
            }
        } else {
            val nodeOk = isLikeNodeAlreadySelected(curRoot, hx.toInt(), hy.toInt(), dp.nodeNearTolerancePx)
            handleCheckResult(if (screenshotSecureBlocked) true else nodeOk, hx, hy)
        }
    }

    private fun stepProfileShortPlayer(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        if (isMessageScreenVisible(root, h)) {
            BotTelemetry.log("Écran Message détecté → retour direct aux Shorts")
            performSafeBack(cfg)
            handler.postDelayed({
                if (!abortIfOutsideAfree(cfg)) exitProfileToShorts(cfg, w, h, dp)
            }, 440L)
            return
        }
        val isFirstProfileClick = profileTileIdx == 0
        val firstClickElapsedMs = if (isFirstProfileClick && profileFirstTileTappedAtMs > 0L) {
            android.os.SystemClock.elapsedRealtime() - profileFirstTileTappedAtMs
        } else {
            0L
        }

        val stillOnProfile = ai?.screen == AiScreenType.PROFILE_WALL || isProfileWallVisible(root)
        if (stillOnProfile) {
            if (isFirstProfileClick) {
                if (firstClickElapsedMs < 1000L && profilePlayerWaitRetries < 3) {
                    profilePlayerWaitRetries++
                    BotTelemetry.statusText = "Attente 1er Short profil..."
                    updateOverlayUi()
                    scheduleNextStep(330L)
                    return
                }
                BotTelemetry.log("Aucun Short au 1er clic (1 s) → retour direct aux Shorts")
                exitProfileToShorts(cfg, w, h, dp)
                return
            }
            if (profilePlayerWaitRetries < 2) {
                profilePlayerWaitRetries++
                scheduleNextStep(360L)
                return
            }
            BotTelemetry.log("Fin du mur profil → retour aux Shorts")
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        // Laisser l'IA verrouiller exactement le cœur du Short profil (position plus basse sans barre du bas)
        val accHeartPos = findShortHeartByAccessibility(root, w, h, dp, maxYRatio = 0.77f)
        val visualHeartPos = ai?.shortHeartPos
        val validatedHeartPos = when {
            visualHeartPos != null && accHeartPos != null -> {
                val closeToVisual = abs(accHeartPos.first - visualHeartPos.first) <= w * 0.09f &&
                    abs(accHeartPos.second - visualHeartPos.second) <= h * 0.10f
                if (closeToVisual) visualHeartPos else accHeartPos
            }
            visualHeartPos != null -> visualHeartPos
            else -> accHeartPos
        }

        if (isFirstProfileClick && (ai?.screen == AiScreenType.VIDEO_PLAYER || isVideoPlayerVisible(root, h)) && validatedHeartPos == null) {
            BotTelemetry.log("1er clic profil : lecteur vidéo non-Short → retour direct aux Shorts")
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        if (cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ai != null && validatedHeartPos == null) {
            if (isFirstProfileClick) {
                if (firstClickElapsedMs < 1000L && profilePlayerWaitRetries < 3) {
                    profilePlayerWaitRetries++
                    BotTelemetry.statusText = "Attente 1er Short profil..."
                    updateOverlayUi()
                    scheduleNextStep(330L)
                    return
                }
                BotTelemetry.log("Aucun Short détecté au 1er clic (1 s) → retour direct aux Shorts")
                exitProfileToShorts(cfg, w, h, dp)
                return
            }
            if (profilePlayerWaitRetries < 3) {
                profilePlayerWaitRetries++
                BotTelemetry.statusText = "IA repère cœur profil..."
                updateOverlayUi()
                scheduleNextStep(360L)
                return
            }
        }
        profilePlayerWaitRetries = 0

        val fallbackProfileLikeY = (h * (cfg.likeYPercent + 6).coerceAtMost(76) / 100f)
        val heartPos = validatedHeartPos ?: Pair(w * cfg.likeXPercent / 100f, fallbackProfileLikeY)
        val preOrange: Boolean? = when {
            ai?.shortHeartOrange == true -> true
            ai != null && visualHeartPos != null && !ai.shortHeartOrange && validatedHeartPos == visualHeartPos -> false
            else -> null
        }

        val afterProfileShort = {
            if (!abortIfOutsideAfree(cfg)) {
                performSafeBack(cfg)
                profileTileIdx++
                currentStep = Step.PROFILE_GRID
                scheduleNextStep(300L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            dp = dp,
            expectVideoPlayer = false,
            root = root,
            likeX = heartPos.first,
            likeY = heartPos.second,
            radiusX = dp.shortRadiusX + 4,
            radiusY = dp.shortRadiusY + 4,
            nearTolPx = dp.nodeNearTolerancePx,
            preCheckedOrange = preOrange,
            labelPrefix = "Profil",
            onAlreadyLiked = {
                handler.postDelayed({
                    verifyProfileLikeHoldAndExit(cfg, dp, heartPos.first, heartPos.second, 1, 0) { stayed ->
                        if (stayed) {
                            profileConsecutiveLiked++
                        } else {
                            profileConsecutiveLiked = 0
                        }
                        profileVideosDone++
                        afterProfileShort()
                    }
                }, 300L)
            },
            onDone = { likedNow ->
                BotTelemetry.statusText = "Short profil : vérif maintien..."
                updateOverlayUi()
                handler.postDelayed({
                    verifyProfileLikeHoldAndExit(cfg, dp, heartPos.first, heartPos.second, 1, 0) { stayed ->
                        if (likedNow || stayed) profileConsecutiveLiked = 0
                        profileVideosDone++
                        afterProfileShort()
                    }
                }, 580L)
            }
        )
    }

    private fun findProfileFollowStateByAccessibility(
        root: AccessibilityNodeInfo?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<FollowButtonState, Pair<Float, Float>?> {
        if (root == null) return Pair(FollowButtonState.UNKNOWN, null)
        val rect = Rect()
        val minW = (if (dp.isFloatingWindow) 26f else 44f * dp.density).toInt().coerceAtLeast(20)
        val minH = (if (dp.isFloatingWindow) 14f else 22f * dp.density).toInt().coerceAtLeast(12)
        var canFollowPos: Pair<Float, Float>? = null
        var alreadyFollowPos: Pair<Float, Float>? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            if (rect.width() in minW..(w * 0.62f).toInt() &&
                rect.height() in minH..(h * 0.16f).toInt() &&
                rect.centerY() in (h * 0.16f).toInt()..(h * 0.50f).toInt() &&
                rect.centerX() in (w * 0.05f).toInt()..(w * 0.78f).toInt()
            ) {
                val low = nodeTextAll(n).lowercase().trim()
                if (low.isNotEmpty() && low.length <= 28 &&
                    !low.contains("bloquer") && !low.contains("block") &&
                    !low.contains("message") && !low.contains("abonnés") &&
                    !low.contains("abonnements") && !low.contains("followers")
                ) {
                    val isAlready = low == "suivi" || low == "suivie" || low == "suivis" ||
                        low == "following" || low == "abonné" || low == "abonnée" ||
                        low == "abonné(e)" || low == "subscribed" || low == "se désabonner" ||
                        low == "unfollow" || low == "demande envoyée" || low == "requested" ||
                        ((low == "suivre" || low == "follow" || low == "s'abonner") && (n.isSelected || n.isChecked))
                    if (isAlready && alreadyFollowPos == null) {
                        alreadyFollowPos = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                    } else if (!isAlready) {
                        val isFollowBtn = low == "suivre" || low == "follow" || low == "s'abonner" ||
                            low == "follow back" || low == "suivre en retour" ||
                            ((low.startsWith("suivre ") || low.startsWith("follow ")) && !low.contains("abonn"))
                        if (isFollowBtn && canFollowPos == null) {
                            canFollowPos = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                        }
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return when {
            alreadyFollowPos != null -> Pair(FollowButtonState.ALREADY_FOLLOWING, alreadyFollowPos)
            canFollowPos != null -> Pair(FollowButtonState.CAN_FOLLOW, canFollowPos)
            else -> Pair(FollowButtonState.UNKNOWN, null)
        }
    }

    private fun confirmFollowAndExit(
        cfg: BotConfig,
        dp: DeviceProfile,
        w: Int,
        h: Int,
        followX: Float,
        followY: Float,
        attempt: Int = 1,
        recheckDone: Boolean = false,
        throttleRetries: Int = 0
    ) {
        if (abortIfOutsideAfree(cfg)) return
        val curRoot = currentAfreeRoot(cfg)
        val popupOk = findDialogOkByAccessibility(curRoot, w, h, dp)
        if (popupOk != null) {
            handleErrorPopupOk(popupOk) {
                if (!abortIfOutsideAfree(cfg)) exitProfileToShorts(cfg, w, h, dp)
            }
            return
        }
        if (isMessageScreenVisible(curRoot, h)) {
            performSafeBack(cfg)
            handler.postDelayed({
                if (!abortIfOutsideAfree(cfg)) exitProfileToShorts(cfg, w, h, dp)
            }, 340L)
            return
        }

        val accCheck = findProfileFollowStateByAccessibility(curRoot, w, h, dp)
        if (accCheck.first == FollowButtonState.ALREADY_FOLLOWING) {
            popupErrorTimestampsMs.clear()
            val f = BotTelemetry.followsCount.incrementAndGet()
            BotTelemetry.statusText = "Suivi ✓ (#$f)"
            BotTelemetry.log("Profil suivi ✓ (#$f)")
            updateOverlayUi()
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        val rX = (28f * dp.density).toInt().coerceIn(20, 96)
        val rY = (14f * dp.density).toInt().coerceIn(10, 48)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !screenshotSecureBlocked) {
            checkHeartOrWhiteHeader(followX.toInt(), followY.toInt(), 1, 1, rX, rY) { stillOrange, _, captured ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                val rNow = currentAfreeRoot(cfg)
                val pOk = findDialogOkByAccessibility(rNow, w, h, dp)
                if (pOk != null) {
                    handleErrorPopupOk(pOk) {
                        if (!abortIfOutsideAfree(cfg)) exitProfileToShorts(cfg, w, h, dp)
                    }
                    return@checkHeartOrWhiteHeader
                }
                val freshAcc = findProfileFollowStateByAccessibility(rNow, w, h, dp)
                if (freshAcc.first == FollowButtonState.ALREADY_FOLLOWING || (captured && !stillOrange)) {
                    popupErrorTimestampsMs.clear()
                    val f = BotTelemetry.followsCount.incrementAndGet()
                    BotTelemetry.statusText = "Suivi ✓ (#$f)"
                    BotTelemetry.log("Profil suivi ✓ (#$f)")
                    updateOverlayUi()
                    exitProfileToShorts(cfg, w, h, dp)
                } else if (!captured && !screenshotSecureBlocked && throttleRetries < 2) {
                    handler.postDelayed({
                        confirmFollowAndExit(cfg, dp, w, h, followX, followY, attempt, recheckDone, throttleRetries + 1)
                    }, 300L)
                } else if (!recheckDone) {
                    handler.postDelayed({
                        confirmFollowAndExit(cfg, dp, w, h, followX, followY, attempt, true, 0)
                    }, 280L)
                } else if (attempt < 2 && (captured || screenshotSecureBlocked)) {
                    BotTelemetry.log("Bouton Suivre encore actif → 2e appui")
                    BotTelemetry.statusText = "Re-appui Suivre (2/2)..."
                    updateOverlayUi()
                    performAiTap(followX, followY, 6f, 3f) {
                        handler.postDelayed({
                            confirmFollowAndExit(cfg, dp, w, h, followX, followY, attempt + 1, false, 0)
                        }, 360L)
                    }
                } else {
                    BotTelemetry.log("Suivi incertain → profil suivant")
                    exitProfileToShorts(cfg, w, h, dp)
                }
            }
        } else {
            val f = BotTelemetry.followsCount.incrementAndGet()
            BotTelemetry.statusText = "Suivi (#$f)"
            updateOverlayUi()
            exitProfileToShorts(cfg, w, h, dp)
        }
    }

    private fun stepFollowProfile(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        val accState = findProfileFollowStateByAccessibility(root, w, h, dp)
        when (accState.first) {
            FollowButtonState.ALREADY_FOLLOWING -> {
                BotTelemetry.skippedAlreadyLiked.incrementAndGet()
                BotTelemetry.statusText = "Profil déjà suivi → suivant"
                BotTelemetry.log("Déjà suivi → retour")
                updateOverlayUi()
                exitProfileToShorts(cfg, w, h, dp)
                return
            }
            FollowButtonState.CAN_FOLLOW -> {
                val target = accState.second ?: ai?.profileFollowPos ?: Pair(w * 0.38f, h * 0.30f)
                BotTelemetry.statusText = "Clic Suivre..."
                updateOverlayUi()
                performAiTap(target.first, target.second, 8f, 4f) {
                    handler.postDelayed({
                        confirmFollowAndExit(cfg, dp, w, h, target.first, target.second, 1, false, 0)
                    }, 320L)
                }
                return
            }
            FollowButtonState.UNKNOWN -> {
                val visualFollow = ai?.profileFollowPos
                if (visualFollow != null) {
                    BotTelemetry.statusText = "IA → Clic Suivre..."
                    updateOverlayUi()
                    performAiTap(visualFollow.first, visualFollow.second, 8f, 4f) {
                        handler.postDelayed({
                            confirmFollowAndExit(cfg, dp, w, h, visualFollow.first, visualFollow.second, 1, false, 0)
                        }, 320L)
                    }
                } else if (ai != null && !screenshotSecureBlocked) {
                    BotTelemetry.skippedAlreadyLiked.incrementAndGet()
                    BotTelemetry.statusText = "Déjà suivi (bouton gris) → suivant"
                    BotTelemetry.log("Déjà suivi (visuel) → retour")
                    updateOverlayUi()
                    exitProfileToShorts(cfg, w, h, dp)
                } else {
                    BotTelemetry.log("Bouton Suivre introuvable → retour")
                    exitProfileToShorts(cfg, w, h, dp)
                }
            }
        }
    }

    private fun exitProfileToShorts(cfg: BotConfig, w: Int, h: Int, dp: DeviceProfile) {
        if (abortIfOutsideAfree(cfg)) return
        skipProfileOpenForCurrentShort = true
        BotTelemetry.statusText = "Retour aux Shorts..."
        updateOverlayUi()
        performSafeBack(cfg)
        handler.postDelayed({
            if (abortIfOutsideAfree(cfg)) return@postDelayed
            if (isProfileWallVisible(currentAfreeRoot(cfg))) {
                performSafeBack(cfg)
                handler.postDelayed({
                    if (abortIfOutsideAfree(cfg)) return@postDelayed
                    currentStep = Step.SHORTS_FEED
                    performScrollNext(w, h, dp) {
                        skipProfileOpenForCurrentShort = false
                        scheduleNextStep(220L)
                    }
                }, 360L)
            } else {
                currentStep = Step.SHORTS_FEED
                performScrollNext(w, h, dp) {
                    skipProfileOpenForCurrentShort = false
                    scheduleNextStep(220L)
                }
            }
        }, 420L)
    }

    private fun computeOneVideoCardSwipePx(w: Int, h: Int, dp: DeviceProfile): Float {
        val fallbackPitch = ((w * 0.52f) + 60f * dp.density).coerceIn(h * 0.24f, h * 0.36f)
        val pitch = if (measuredVideoCardPitchPx > h * 0.20f) measuredVideoCardPitchPx else fallbackPitch
        return (pitch + dp.touchSlopPx + 4f * dp.density).coerceIn(h * 0.22f, h * 0.48f)
    }

    private fun performSingleVideoCardScroll(w: Int, h: Int, dp: DeviceProfile, onComplete: () -> Unit) {
        val swipePx = computeOneVideoCardSwipePx(w, h, dp)
        val startX = w * (0.40f + Random.nextFloat() * 0.20f)
        val endX = (startX + (Random.nextFloat() - 0.5f) * 24f).coerceIn(w * 0.28f, w * 0.72f)
        val y1 = (dp.usableBottomPx - (72f + Random.nextFloat() * 24f) * dp.density).coerceIn(h * 0.56f, h * 0.76f)
        val y2 = (y1 - swipePx).coerceAtLeast(dp.statusBarPx + 30f * dp.density)
        performZeroFlingSwipe(startX, y1, endX, y2, 170L + Random.nextLong(28L), 90L, onComplete)
    }

    private fun stepVideosFeed(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        if (abortVideoToFeedPending) {
            val onFeed = (isMainFeedBottomBarVisible(root, h) || ai?.screen == AiScreenType.VIDEOS_FEED) &&
                !isProfileWallVisible(root) &&
                ai?.screen != AiScreenType.PROFILE_WALL &&
                ai?.screen != AiScreenType.VIDEO_PLAYER &&
                !isVideoPlayerVisible(root, h)
            if (!onFeed && abortVideoBackAttempts < 4) {
                abortVideoBackAttempts++
                BotTelemetry.log("Sortie boucle lecteur/profil (RETOUR #$abortVideoBackAttempts)")
                BotTelemetry.statusText = "Retour liste Vidéos..."
                updateOverlayUi()
                performSafeBack(cfg)
                scheduleNextStep(340L)
                return
            }
            abortVideoToFeedPending = false
            abortVideoBackAttempts = 0
            if (onFeed) {
                BotTelemetry.log("Liste Vidéos confirmée → carte suivante")
                performSingleVideoCardScroll(w, h, dp) {
                    scheduleNextStep(140L)
                }
                return
            }
        }

        if (isProfileWallVisible(root) || ai?.screen == AiScreenType.PROFILE_WALL) {
            BotTelemetry.log("Sortie d'un profil → retour liste Vidéos")
            abortVideoToFeedPending = true
            abortVideoBackAttempts = 1
            performSafeBack(cfg)
            scheduleNextStep(520L)
            return
        }

        if (ai?.screen == AiScreenType.VIDEO_PLAYER || isVideoPlayerVisible(root, h)) {
            videoWaitRetries = 0
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(220L)
            return
        }

        if (ai?.screen == AiScreenType.SHORTS_FEED && ai.activeMainTab == 0 && cfg.autoTapShorts) {
            BotTelemetry.log("IA : bascule vers l'onglet Vidéos")
            tapTab("Vidéos", cfg.videosTabXPercent, cfg.videosTabYPercent, w, h, ai.videosTabPos)
            scheduleNextStep(dp.playerLoadDelayMs)
            return
        }

        if (ai?.screen == AiScreenType.LOADING_SPLASH) {
            if (videoFeedWaitRetries < 12) {
                videoFeedWaitRetries++
                BotTelemetry.statusText = "Chargement liste Vidéos..."
                updateOverlayUi()
                scheduleNextStep(450L)
                return
            }
        }

        val hasFeedContent = (ai?.screen == AiScreenType.VIDEOS_FEED && (ai.videoCards.isNotEmpty() || ai.videoPlayTargets.isNotEmpty())) ||
            (isMainFeedBottomBarVisible(root, h) && hasVideoFeedCards(root, w, h))
        if (!hasFeedContent && videoFeedWaitRetries < 8) {
            videoFeedWaitRetries++
            BotTelemetry.statusText = "IA analyse liste Vidéos..."
            updateOverlayUi()
            scheduleNextStep(420L)
            return
        }
        videoFeedWaitRetries = 0

        if (ai != null && ai.measuredCardPitchPx > h * 0.20f) {
            measuredVideoCardPitchPx = ai.measuredCardPitchPx
        }
        val target = findTopVideoCardTarget(root, ai, cfg, w, h, dp)
        val sameByText = target.third != null && target.third == lastCompletedCardSig
        val fpSimilarity = VisionAiEngine.fingerprintSimilarity(ai?.topCardFingerprint, lastCompletedCardFp)
        val sameByVision = ai?.topCardFingerprint != null && lastCompletedCardFp != null && fpSimilarity >= 0.85f
        val needAlignClipped = ai != null && ai.isTopCardClipped && ai.videoCards.size >= 2

        if ((sameByText || sameByVision || needAlignClipped) && sameCardScrollRetries < 2) {
            sameCardScrollRetries++
            BotTelemetry.log(if (needAlignClipped) "IA : carte coupée en haut → alignement carte suivante" else "IA : même carte encore en haut → avance 1 bloc")
            BotTelemetry.statusText = "Alignement vidéo suivante..."
            updateOverlayUi()
            val nudgePx = if (currentTopCardBottomPx > dp.statusBarPx + 20) {
                (currentTopCardBottomPx - dp.statusBarPx + dp.touchSlopPx + 8f * dp.density)
                    .coerceIn(h * 0.14f, h * 0.38f)
            } else {
                h * 0.24f
            }
            val startX = w * (0.42f + Random.nextFloat() * 0.16f)
            val y1 = (dp.usableBottomPx - 90f * dp.density).coerceIn(h * 0.54f, h * 0.72f)
            val y2 = (y1 - nudgePx).coerceAtLeast(dp.statusBarPx + 24f * dp.density)
            performZeroFlingSwipe(startX, y1, startX, y2, 220L, 145L) {
                scheduleNextStep(250L)
            }
            return
        }

        // En mode IA Vision, si aucune carte ni bouton Play n'est détecté, attendre ou léger scroll
        if (cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ai != null && ai.videoCards.isEmpty() && ai.videoPlayTargets.isEmpty()) {
            BotTelemetry.log("IA : aucune carte visible → léger scroll")
            performSingleVideoCardScroll(w, h, dp) {
                scheduleNextStep(280L)
            }
            return
        }

        sameCardScrollRetries = 0
        currentVideoSig = target.third
        currentVideoFp = ai?.topCardFingerprint
        BotTelemetry.statusText = "IA → Clic bouton Play ▶..."
        updateOverlayUi()
        videoWaitRetries = 0
        performAiTap(target.first, target.second, 8f, 8f) {
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(dp.playerLoadDelayMs)
        }
    }

    private fun stepVideoPlayer(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        // 1. Sécurité anti-profil : si un profil créateur a été ouvert, sortir proprement jusqu'à la liste Vidéos avant de swiper
        if (isProfileWallVisible(root) || ai?.screen == AiScreenType.PROFILE_WALL) {
            BotTelemetry.log("Profil ouvert depuis lecteur → retour forcé vers liste Vidéos")
            BotTelemetry.statusText = "Sortie profil → liste Vidéos"
            updateOverlayUi()
            abortVideoToFeedPending = true
            abortVideoBackAttempts = 1
            performSafeBack(cfg)
            currentStep = Step.VIDEOS_FEED
            scheduleNextStep(540L)
            return
        }

        // 2. Toujours sur la liste Vidéos : ne pas liker la liste !
        if (ai?.screen == AiScreenType.VIDEOS_FEED || isMainFeedBottomBarVisible(root, h)) {
            if (videoWaitRetries < 1) {
                videoWaitRetries++
                scheduleNextStep(420L)
                return
            }
            BotTelemetry.log("Vidéo non ouverte → passage 1 carte")
            currentStep = Step.VIDEOS_FEED
            performSingleVideoCardScroll(w, h, dp) {
                scheduleNextStep(240L)
            }
            return
        }

        // 3. Attendre l'affichage complet du lecteur vidéo avant de chercher et cliquer la pilule cœur
        val playerOpen = ai?.screen == AiScreenType.VIDEO_PLAYER || isVideoPlayerVisible(root, h)
        if (!playerOpen) {
            if (videoWaitRetries < 4) {
                videoWaitRetries++
                BotTelemetry.statusText = "IA attend lecteur..."
                updateOverlayUi()
                scheduleNextStep(400L)
                return
            }
            BotTelemetry.log("Lecteur non détecté → retour liste Vidéos")
            abortVideoToFeedPending = true
            abortVideoBackAttempts = 1
            performSafeBack(cfg)
            currentStep = Step.VIDEOS_FEED
            scheduleNextStep(520L)
            return
        }

        // En mode IA Vision, attendre que la pilule J'aime soit détectée si pas encore visible
        if (cfg.enableVisionAi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ai?.videoHeartPos == null && videoWaitRetries < 2) {
            videoWaitRetries++
            BotTelemetry.statusText = "IA cherche pilule ♡..."
            updateOverlayUi()
            scheduleNextStep(340L)
            return
        }

        videoWaitRetries = 0
        lastCompletedCardSig = currentVideoSig
        lastCompletedCardFp = currentVideoFp

        val strictBand = findVideoPlayerLikeBand(root, h, dp)
        val visualPill = ai?.videoHeartPos
        val useVisualPill = visualPill != null && (strictBand == null || visualPill.second.toInt() in strictBand.first..strictBand.second)
        val likePos = if (useVisualPill) visualPill!! else findVideoPlayerLikePos(root, cfg, w, h, dp)
        val preOrange = if (useVisualPill) ai!!.videoHeartOrange else null

        val returnAndNextVideo = {
            if (!abortIfOutsideAfree(cfg)) {
                abortVideoToFeedPending = true
                abortVideoBackAttempts = 1
                performSafeBack(cfg)
                currentStep = Step.VIDEOS_FEED
                scheduleNextStep(300L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            dp = dp,
            expectVideoPlayer = true,
            root = root,
            likeX = likePos.first,
            likeY = likePos.second,
            radiusX = dp.videoRadiusX,
            radiusY = dp.videoRadiusY,
            nearTolPx = dp.nodeNearTolerancePx,
            preCheckedOrange = preOrange,
            labelPrefix = "Vidéo",
            onAlreadyLiked = { returnAndNextVideo() },
            onDone = { _ -> returnAndNextVideo() }
        )
    }

    private fun nodeTextAll(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString()?.trim() ?: ""
        val d = n.contentDescription?.toString()?.trim() ?: ""
        val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) n.hintText?.toString()?.trim() ?: "" else ""
        return listOf(t, d, h).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun isAfreeContentLoaded(root: AccessibilityNodeInfo?, w: Int, h: Int): Boolean {
        if (root == null) return false
        if (isMainFeedBottomBarVisible(root, h) ||
            isVideoPlayerVisible(root, h) ||
            isProfileWallVisible(root) ||
            extractShortHandle(root, w, h) != null
        ) {
            return true
        }
        var nonEmptyNodes = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (nodeTextAll(n).isNotEmpty()) {
                nonEmptyNodes++
                if (nonEmptyNodes >= 5) return true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun hasVideoFeedCards(root: AccessibilityNodeInfo?, w: Int, h: Int): Boolean {
        if (root == null) return false
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).lowercase()
            if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                return true
            }
            if (rect.width() >= (w * 0.65f).toInt() &&
                rect.height() in (h * 0.14f).toInt()..(h * 0.38f).toInt() &&
                rect.top in (h * 0.03f).toInt()..(h * 0.65f).toInt()
            ) {
                return true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun extractTopCardMetaText(
        root: AccessibilityNodeInfo?,
        cardBottomHint: Int,
        dp: DeviceProfile
    ): String? {
        if (root == null) return null
        val rect = Rect()
        val bandMin = (cardBottomHint - (16f * dp.density).toInt()).coerceAtLeast(dp.statusBarPx)
        val bandMax = cardBottomHint + (96f * dp.density).toInt()
        val parts = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = nodeTextAll(n)
            if (txt.isNotEmpty() && txt.length <= 90) {
                nodeBoundsLocal(n, rect)
                if (rect.top in bandMin..bandMax && !parts.contains(txt)) {
                    parts.add(txt)
                    if (parts.size >= 3) break
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return if (parts.isEmpty()) null else parts.joinToString(" | ").take(90)
    }

    private fun findTopVideoCardTarget(
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        cfg: BotConfig,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Triple<Float, Float, String?> {
        var metaSig: String? = null
        // Priorité absolue v1.7 : viser exactement le petit bouton Play circulaire (▷) détecté par l'IA
        if (ai != null && ai.videoPlayTargets.isNotEmpty()) {
            val topPlay = ai.videoPlayTargets[0]
            val approxBoxBottom = if (ai.videoCards.isNotEmpty()) {
                ai.videoCards[0].bottom
            } else {
                (topPlay.second + w * 0.24f).toInt()
            }
            currentTopCardBottomPx = approxBoxBottom + (60f * dp.density).toInt()
            metaSig = extractTopCardMetaText(root, approxBoxBottom, dp)
            return Triple(topPlay.first, topPlay.second, metaSig)
        }
        if (ai != null && ai.videoCards.isNotEmpty()) {
            val topCard = ai.videoCards[0]
            currentTopCardBottomPx = topCard.bottom + (60f * dp.density).toInt()
            metaSig = extractTopCardMetaText(root, topCard.bottom, dp)
            val tapX = topCard.centerX().toFloat().coerceIn(w * 0.44f, w * 0.56f)
            val tapY = (topCard.top + topCard.height() * 0.50f).coerceIn(dp.statusBarPx + 24f, h * 0.48f)
            return Triple(tapX, tapY, metaSig)
        }

        if (root != null) {
            val rect = Rect()
            val thumbRects = ArrayList<Rect>()
            val metaList = ArrayList<Pair<Rect, String>>()

            val minW = (w * 0.65f).toInt()
            val minH = (h * 0.13f).toInt()
            val maxH = (h * 0.40f).toInt()
            val minTop = (dp.statusBarPx + 4).coerceAtLeast((h * 0.03f).toInt())
            val maxTop = (h * 0.56f).toInt()
            val minMetaTop = (dp.statusBarPx + (h * 0.14f).toInt()).coerceAtLeast((h * 0.18f).toInt())

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                nodeBoundsLocal(n, rect)
                val txt = nodeTextAll(n)
                val low = txt.lowercase()

                if ((low.contains("mentions j'aime") || low.contains("mention j'aime")) &&
                    rect.top in minMetaTop..(h * 0.85f).toInt()
                ) {
                    val dup = metaList.any { abs(it.first.top - rect.top) < 16 }
                    if (!dup) metaList.add(Pair(Rect(rect), txt.take(60)))
                }

                if (rect.width() >= minW &&
                    rect.height() in minH..maxH &&
                    rect.top in minTop..maxTop &&
                    !txt.startsWith("@")
                ) {
                    val dup = thumbRects.any { abs(it.top - rect.top) < 20 }
                    if (!dup) thumbRects.add(Rect(rect))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            metaList.sortBy { it.first.top }
            thumbRects.sortBy { it.top }

            if (metaList.size >= 2) {
                val pitch = (metaList[1].first.top - metaList[0].first.top).toFloat()
                if (pitch in (h * 0.20f)..(h * 0.46f)) {
                    measuredVideoCardPitchPx = pitch
                }
            } else if (thumbRects.size >= 2) {
                val pitch = (thumbRects[1].top - thumbRects[0].top).toFloat()
                if (pitch in (h * 0.20f)..(h * 0.46f)) {
                    measuredVideoCardPitchPx = pitch
                }
            }

            if (metaList.isNotEmpty()) {
                currentTopCardBottomPx = metaList[0].first.bottom + (8f * dp.density).toInt()
                metaSig = metaList[0].second
            } else if (thumbRects.isNotEmpty()) {
                currentTopCardBottomPx = thumbRects[0].bottom + (64f * dp.density).toInt()
            }

            val topThumb = thumbRects.firstOrNull()
            val topMeta = metaList.firstOrNull()
            if (topThumb != null) {
                val tapX = topThumb.centerX().toFloat().coerceIn(w * 0.28f, w * 0.72f)
                val offsetInsideThumb = minOf(topThumb.height() * 0.36f, h * 0.09f)
                val tapY = (topThumb.top + offsetInsideThumb).coerceIn(dp.statusBarPx + 24f, h * 0.48f)
                return Triple(tapX, tapY, metaSig)
            }
            if (topMeta != null) {
                val tapX = w * 0.50f
                val tapY = (topMeta.first.top - (w * 0.24f)).coerceIn(dp.statusBarPx + 24f, h * 0.65f)
                return Triple(tapX, tapY, topMeta.second)
            }
        }

        return Triple(w * cfg.videoCardXPercent / 100f, h * cfg.videoCardYPercent / 100f, metaSig)
    }

    private fun isVideoPlayerVisible(root: AccessibilityNodeInfo?, h: Int): Boolean {
        if (root == null) return false
        if (isMainFeedBottomBarVisible(root, h)) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = nodeTextAll(n).lowercase()
            if (txt.contains("ajouter un commentaire") ||
                txt.contains("commentaire public") ||
                txt.contains("mentions j'aime") ||
                txt.contains("mention j'aime")
            ) {
                return true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun findVideoPlayerLikeBand(
        root: AccessibilityNodeInfo?,
        h: Int,
        dp: DeviceProfile
    ): Pair<Int, Int>? {
        if (root == null) return null
        val rect = Rect()
        var likesTextBottom = -1
        var commentTop = -1
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).lowercase()
            if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                if (rect.bottom > likesTextBottom) likesTextBottom = rect.bottom
            }
            if (txt.contains("ajouter un commentaire") ||
                txt.contains("commentaire public") ||
                (txt.contains("commentaire") && rect.centerY() > h * 0.45f)
            ) {
                if (commentTop == -1 || rect.top < commentTop) commentTop = rect.top
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        if (likesTextBottom <= 0) return null
        val bandMin = (likesTextBottom - (6f * dp.density).toInt()).coerceAtLeast((h * 0.34f).toInt())
        val bandMax = if (commentTop > likesTextBottom + 12) {
            (commentTop + (4f * dp.density).toInt()).coerceAtMost(likesTextBottom + (76f * dp.density).toInt())
        } else {
            likesTextBottom + (64f * dp.density).toInt()
        }
        return if (bandMax > bandMin + 10) Pair(bandMin, bandMax) else null
    }

    private fun findVideoPlayerLikePos(
        root: AccessibilityNodeInfo?,
        cfg: BotConfig,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<Float, Float> {
        if (root != null) {
            val rect = Rect()
            var likesTextBottom = -1
            var commentTop = -1
            val pills = ArrayList<Rect>()
            val minPillW = (18f * dp.density).toInt()
            val minPillH = (14f * dp.density).toInt()

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                nodeBoundsLocal(n, rect)
                val txt = nodeTextAll(n).lowercase()
                if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                    if (rect.bottom > likesTextBottom) likesTextBottom = rect.bottom
                }
                if (txt.contains("ajouter un commentaire") ||
                    txt.contains("commentaire public") ||
                    (txt.contains("commentaire") && rect.centerY() > h * 0.45f)
                ) {
                    if (commentTop == -1 || rect.top < commentTop) commentTop = rect.top
                }
                if (n.isClickable &&
                    rect.width() in minPillW..(w * 0.42f).toInt() &&
                    rect.height() in minPillH..(h * 0.11f).toInt() &&
                    rect.centerX() in (w * 0.15f).toInt()..(w * 0.55f).toInt() &&
                    rect.centerY() in (h * 0.34f).toInt()..(h * 0.68f).toInt()
                ) {
                    pills.add(Rect(rect))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            if (likesTextBottom > 0) {
                val bandMinY = likesTextBottom - 8
                val bandMaxY = if (commentTop > likesTextBottom + 14) commentTop + 6 else likesTextBottom + (64f * dp.density).toInt()
                val pill = pills
                    .filter { it.centerY() in bandMinY..bandMaxY }
                    .minByOrNull { abs(it.centerX() - (w * cfg.videoLikeXPercent / 100f)) }
                if (pill != null) {
                    return Pair(pill.centerX().toFloat(), pill.centerY().toFloat())
                }
                val midY = if (commentTop > likesTextBottom + 14) {
                    ((likesTextBottom + minOf(commentTop, likesTextBottom + (68f * dp.density).toInt())) / 2f)
                } else {
                    (likesTextBottom + 28f * dp.density)
                }
                return Pair(w * cfg.videoLikeXPercent / 100f, midY)
            }
        }
        return Pair(w * cfg.videoLikeXPercent / 100f, h * cfg.videoLikeYPercent / 100f)
    }

    private fun isCommentsSheetVisible(root: AccessibilityNodeInfo?, h: Int): Boolean {
        if (root == null) return false
        if (isMainFeedBottomBarVisible(root, h)) return false
        val rect = Rect()
        var hasCommentsHeader = false
        var hasWriteComment = false
        var hasVideoLikesMeta = false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).lowercase()
            if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                hasVideoLikesMeta = true
            }
            if (txt.contains("écrire un commentaire") ||
                txt.contains("soyez le premier à laisser un commentaire") ||
                txt.contains("write a comment")
            ) {
                hasWriteComment = true
            }
            if ((txt == "commentaires" || txt == "comments") && rect.centerY() in (h * 0.10f).toInt()..(h * 0.56f).toInt()) {
                hasCommentsHeader = true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        if (hasWriteComment) return true
        return hasCommentsHeader && !hasVideoLikesMeta
    }

    private fun isMessageScreenVisible(root: AccessibilityNodeInfo?, h: Int): Boolean {
        if (root == null) return false
        val rect = Rect()
        var hasMessageHeader = false
        var hasChatInput = false
        var hasProfileMarkers = false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).lowercase().trim()
            if (txt == "abonnés" || txt == "abonnements" || txt.contains("bloquer l'utilisateur")) {
                hasProfileMarkers = true
            }
            if ((txt == "message" || txt == "messages" || txt == "nouveau message") &&
                rect.centerY() in 0..(h * 0.18f).toInt()
            ) {
                hasMessageHeader = true
            }
            if (txt.contains("envoyer un message") || txt.contains("écrire un message") ||
                txt.contains("write a message") || txt.contains("taper un message")
            ) {
                hasChatInput = true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return !hasProfileMarkers && (hasChatInput || hasMessageHeader)
    }

    private fun performSafeBack(cfg: BotConfig, onDone: (() -> Unit)? = null) {
        if (!activeWindowIsFloating && focusedIsAfree) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            onDone?.invoke()
            return
        }
        val winTarget = resolveAfreeWindow(cfg)
        val root = winTarget?.root ?: activeAfreeRoot
        val w = if (winTarget != null && winTarget.bounds.width() > 0) winTarget.bounds.width() else activeWindowRect.width()
        val h = if (winTarget != null && winTarget.bounds.height() > 0) winTarget.bounds.height() else activeWindowRect.height()

        if (winTarget != null && !winTarget.isFloating && winTarget.focusedIsAfree) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            onDone?.invoke()
            return
        }

        if (root != null && w > 0 && h > 0) {
            val rect = Rect()
            var backNode: AccessibilityNodeInfo? = null
            var topLeftTarget: Pair<Float, Float>? = null
            var topRightTarget: Pair<Float, Float>? = null
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                nodeBoundsLocal(n, rect)
                if (rect.width() in 10..(w * 0.25f).toInt() &&
                    rect.height() in 10..(h * 0.16f).toInt() &&
                    rect.centerY() in (h * 0.01f).toInt()..(h * 0.14f).toInt()
                ) {
                    val txt = nodeTextAll(n).lowercase()
                    if (txt.contains("retour") || txt.contains("back") || txt.contains("fermer") ||
                        txt.contains("close") || txt.contains("navigate up") || txt == "←" || txt == "✕" || txt == "x"
                    ) {
                        backNode = n
                        break
                    }
                    if (n.isClickable) {
                        if (rect.centerX() <= (w * 0.22f).toInt() && topLeftTarget == null) {
                            topLeftTarget = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                        } else if (rect.centerX() >= (w * 0.78f).toInt() && topRightTarget == null) {
                            topRightTarget = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                        }
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
            if (backNode != null) {
                nodeBoundsLocal(backNode, rect)
                if (backNode.isClickable && backNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    onDone?.invoke()
                    return
                }
                performAiTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 3f, 3f) {
                    onDone?.invoke()
                }
                return
            }
            val chosen = if (currentStep == Step.VIDEO_PLAYER || currentStep == Step.VIDEOS_FEED) {
                topRightTarget ?: topLeftTarget
            } else {
                topLeftTarget ?: topRightTarget
            }
            if (chosen != null) {
                performAiTap(chosen.first, chosen.second, 3f, 3f) {
                    onDone?.invoke()
                }
                return
            }
        }

        if (w > 0 && h > 0) {
            val fx = if (currentStep == Step.VIDEO_PLAYER || currentStep == Step.VIDEOS_FEED) w * 0.94f else w * 0.065f
            val fy = h * 0.055f
            performAiTap(fx, fy, 3f, 3f) {
                onDone?.invoke()
            }
        } else {
            onDone?.invoke()
        }
    }

    private fun findShortHeartByAccessibility(
        root: AccessibilityNodeInfo?,
        w: Int,
        h: Int,
        dp: DeviceProfile,
        maxYRatio: Float = 0.69f
    ): Pair<Float, Float>? {
        if (root == null) return null
        val rect = Rect()
        var commentNodeTop = -1
        val heartCandidates = ArrayList<Pair<Rect, Boolean>>() // rect, explicitLikeLabel
        val minW = (if (dp.isFloatingWindow) 10f else 16f * dp.density).toInt().coerceAtLeast(8)
        val minH = (if (dp.isFloatingWindow) 10f else 16f * dp.density).toInt().coerceAtLeast(8)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            val txt = nodeTextAll(n).lowercase()
            if (rect.centerX() >= (w * 0.84f).toInt() && rect.centerY() in (h * 0.48f).toInt()..(h * 0.86f).toInt()) {
                if (txt.contains("comment")) {
                    if (commentNodeTop == -1 || rect.top < commentNodeTop) commentNodeTop = rect.top
                } else if (n.isClickable &&
                    rect.width() in minW..(w * 0.18f).toInt() &&
                    rect.height() in minH..(h * 0.12f).toInt() &&
                    rect.centerY() in (h * 0.50f).toInt()..(h * maxYRatio).toInt() &&
                    !txt.contains("partager") && !txt.contains("share") &&
                    !txt.contains("signaler") && !txt.contains("report") &&
                    !txt.contains("mute") && !txt.contains("audio")
                ) {
                    val isExplicit = txt.contains("like") || txt.contains("j'aime") ||
                        txt.contains("aimer") || txt.contains("heart") || txt.contains("cœur")
                    heartCandidates.add(Pair(Rect(rect), isExplicit))
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        val filtered = heartCandidates.filter {
            commentNodeTop <= 0 || it.first.centerY() < commentNodeTop - (10f * dp.density).toInt()
        }
        val explicit = filtered.firstOrNull { it.second }
        if (explicit != null) {
            return Pair(explicit.first.centerX().toFloat(), explicit.first.centerY().toFloat())
        }
        val topMost = filtered.minByOrNull { it.first.centerY() }?.first
        return topMost?.let { Pair(it.centerX().toFloat(), it.centerY().toFloat()) }
    }

    private fun extractShortFallbackKey(root: AccessibilityNodeInfo?, w: Int, h: Int): String? {
        if (root == null) return null
        val rect = Rect()
        val parts = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = nodeTextAll(n).trim()
            if (txt.length in 3..50) {
                nodeBoundsLocal(n, rect)
                if (rect.centerY() in (h * 0.64f).toInt()..(h * 0.86f).toInt() && rect.centerX() < w * 0.78f) {
                    if (!parts.contains(txt)) parts.add(txt)
                    if (parts.size >= 2) break
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return if (parts.isEmpty()) null else parts.joinToString("|")
    }

    private fun isProfileEmpty(
        root: AccessibilityNodeInfo?,
        ai: AiScreenAnalysis?,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Boolean {
        if (root != null) {
            val rect = Rect()
            var hasTileNode = false
            val minTileW = (w * 0.24f).toInt()
            val maxTileW = (w * 0.38f).toInt()
            val minTileH = (w * 0.24f).toInt()
            val maxTileH = (h * 0.34f).toInt()
            val minTileTop = maxOf(dp.statusBarPx + (h * 0.28f).toInt(), (h * 0.41f).toInt())
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                val txt = nodeTextAll(n).lowercase()
                if (txt.contains("aucun short") ||
                    txt.contains("aucune vidéo") ||
                    txt.contains("aucune publication") ||
                    txt.contains("no short") ||
                    txt.contains("no video") ||
                    txt.contains("pas encore")
                ) {
                    return true
                }
                nodeBoundsLocal(n, rect)
                if (rect.width() in minTileW..maxTileW &&
                    rect.height() in minTileH..maxTileH &&
                    rect.top >= minTileTop &&
                    rect.bottom <= dp.usableBottomPx
                ) {
                    hasTileNode = true
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }
            if (ai?.screen == AiScreenType.PROFILE_WALL && ai.profileTiles.isEmpty() && !hasTileNode) {
                return true
            }
        } else if (ai?.screen == AiScreenType.PROFILE_WALL && ai.profileTiles.isEmpty()) {
            return true
        }
        return false
    }

    private fun isUiActionWord(low: String): Boolean {
        return low == "suivre" || low == "suivi" || low == "follow" || low == "following" ||
            low == "abonnés" || low == "abonnements" || low == "abonné" || low == "message" ||
            low == "shorts" || low == "vidéos" || low == "chaînes" || low == "j'aime" ||
            low == "like" || low == "partager" || low == "share" || low == "signaler" ||
            low == "commentaire" || low == "commentaires" || low == "audio" || low == "son" ||
            low == "original" || low == "voir" || low == "plus" || low == "more" ||
            low.all { it.isDigit() || it == '.' || it == ',' || it == 'k' || it == 'm' }
    }

    private fun extractShortHandle(root: AccessibilityNodeInfo?, w: Int, h: Int): String? {
        if (root == null) return null
        val rect = Rect()
        var fallbackAt: String? = null
        var fallbackName: String? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
            if (txt.isEmpty()) {
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                continue
            }
            nodeBoundsLocal(n, rect)
            if (txt.startsWith("@") && txt.length in 3..40 && !txt.contains(" ")) {
                if (rect.centerY() > h * 0.50f && rect.centerX() < w * 0.78f) {
                    return txt
                }
                if (fallbackAt == null) fallbackAt = txt
            } else if (fallbackName == null &&
                txt.length in 3..28 &&
                !txt.contains(" ") &&
                rect.centerY() in (h * 0.72f).toInt()..(h * 0.87f).toInt() &&
                rect.centerX() in (w * 0.05f).toInt()..(w * 0.72f).toInt() &&
                !isUiActionWord(txt.lowercase())
            ) {
                fallbackName = "@$txt"
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return fallbackAt ?: fallbackName
    }

    private fun findAuthorHandleCenter(root: AccessibilityNodeInfo?, w: Int, h: Int): Pair<Float, Float>? {
        if (root == null) return null
        val rect = Rect()
        var fallbackAt: Pair<Float, Float>? = null
        var fallbackName: Pair<Float, Float>? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
            if (txt.isEmpty()) {
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
                continue
            }
            nodeBoundsLocal(n, rect)
            if (rect.width() > 0 && rect.height() > 0) {
                val center = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                if (txt.startsWith("@") && txt.length in 3..40 && !txt.contains(" ")) {
                    if (rect.centerY() > h * 0.50f && rect.centerX() < w * 0.78f) {
                        return center
                    }
                    if (fallbackAt == null) fallbackAt = center
                } else if (fallbackName == null &&
                    txt.length in 3..28 &&
                    !txt.contains(" ") &&
                    rect.centerY() in (h * 0.72f).toInt()..(h * 0.87f).toInt() &&
                    rect.centerX() in (w * 0.05f).toInt()..(w * 0.72f).toInt() &&
                    !isUiActionWord(txt.lowercase())
                ) {
                    fallbackName = center
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return fallbackAt ?: fallbackName
    }

    private fun isProfileWallVisible(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = nodeTextAll(n).lowercase()
            if (txt == "abonnés" ||
                txt == "abonnements" ||
                txt.contains("bloquer l'utilisateur")
            ) {
                return true
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun isMainFeedBottomBarVisible(root: AccessibilityNodeInfo?, h: Int): Boolean {
        if (root == null) return false
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = nodeTextAll(n).lowercase()
            if (txt == "chaînes" || txt == "vidéos" || txt == "shorts") {
                nodeBoundsLocal(n, rect)
                if (rect.centerY() > h * 0.78f) {
                    return true
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun randomWait(cfg: BotConfig): Long {
        val lo = cfg.minWaitMs.coerceAtLeast(100L)
        val hi = cfg.maxWaitMs.coerceAtLeast(lo)
        return if (hi <= lo) lo else Random.nextLong(lo, hi + 1)
    }

    private fun isLikeNodeAlreadySelected(
        root: AccessibilityNodeInfo?,
        targetX: Int,
        targetY: Int,
        nearTolPx: Int
    ): Boolean {
        if (root == null) return false
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            nodeBoundsLocal(n, rect)
            // Strict button-sized check only — ignores large container ViewGroups
            val isButtonSized = rect.width() in 12..320 && rect.height() in 12..260
            val nearTarget = isButtonSized &&
                (rect.contains(targetX, targetY) ||
                    (abs(rect.centerX() - targetX) < nearTolPx && abs(rect.centerY() - targetY) < nearTolPx))
            if (nearTarget) {
                val desc = (n.contentDescription?.toString() ?: "").lowercase()
                val txt = (n.text?.toString() ?: "").lowercase()
                if (n.isSelected || n.isChecked ||
                    desc.contains("unlike") || desc.contains("liked") ||
                    desc.contains("déjà aimé") || txt.contains("déjà aimé")
                ) {
                    return true
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun checkHeartOrWhiteHeader(
        cx: Int,
        cy: Int,
        screenW: Int,
        screenH: Int,
        radiusX: Int = 24,
        radiusY: Int = 26,
        throttleRetriesLeft: Int = 3,
        callback: (isOrange: Boolean, isWhiteHeader: Boolean, captured: Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(false, false, false)
            return
        }
        val elapsed = System.currentTimeMillis() - lastScreenshotAtMs
        if (elapsed in 0 until minScreenshotIntervalMs) {
            handler.postDelayed({
                checkHeartOrWhiteHeader(cx, cy, screenW, screenH, radiusX, radiusY, throttleRetriesLeft, callback)
            }, minScreenshotIntervalMs - elapsed)
            return
        }
        val offX = if (activeWindowRect.width() > 0) activeWindowRect.left else 0
        val offY = if (activeWindowRect.height() > 0) activeWindowRect.top else 0
        lastScreenshotAtMs = System.currentTimeMillis()
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var isOrange = false
                        var isWhiteHeader = false
                        var capturedOk = false
                        var softBmp: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            if (hw != null) {
                                softBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                            if (softBmp != null) {
                                capturedOk = true
                                screenshotSecureBlocked = false
                                if (screenW > 10 && screenH > 10) {
                                    val p1 = softBmp.getPixel((offX + (screenW * 0.20f).toInt()).coerceIn(0, softBmp.width - 1), (offY + (screenH * 0.14f).toInt()).coerceIn(0, softBmp.height - 1))
                                    val p2 = softBmp.getPixel((offX + (screenW * 0.80f).toInt()).coerceIn(0, softBmp.width - 1), (offY + (screenH * 0.14f).toInt()).coerceIn(0, softBmp.height - 1))
                                    isWhiteHeader = Color.red(p1) > 240 && Color.green(p1) > 240 && Color.blue(p1) > 240 &&
                                        Color.red(p2) > 240 && Color.green(p2) > 240 && Color.blue(p2) > 240
                                }

                                val absCx = offX + cx
                                val absCy = offY + cy
                                // Orange AFree saturé (exclut rouge STOP et tons peau)
                                var orangeHits = 0
                                val minOrangeHits = if (activeWindowIsFloating) 4 else 8
                                val startX = (absCx - radiusX).coerceAtLeast(0)
                                val endX = (absCx + radiusX).coerceAtMost(softBmp.width - 1)
                                val startY = (absCy - radiusY).coerceAtLeast(0)
                                val endY = (absCy + radiusY).coerceAtMost(softBmp.height - 1)
                                var y = startY
                                while (y <= endY) {
                                    var x = startX
                                    while (x <= endX) {
                                        if (VisionAiEngine.isAfreeOrange(softBmp.getPixel(x, y))) {
                                            orangeHits++
                                            if (orangeHits >= minOrangeHits) {
                                                isOrange = true
                                                break
                                            }
                                        }
                                        x += 2
                                    }
                                    if (isOrange) break
                                    y += 2
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            try {
                                screenshot.hardwareBuffer.close()
                            } catch (_: Exception) {
                            }
                            softBmp?.recycle()
                        }
                        handler.post { callback(isOrange, isWhiteHeader, capturedOk) }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && throttleRetriesLeft > 0) {
                            minScreenshotIntervalMs = (minScreenshotIntervalMs + 110L).coerceAtMost(520L)
                            val waitMs = minScreenshotIntervalMs.coerceAtLeast(240L)
                            handler.postDelayed({
                                checkHeartOrWhiteHeader(cx, cy, screenW, screenH, radiusX, radiusY, throttleRetriesLeft - 1, callback)
                            }, waitMs)
                        } else {
                            if (errorCode != ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                                screenshotSecureBlocked = true
                            }
                            handler.post { callback(false, false, false) }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            callback(false, false, false)
        }
    }

    private fun tapTab(
        label: String,
        fallbackX: Int,
        fallbackY: Int,
        w: Int,
        h: Int,
        aiTabPos: Pair<Float, Float>? = null
    ) {
        if (aiTabPos != null) {
            performAiTap(aiTabPos.first, aiTabPos.second, 12f, 5f) {}
            return
        }
        val root = currentAfreeRoot()
        if (root != null) {
            val rect = Rect()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                val txt = nodeTextAll(node)
                if (txt.equals(label, ignoreCase = true)) {
                    nodeBoundsLocal(node, rect)
                    if (rect.width() > 0 && rect.height() > 0 && rect.centerY() > h * 0.78f) {
                        performAiTap(rect.centerX().toFloat(), rect.centerY().toFloat(), 10f, 4f) {}
                        return
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
            }
        }
        performAiTap(w * fallbackX / 100f, h * fallbackY / 100f, 8f, 4f) {}
    }

    private fun tryAccessibilityClickAt(cx: Float, cy: Float): Boolean {
        val root = activeAfreeRoot ?: return false
        val winW = activeWindowRect.width().coerceAtLeast(180)
        val winH = activeWindowRect.height().coerceAtLeast(200)
        val rect = Rect()
        val tx = cx.toInt()
        val ty = cy.toInt()
        var bestNode: AccessibilityNodeInfo? = null
        var bestArea = Int.MAX_VALUE
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isClickable) {
                nodeBoundsLocal(n, rect)
                val wOk = rect.width() in 10..(winW * 0.45f).toInt()
                val hOk = rect.height() in 10..(winH * 0.30f).toInt()
                if (wOk && hOk && rect.contains(tx, ty)) {
                    val area = rect.width() * rect.height()
                    if (area < bestArea) {
                        bestArea = area
                        bestNode = n
                    }
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return bestNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun performAiTap(
        cx: Float,
        cy: Float,
        jitterX: Float,
        jitterY: Float,
        allowRetry: Boolean = true,
        onComplete: () -> Unit
    ) {
        val hasWin = activeWindowRect.width() > 0 && activeWindowRect.height() > 0
        val offX = if (hasWin) activeWindowRect.left.toFloat() else 0f
        val offY = if (hasWin) activeWindowRect.top.toFloat() else 0f
        val jScale = if (activeWindowIsFloating) 0.45f else 1f
        val dx = (Random.nextFloat() * 2f - 1f) * jitterX * jScale
        val dy = (Random.nextFloat() * 2f - 1f) * jitterY * jScale
        var tx = (offX + cx + dx).coerceAtLeast(4f)
        var ty = (offY + cy + dy).coerceAtLeast(4f)
        if (activeWindowIsFloating && hasWin) {
            val minX = (activeWindowRect.left + 6f)
            val maxX = (activeWindowRect.right - 6f).coerceAtLeast(minX + 2f)
            val minY = (activeWindowRect.top + 26f)
            val maxY = (activeWindowRect.bottom - 12f).coerceAtLeast(minY + 2f)
            tx = tx.coerceIn(minX, maxX)
            ty = ty.coerceIn(minY, maxY)
        }
        val dur = if (activeWindowIsFloating) 54L + Random.nextLong(18L) else 32L + Random.nextLong(16L)
        val path = Path().apply { moveTo(tx, ty) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onComplete()
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (activeWindowIsFloating && tryAccessibilityClickAt(cx, cy)) {
                    onComplete()
                } else if (activeWindowIsFloating && allowRetry) {
                    handler.postDelayed({
                        performAiTap(cx, cy, jitterX * 0.5f, jitterY * 0.5f, false, onComplete)
                    }, 70L)
                } else {
                    onComplete()
                }
            }
        }, handler)
        if (!dispatched) {
            if (activeWindowIsFloating) tryAccessibilityClickAt(cx, cy)
            onComplete()
        }
    }

    private fun performScrollNext(w: Int, h: Int, dp: DeviceProfile, onComplete: () -> Unit) {
        val offX = if (activeWindowRect.width() > 0) activeWindowRect.left.toFloat() else 0f
        val offY = if (activeWindowRect.height() > 0) activeWindowRect.top.toFloat() else 0f
        val startX = w * (0.38f + Random.nextFloat() * 0.24f)
        val endX = (startX + (Random.nextFloat() - 0.5f) * 32f).coerceIn(w * 0.28f, w * 0.72f)
        val rawY1 = (dp.usableBottomPx - (72f + Random.nextFloat() * 34f) * dp.density).coerceIn(h * 0.62f, h * 0.82f)
        val rawY2 = (dp.statusBarPx + h * (0.16f + Random.nextFloat() * 0.05f)).coerceIn(h * 0.18f, h * 0.32f)
        val y1 = if (activeWindowIsFloating) rawY1.coerceIn(h * 0.56f, (h - 24f).coerceAtLeast(h * 0.58f)) else rawY1
        val y2 = if (activeWindowIsFloating) rawY2.coerceIn(36f.coerceAtMost(h * 0.35f), h * 0.36f) else rawY2
        val midX = (startX + endX) * 0.5f + (Random.nextFloat() - 0.5f) * 26f
        val midY = (y1 + y2) * 0.5f
        val path = Path().apply {
            moveTo(offX + startX, offY + y1)
            quadTo(offX + midX, offY + midY, offX + endX, offY + y2)
        }
        val dur = 110L + Random.nextLong(28L)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
            .build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onComplete()
            override fun onCancelled(gestureDescription: GestureDescription?) = onComplete()
        }, handler)
        if (!dispatched) onComplete()
    }

    private fun performZeroFlingSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        dragDurationMs: Long,
        holdDurationMs: Long,
        onComplete: () -> Unit
    ) {
        val hasWin = activeWindowRect.width() > 0 && activeWindowRect.height() > 0
        val offX = if (hasWin) activeWindowRect.left.toFloat() else 0f
        val offY = if (hasWin) activeWindowRect.top.toFloat() else 0f
        val minY = if (activeWindowIsFloating && hasWin) activeWindowRect.top + 32f else 4f
        val maxY = if (activeWindowIsFloating && hasWin) (activeWindowRect.bottom - 20f).coerceAtLeast(minY + 10f) else Float.MAX_VALUE
        val sx1 = offX + x1
        val sy1 = (offY + y1).coerceIn(minY, maxY)
        val sx2 = offX + x2
        val sy2 = (offY + y2).coerceIn(minY, maxY)
        val midX = (sx1 + sx2) * 0.5f + (Random.nextFloat() - 0.5f) * 18f
        val midY = (sy1 + sy2) * 0.5f
        val dragPath = Path().apply {
            moveTo(sx1, sy1)
            quadTo(midX, midY, sx2, sy2)
        }
        val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDurationMs, true)
        val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()
        val dispatched = dispatchGesture(dragGesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                try {
                    val holdPath = Path().apply {
                        moveTo(sx2, sy2)
                        lineTo(sx2, (sy2 - 2f).coerceAtLeast(1f))
                    }
                    val holdStroke = dragStroke.continueStroke(holdPath, 0L, holdDurationMs, false)
                    val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                    val holdDispatched = dispatchGesture(holdGesture, object : GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription?) = onComplete()
                        override fun onCancelled(g: GestureDescription?) = onComplete()
                    }, handler)
                    if (!holdDispatched) onComplete()
                } catch (_: Exception) {
                    onComplete()
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) = onComplete()
        }, handler)
        if (!dispatched) onComplete()
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val dp = DeviceProfile.detect(this)
        return Pair(dp.widthPx, dp.heightPx)
    }

    private fun showFloatingOverlay() {
        if (overlayView != null) return
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = 20
                y = 110
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16, 8, 16, 8)
                setBackgroundColor(0xCC091513.toInt())
            }

            val label = TextView(this).apply {
                text = "00:00 · 0❤️ 0⏭"
                setTextColor(0xFFF4F4F5.toInt())
                textSize = 11f
                setPadding(0, 0, 12, 0)
            }

            val btn = Button(this).apply {
                text = "GO"
                textSize = 11f
                minHeight = 0
                minimumHeight = 0
                minWidth = 0
                minimumWidth = 0
                setBackgroundColor(0xFF10B981.toInt())
                setTextColor(0xFF06281E.toInt())
                setPadding(18, 8, 18, 8)
                setOnClickListener {
                    if (BotTelemetry.botRunning || BotTelemetry.botAutoPaused) stopTask("Arrêt flottant") else startTask()
                }
            }

            var downX = 0f
            var downY = 0f
            var origX = 0
            var origY = 0
            box.setOnTouchListener { _, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY
                        origX = params.x; origY = params.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = origX - (ev.rawX - downX).toInt()
                        params.y = origY + (ev.rawY - downY).toInt()
                        try { wm.updateViewLayout(box, params) } catch (_: Exception) {}
                        true
                    }
                    else -> false
                }
            }

            box.addView(label)
            box.addView(btn)
            wm.addView(box, params)
            overlayView = box
            overlayLabel = label
            overlayBtn = btn
            overlayParams = params
        } catch (e: Exception) {
            BotTelemetry.log("Overlay non affiché : ${e.message}")
        }
    }

    private fun updateOverlayUi() {
        handler.post {
            val vpnTag = if (BotTelemetry.vpnRunning) "VPN" else "NO-VPN"
            val modeFlags = buildString {
                if (activeWindowIsFloating) append(" FLOT")
                if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) append(" PAY")
            }
            val stateTag = when {
                BotTelemetry.botRunning -> " [$lastAiShortTag$modeFlags]"
                BotTelemetry.botAutoPaused -> " [PAUSE$modeFlags]"
                else -> ""
            }
            val activeTimeStr = BotTelemetry.formatActiveDuration()
            val metricDisplay = if (activeBotMode == 3) {
                "${BotTelemetry.followsCount.get()}➕ ${BotTelemetry.skippedAlreadyLiked.get()}⏭"
            } else {
                "${BotTelemetry.likesCount.get()}❤️ ${BotTelemetry.skippedAlreadyLiked.get()}⏭"
            }
            overlayLabel?.text =
                "$activeTimeStr · $metricDisplay $vpnTag$stateTag"
            when {
                BotTelemetry.botRunning -> {
                    overlayBtn?.text = "STOP"
                    overlayBtn?.setBackgroundColor(0xFFEF4444.toInt())
                    overlayBtn?.setTextColor(0xFFFFFFFF.toInt())
                }
                BotTelemetry.botAutoPaused -> {
                    overlayBtn?.text = "PAUSE"
                    overlayBtn?.setBackgroundColor(0xFFF59E0B.toInt())
                    overlayBtn?.setTextColor(0xFF1C1917.toInt())
                }
                else -> {
                    overlayBtn?.text = "GO"
                    overlayBtn?.setBackgroundColor(0xFF10B981.toInt())
                    overlayBtn?.setTextColor(0xFF06281E.toInt())
                }
            }
        }
    }

    private fun removeFloatingOverlay() {
        val view = overlayView ?: return
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            wm.removeView(view)
        } catch (_: Exception) {
        }
        overlayView = null
    }
}
