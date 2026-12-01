package com.fort.afreemax

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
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
        SHORTS_FEED,
        PROFILE_GRID,
        PROFILE_SHORT_PLAYER,
        VIDEOS_FEED,
        VIDEO_PLAYER
    }

    private val handler = Handler(Looper.getMainLooper())
    private var overlayView: LinearLayout? = null
    private var overlayLabel: TextView? = null
    private var overlayBtn: Button? = null
    private var stepScheduled = false

    private var currentStep = Step.SHORTS_FEED
    private val visitedProfiles = LinkedHashSet<String>()
    private var profileTileIdx = 0
    private var profileVideosDone = 0
    private var profileConsecutiveLiked = 0
    private var profileGridScrolls = 0
    private var profileWaitRetries = 0
    private var launchGraceUntilMs = 0L
    private var outsideAfreeCount = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        BotTelemetry.log("AfreeMax connecté")
        showFloatingOverlay()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!BotTelemetry.botRunning || event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val evPkg = event.packageName?.toString() ?: return
            if (evPkg == "com.android.systemui" || evPkg.contains("permission", ignoreCase = true)) return
            val cfg = BotConfig.load(this)
            if (System.currentTimeMillis() > launchGraceUntilMs && !isTargetAfreePackage(evPkg, cfg)) {
                stopTask("Pause auto : sorti d'AFree")
            }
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

    private fun abortIfOutsideAfree(cfg: BotConfig): Boolean {
        if (!BotTelemetry.botRunning) return true
        val pkg = rootInActiveWindow?.packageName?.toString() ?: ""
        if (!isTargetAfreePackage(pkg, cfg)) {
            if (System.currentTimeMillis() > launchGraceUntilMs) {
                stopTask("Pause auto : hors d'AFree")
            }
            return true
        }
        return false
    }

    fun startTask(launchApp: Boolean = true) {
        val cfg = BotConfig.load(this)
        if (BotTelemetry.botRunning) return
        BotTelemetry.botRunning = true
        profileTileIdx = 0
        profileVideosDone = 0
        profileConsecutiveLiked = 0
        profileGridScrolls = 0
        profileWaitRetries = 0
        outsideAfreeCount = 0
        launchGraceUntilMs = System.currentTimeMillis() + 4500L
        currentStep = if (cfg.botMode == 2) Step.VIDEOS_FEED else Step.SHORTS_FEED

        val modeName = when (cfg.botMode) {
            1 -> "Shorts + Profil"
            2 -> "Onglet Vidéos"
            else -> "Shorts rapide"
        }
        BotTelemetry.log("Démarré ($modeName) — cible ${cfg.targetPackage}")
        updateOverlayUi()

        val currentPkg = rootInActiveWindow?.packageName?.toString() ?: ""
        val alreadyInsideAfree = isTargetAfreePackage(currentPkg, cfg)
        if (alreadyInsideAfree) {
            launchGraceUntilMs = 0L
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

        val startDelay = if (alreadyInsideAfree) 350L else 1500L
        handler.postDelayed({
            if (!BotTelemetry.botRunning) return@postDelayed
            if (cfg.autoTapShorts) {
                val nowPkg = rootInActiveWindow?.packageName?.toString() ?: ""
                if (isTargetAfreePackage(nowPkg, cfg)) {
                    launchGraceUntilMs = 0L
                    if (cfg.botMode == 2) {
                        tapTab("Vidéos", cfg.videosTabXPercent, cfg.videosTabYPercent)
                    } else {
                        tapTab("Shorts", cfg.shortsXPercent, cfg.shortsYPercent)
                    }
                    scheduleNextStep(900L)
                } else {
                    scheduleNextStep(800L)
                }
            } else {
                scheduleNextStep(350L)
            }
        }, startDelay)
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
        if (!BotTelemetry.botRunning && BotTelemetry.statusText == reason) return
        BotTelemetry.botRunning = false
        BotTelemetry.statusText = reason
        stepScheduled = false
        handler.removeCallbacksAndMessages(null)
        BotTelemetry.log("Bot en pause/arrêt : $reason")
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

    private fun runSingleStep() {
        if (!BotTelemetry.botRunning) return
        val cfg = BotConfig.load(this)

        if (cfg.sessionLimit > 0 && BotTelemetry.likesCount.get() >= cfg.sessionLimit) {
            stopTask("Limite de ${cfg.sessionLimit} likes atteinte")
            return
        }

        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: ""
        if (!isTargetAfreePackage(pkg, cfg)) {
            if (System.currentTimeMillis() < launchGraceUntilMs) {
                BotTelemetry.statusText = "Ouverture d'AFree..."
                updateOverlayUi()
                scheduleNextStep(700L)
                return
            }
            outsideAfreeCount++
            if (outsideAfreeCount >= 2 || (pkg.isNotEmpty() && pkg != "com.android.systemui")) {
                stopTask("Pause auto : hors d'AFree")
                return
            }
            scheduleNextStep(500L)
            return
        }

        outsideAfreeCount = 0
        launchGraceUntilMs = 0L

        val (w, h) = getScreenSize()
        when (currentStep) {
            Step.SHORTS_FEED -> stepShortsFeed(cfg, root, w, h)
            Step.PROFILE_GRID -> stepProfileGrid(cfg, root, w, h)
            Step.PROFILE_SHORT_PLAYER -> stepProfileShortPlayer(cfg, root, w, h)
            Step.VIDEOS_FEED -> stepVideosFeed(cfg, w, h)
            Step.VIDEO_PLAYER -> stepVideoPlayer(cfg, root, w, h)
        }
    }

    private fun confirmLikeAttempt(
        cfg: BotConfig,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        labelPrefix: String,
        verifyWait: Long,
        attempt: Int,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        if (abortIfOutsideAfree(cfg)) return
        val curRoot = rootInActiveWindow
        if (isLikeNodeAlreadySelected(curRoot, likeX.toInt(), likeY.toInt())) {
            val likes = BotTelemetry.likesCount.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix liké ✓ (#$likes)"
            updateOverlayUi()
            handler.postDelayed({ onDone(true) }, 180L)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX, radiusY) { isOrange, _ ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                if (isOrange) {
                    val likes = BotTelemetry.likesCount.incrementAndGet()
                    BotTelemetry.statusText = "$labelPrefix liké ✓ (#$likes)"
                    updateOverlayUi()
                    handler.postDelayed({ onDone(true) }, 180L)
                } else if (attempt == 1) {
                    BotTelemetry.log("$labelPrefix : non validé → 2e appui")
                    BotTelemetry.statusText = "$labelPrefix : 2e appui..."
                    updateOverlayUi()
                    performTap(likeX, likeY) {
                        handler.postDelayed({
                            confirmLikeAttempt(cfg, likeX, likeY, radiusX, radiusY, labelPrefix, verifyWait, 2, onDone)
                        }, verifyWait)
                    }
                } else {
                    BotTelemetry.log("$labelPrefix : non confirmé après 2 appuis")
                    BotTelemetry.statusText = "$labelPrefix : non confirmé"
                    updateOverlayUi()
                    handler.postDelayed({ onDone(false) }, 180L)
                }
            }
        } else {
            val likes = BotTelemetry.likesCount.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix liké (#$likes)"
            updateOverlayUi()
            handler.postDelayed({ onDone(true) }, 180L)
        }
    }

    private fun likeWithVerification(
        cfg: BotConfig,
        root: AccessibilityNodeInfo?,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        labelPrefix: String,
        onAlreadyLiked: () -> Unit,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        val verifyWait = cfg.postLikeDelayMs.coerceIn(380L, 1200L)

        val doFirstTap = {
            if (!abortIfOutsideAfree(cfg)) {
                performTap(likeX, likeY) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, likeX, likeY, radiusX, radiusY, labelPrefix, verifyWait, 1, onDone)
                    }, verifyWait)
                }
            }
        }

        if (cfg.skipAlreadyLiked && isLikeNodeAlreadySelected(root, likeX.toInt(), likeY.toInt())) {
            BotTelemetry.skippedAlreadyLiked.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix : déjà liké"
            updateOverlayUi()
            onAlreadyLiked()
            return
        }

        if (cfg.skipAlreadyLiked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX, radiusY) { isOrange, _ ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                if (isOrange) {
                    BotTelemetry.skippedAlreadyLiked.incrementAndGet()
                    BotTelemetry.statusText = "$labelPrefix : déjà liké"
                    updateOverlayUi()
                    onAlreadyLiked()
                } else {
                    doFirstTap()
                }
            }
        } else {
            doFirstTap()
        }
    }

    private fun stepShortsFeed(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        val likeX = w * cfg.likeXPercent / 100f
        val likeY = h * cfg.likeYPercent / 100f
        val currentHandle = extractShortHandle(root, w, h)

        val finishShortAndNext = {
            if (!abortIfOutsideAfree(cfg)) {
                if (cfg.botMode == 1) {
                    if (currentHandle != null && visitedProfiles.contains(currentHandle)) {
                        BotTelemetry.log("Profil déjà visité ($currentHandle) → suivant")
                        performScrollNext(w, h) {
                            scheduleNextStep(randomWait(cfg).coerceAtMost(950L))
                        }
                    } else {
                        if (currentHandle != null) {
                            if (visitedProfiles.size > 400) visitedProfiles.clear()
                            visitedProfiles.add(currentHandle)
                        }
                        BotTelemetry.profilesVisited.incrementAndGet()
                        BotTelemetry.statusText = "Ouverture profil ${currentHandle ?: ""}"
                        updateOverlayUi()
                        profileTileIdx = 0
                        profileVideosDone = 0
                        profileConsecutiveLiked = 0
                        profileGridScrolls = 0
                        profileWaitRetries = 0
                        val authorPos = findAuthorHandleCenter(root, w, h)
                            ?: Pair(w * cfg.authorXPercent / 100f, h * cfg.authorYPercent / 100f)
                        performTap(authorPos.first, authorPos.second) {
                            currentStep = Step.PROFILE_GRID
                            scheduleNextStep(1100L)
                        }
                    }
                } else {
                    performScrollNext(w, h) {
                        val cap = (2750L - cfg.postLikeDelayMs - 260L).coerceAtLeast(350L)
                        scheduleNextStep(randomWait(cfg).coerceAtMost(cap))
                    }
                }
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = 24,
            radiusY = 26,
            labelPrefix = "Short",
            onAlreadyLiked = { finishShortAndNext() },
            onDone = { _ -> finishShortAndNext() }
        )
    }

    private fun stepProfileGrid(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        if (!isProfileWallVisible(root)) {
            if (profileWaitRetries < 1) {
                profileWaitRetries++
                scheduleNextStep(750L)
                return
            }
            BotTelemetry.log("Profil non ouvert → Short suivant")
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h) {
                scheduleNextStep(650L)
            }
            return
        }
        profileWaitRetries = 0

        val reachedLimit = cfg.maxVideosPerProfile > 0 && profileVideosDone >= cfg.maxVideosPerProfile
        if (reachedLimit || profileConsecutiveLiked >= 2 || profileGridScrolls >= 6) {
            exitProfileToShorts(cfg, w, h)
            return
        }

        if (profileTileIdx > 0 && profileTileIdx % 6 == 0) {
            profileGridScrolls++
            BotTelemetry.statusText = "Scroll mur profil..."
            updateOverlayUi()
            performCustomSwipe(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.34f, 400L) {
                openCurrentProfileTile(cfg, w, h)
            }
        } else {
            openCurrentProfileTile(cfg, w, h)
        }
    }

    private fun openCurrentProfileTile(cfg: BotConfig, w: Int, h: Int) {
        val slot = profileTileIdx % 6
        val col = slot % 3
        val row = slot / 3
        val colsX = floatArrayOf(0.18f, 0.50f, 0.82f)
        val rowsY = floatArrayOf(cfg.profileRow1YPercent / 100f, cfg.profileRow2YPercent / 100f)
        val tx = w * colsX[col]
        val ty = h * rowsY[row]

        BotTelemetry.statusText = "Vidéo profil #${profileTileIdx + 1}"
        updateOverlayUi()
        performTap(tx, ty) {
            currentStep = Step.PROFILE_SHORT_PLAYER
            scheduleNextStep(950L)
        }
    }

    private fun stepProfileShortPlayer(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        if (isProfileWallVisible(root)) {
            BotTelemetry.log("Fin du mur profil → retour aux Shorts")
            exitProfileToShorts(cfg, w, h)
            return
        }

        val likeX = w * cfg.likeXPercent / 100f
        val likeY = h * cfg.likeYPercent / 100f

        val afterProfileShort = {
            if (!abortIfOutsideAfree(cfg)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                profileTileIdx++
                currentStep = Step.PROFILE_GRID
                scheduleNextStep(800L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = 24,
            radiusY = 26,
            labelPrefix = "Profil",
            onAlreadyLiked = {
                profileConsecutiveLiked++
                profileVideosDone++
                afterProfileShort()
            },
            onDone = { likedNow ->
                if (likedNow) profileConsecutiveLiked = 0
                profileVideosDone++
                afterProfileShort()
            }
        )
    }

    private fun exitProfileToShorts(cfg: BotConfig, w: Int, h: Int) {
        if (abortIfOutsideAfree(cfg)) return
        BotTelemetry.statusText = "Retour aux Shorts..."
        updateOverlayUi()
        performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({
            if (abortIfOutsideAfree(cfg)) return@postDelayed
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h) {
                scheduleNextStep(700L)
            }
        }, 850L)
    }

    private fun stepVideosFeed(cfg: BotConfig, w: Int, h: Int) {
        BotTelemetry.statusText = "Ouverture vidéo..."
        updateOverlayUi()
        performTap(w * cfg.videoCardXPercent / 100f, h * cfg.videoCardYPercent / 100f) {
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(1000L)
        }
    }

    private fun stepVideoPlayer(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        if (isMainFeedBottomBarVisible(root, h)) {
            BotTelemetry.log("Carte vidéo non ouverte → défilement")
            currentStep = Step.VIDEOS_FEED
            performCustomSwipe(w * 0.50f, h * 0.64f, w * 0.50f, h * 0.33f, 420L) {
                scheduleNextStep(650L)
            }
            return
        }

        val likeX = w * cfg.videoLikeXPercent / 100f
        val likeY = h * cfg.videoLikeYPercent / 100f

        val returnAndNextVideo = {
            if (!abortIfOutsideAfree(cfg)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                currentStep = Step.VIDEOS_FEED
                handler.postDelayed({
                    if (abortIfOutsideAfree(cfg)) return@postDelayed
                    performCustomSwipe(w * 0.50f, h * 0.64f, w * 0.50f, h * 0.33f, 420L) {
                        scheduleNextStep(700L)
                    }
                }, 700L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = 42,
            radiusY = 58,
            labelPrefix = "Vidéo",
            onAlreadyLiked = { returnAndNextVideo() },
            onDone = { _ -> returnAndNextVideo() }
        )
    }

    private fun extractShortHandle(root: AccessibilityNodeInfo?, w: Int, h: Int): String? {
        if (root == null) return null
        val rect = Rect()
        var fallback: String? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = n.text?.toString()?.trim() ?: ""
            if (txt.startsWith("@") && txt.length in 3..40 && !txt.contains(" ")) {
                n.getBoundsInScreen(rect)
                if (rect.centerY() > h * 0.50f && rect.centerX() < w * 0.78f) {
                    return txt
                }
                if (fallback == null) fallback = txt
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return fallback
    }

    private fun findAuthorHandleCenter(root: AccessibilityNodeInfo?, w: Int, h: Int): Pair<Float, Float>? {
        if (root == null) return null
        val rect = Rect()
        var fallback: Pair<Float, Float>? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = n.text?.toString()?.trim() ?: ""
            if (txt.startsWith("@") && txt.length in 3..40 && !txt.contains(" ")) {
                n.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    val center = Pair(rect.centerX().toFloat(), rect.centerY().toFloat())
                    if (rect.centerY() > h * 0.50f && rect.centerX() < w * 0.78f) {
                        return center
                    }
                    if (fallback == null) fallback = center
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return fallback
    }

    private fun isProfileWallVisible(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = (n.text?.toString() ?: "").trim()
            if (txt.equals("Abonnés", ignoreCase = true) ||
                txt.equals("Abonnements", ignoreCase = true) ||
                txt.equals("Bloquer l'utilisateur", ignoreCase = true)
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
            val txt = (n.text?.toString() ?: "").trim()
            if (txt.equals("Chaînes", ignoreCase = true) || txt.equals("Vidéos", ignoreCase = true)) {
                n.getBoundsInScreen(rect)
                if (rect.centerY() > h * 0.80f) {
                    return true
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return false
    }

    private fun randomWait(cfg: BotConfig): Long {
        val lo = cfg.minWaitMs.coerceAtLeast(250L)
        val hi = cfg.maxWaitMs.coerceAtLeast(lo)
        return if (hi <= lo) lo else Random.nextLong(lo, hi + 1)
    }

    private fun isLikeNodeAlreadySelected(root: AccessibilityNodeInfo?, targetX: Int, targetY: Int): Boolean {
        if (root == null) return false
        val rect = Rect()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            n.getBoundsInScreen(rect)
            // Strict button-sized check only — ignores large container ViewGroups
            val isButtonSized = rect.width() in 12..260 && rect.height() in 12..220
            val nearTarget = isButtonSized &&
                (rect.contains(targetX, targetY) ||
                    (abs(rect.centerX() - targetX) < 85 && abs(rect.centerY() - targetY) < 85))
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
        callback: (isOrange: Boolean, isWhiteHeader: Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(false, false)
            return
        }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        var isOrange = false
                        var isWhiteHeader = false
                        var softBmp: Bitmap? = null
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(screenshot.hardwareBuffer, screenshot.colorSpace)
                            if (hw != null) {
                                softBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                                hw.recycle()
                            }
                            if (softBmp != null) {
                                if (screenW > 10 && screenH > 10) {
                                    val p1 = softBmp.getPixel((screenW * 0.20f).toInt().coerceIn(0, softBmp.width - 1), (screenH * 0.14f).toInt().coerceIn(0, softBmp.height - 1))
                                    val p2 = softBmp.getPixel((screenW * 0.80f).toInt().coerceIn(0, softBmp.width - 1), (screenH * 0.14f).toInt().coerceIn(0, softBmp.height - 1))
                                    isWhiteHeader = Color.red(p1) > 240 && Color.green(p1) > 240 && Color.blue(p1) > 240 &&
                                        Color.red(p2) > 240 && Color.green(p2) > 240 && Color.blue(p2) > 240
                                }

                                // Vivid saturated AFree orange detection (eliminates false skin/warm-background skips)
                                var orangeHits = 0
                                val startX = (cx - radiusX).coerceAtLeast(0)
                                val endX = (cx + radiusX).coerceAtMost(softBmp.width - 1)
                                val startY = (cy - radiusY).coerceAtLeast(0)
                                val endY = (cy + radiusY).coerceAtMost(softBmp.height - 1)
                                var y = startY
                                while (y <= endY) {
                                    var x = startX
                                    while (x <= endX) {
                                        val px = softBmp.getPixel(x, y)
                                        val r = Color.red(px)
                                        val g = Color.green(px)
                                        val b = Color.blue(px)
                                        if (r >= 205 && g in 55..175 && b <= 65 && (r - b) >= 135 && (r - g) >= 35) {
                                            orangeHits++
                                            if (orangeHits >= 10) {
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
                        handler.post { callback(isOrange, isWhiteHeader) }
                    }

                    override fun onFailure(errorCode: Int) {
                        handler.post { callback(false, false) }
                    }
                }
            )
        } catch (_: Exception) {
            callback(false, false)
        }
    }

    private fun tapTab(label: String, fallbackX: Int, fallbackY: Int) {
        val root = rootInActiveWindow
        val matches = root?.findAccessibilityNodeInfosByText(label)
        if (!matches.isNullOrEmpty()) {
            for (node in matches) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.centerY() > getScreenSize().second * 0.78) {
                    performTap(rect.centerX().toFloat(), rect.centerY().toFloat()) {}
                    return
                }
            }
        }
        val (w, h) = getScreenSize()
        performTap(w * fallbackX / 100f, h * fallbackY / 100f) {}
    }

    private fun performTap(x: Float, y: Float, onComplete: () -> Unit) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 55L))
            .build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onComplete()
            override fun onCancelled(gestureDescription: GestureDescription?) = onComplete()
        }, handler)
        if (!dispatched) onComplete()
    }

    private fun performScrollNext(w: Int, h: Int, onComplete: () -> Unit) {
        performCustomSwipe(w * 0.48f, h * 0.78f, w * 0.48f, h * 0.24f, 230L, onComplete)
    }

    private fun performCustomSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        onComplete: () -> Unit
    ) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) = onComplete()
            override fun onCancelled(gestureDescription: GestureDescription?) = onComplete()
        }, handler)
        if (!dispatched) onComplete()
    }

    private fun getScreenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return Pair(dm.widthPixels, dm.heightPixels)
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
                x = 24
                y = 260
            }

            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16, 8, 16, 8)
                setBackgroundColor(0xCC091513.toInt())
            }

            val label = TextView(this).apply {
                text = "0❤️ 0⏭"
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
                    if (BotTelemetry.botRunning) stopTask("Arrêt flottant") else startTask()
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
        } catch (e: Exception) {
            BotTelemetry.log("Overlay non affiché : ${e.message}")
        }
    }

    private fun updateOverlayUi() {
        handler.post {
            val vpnTag = if (BotTelemetry.vpnRunning) "VPN" else "NO-VPN"
            overlayLabel?.text =
                "${BotTelemetry.likesCount.get()}❤️  ${BotTelemetry.skippedAlreadyLiked.get()}⏭  [$vpnTag]"
            overlayBtn?.text = if (BotTelemetry.botRunning) "STOP" else "GO"
            overlayBtn?.setBackgroundColor(
                if (BotTelemetry.botRunning) 0xFFEF4444.toInt() else 0xFF10B981.toInt()
            )
            overlayBtn?.setTextColor(
                if (BotTelemetry.botRunning) 0xFFFFFFFF.toInt() else 0xFF06281E.toInt()
            )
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
