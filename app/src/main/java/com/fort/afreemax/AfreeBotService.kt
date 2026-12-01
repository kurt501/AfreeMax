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
        WAIT_AFREE_LOAD,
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

    private var currentStep = Step.WAIT_AFREE_LOAD
    private val visitedProfiles = LinkedHashSet<String>()
    private var profileTileIdx = 0
    private var profileVideosDone = 0
    private var profileConsecutiveLiked = 0
    private var profileGridScrolls = 0
    private var profileWaitRetries = 0
    private var profilePlayerWaitRetries = 0
    private var videoWaitRetries = 0
    private var videoFeedWaitRetries = 0
    private var shortsWaitRetries = 0
    private var startupWaitAttempts = 0
    private var sameCardScrollRetries = 0
    private var measuredVideoCardPitchPx = 0f
    private var currentTopCardBottomPx = 0
    private var lastCompletedCardSig: String? = null
    private var currentVideoSig: String? = null
    private var lastScreenshotAtMs = 0L
    private var launchGraceUntilMs = 0L
    private var outsideAfreeCount = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val dp = DeviceProfile.detect(this)
        BotTelemetry.log("AfreeMax v1.4 connecté · ${dp.summaryLabel()}")
        showFloatingOverlay()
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
        if (!BotTelemetry.botRunning || event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val evPkg = event.packageName?.toString() ?: return
            if (isTransientSystemPackage(evPkg)) return
            val cfg = BotConfig.load(this)
            if (System.currentTimeMillis() > launchGraceUntilMs && !isTargetAfreePackage(evPkg, cfg)) {
                handler.postDelayed({
                    if (!BotTelemetry.botRunning) return@postDelayed
                    val activePkg = rootInActiveWindow?.packageName?.toString() ?: ""
                    if (System.currentTimeMillis() > launchGraceUntilMs && !isTargetAfreePackage(activePkg, cfg)) {
                        stopTask("Pause auto : sorti d'AFree")
                    }
                }, 320L)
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
        profilePlayerWaitRetries = 0
        videoWaitRetries = 0
        videoFeedWaitRetries = 0
        shortsWaitRetries = 0
        startupWaitAttempts = 0
        sameCardScrollRetries = 0
        measuredVideoCardPitchPx = 0f
        currentTopCardBottomPx = 0
        lastCompletedCardSig = null
        currentVideoSig = null
        outsideAfreeCount = 0
        launchGraceUntilMs = System.currentTimeMillis() + 20000L
        currentStep = Step.WAIT_AFREE_LOAD

        val modeName = when (cfg.botMode) {
            1 -> "Shorts + Profil"
            2 -> "Onglet Vidéos"
            else -> "Shorts rapide"
        }
        BotTelemetry.log("Démarré ($modeName) — attente d'AFree...")
        updateOverlayUi()

        val currentPkg = rootInActiveWindow?.packageName?.toString() ?: ""
        val alreadyInsideAfree = isTargetAfreePackage(currentPkg, cfg)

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
        if (currentStep != Step.WAIT_AFREE_LOAD) {
            launchGraceUntilMs = 0L
        }

        val dp = DeviceProfile.detect(this)
        val w = dp.widthPx
        val h = dp.heightPx
        when (currentStep) {
            Step.WAIT_AFREE_LOAD -> stepWaitAfreeLoad(cfg, root, w, h, dp)
            Step.SHORTS_FEED -> stepShortsFeed(cfg, root, w, h, dp)
            Step.PROFILE_GRID -> stepProfileGrid(cfg, root, w, h, dp)
            Step.PROFILE_SHORT_PLAYER -> stepProfileShortPlayer(cfg, root, w, h, dp)
            Step.VIDEOS_FEED -> stepVideosFeed(cfg, root, w, h, dp)
            Step.VIDEO_PLAYER -> stepVideoPlayer(cfg, root, w, h, dp)
        }
    }

    private fun stepWaitAfreeLoad(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        val loaded = isAfreeContentLoaded(root, w, h)
        if (!loaded && startupWaitAttempts < 28) {
            startupWaitAttempts++
            BotTelemetry.statusText = "Chargement d'AFree..."
            updateOverlayUi()
            scheduleNextStep(500L)
            return
        }

        launchGraceUntilMs = 0L
        BotTelemetry.log("AFree chargé ✓ (attente ${startupWaitAttempts * 500} ms)")
        val nextMainStep = if (cfg.botMode == 2) Step.VIDEOS_FEED else Step.SHORTS_FEED

        if (cfg.autoTapShorts) {
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                if (cfg.botMode == 2) {
                    tapTab("Vidéos", cfg.videosTabXPercent, cfg.videosTabYPercent)
                    currentStep = Step.VIDEOS_FEED
                    scheduleNextStep(dp.playerLoadDelayMs + 180L)
                } else {
                    tapTab("Shorts", cfg.shortsXPercent, cfg.shortsYPercent)
                    currentStep = Step.SHORTS_FEED
                    scheduleNextStep(dp.playerLoadDelayMs)
                }
            }, 340L)
        } else {
            currentStep = nextMainStep
            scheduleNextStep(300L)
        }
    }

    private fun confirmLikeAttempt(
        cfg: BotConfig,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        nearTolPx: Int,
        labelPrefix: String,
        verifyWait: Long,
        attempt: Int,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        if (abortIfOutsideAfree(cfg)) return
        val curRoot = rootInActiveWindow
        if (isLikeNodeAlreadySelected(curRoot, likeX.toInt(), likeY.toInt(), nearTolPx)) {
            val likes = BotTelemetry.likesCount.incrementAndGet()
            BotTelemetry.statusText = "$labelPrefix liké ✓ (#$likes)"
            updateOverlayUi()
            onDone(true)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            checkHeartOrWhiteHeader(likeX.toInt(), likeY.toInt(), 1, 1, radiusX, radiusY) { isOrange, _ ->
                if (abortIfOutsideAfree(cfg)) return@checkHeartOrWhiteHeader
                if (isOrange) {
                    val likes = BotTelemetry.likesCount.incrementAndGet()
                    BotTelemetry.statusText = "$labelPrefix liké ✓ (#$likes)"
                    updateOverlayUi()
                    onDone(true)
                } else if (attempt == 1) {
                    BotTelemetry.log("$labelPrefix : cœur non validé → 2e appui")
                    BotTelemetry.statusText = "$labelPrefix : 2e appui..."
                    updateOverlayUi()
                    performTap(likeX, likeY) {
                        handler.postDelayed({
                            confirmLikeAttempt(cfg, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, 2, onDone)
                        }, verifyWait)
                    }
                } else {
                    BotTelemetry.log("$labelPrefix : non confirmé après 2 appuis")
                    BotTelemetry.statusText = "$labelPrefix : non confirmé"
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
        root: AccessibilityNodeInfo?,
        likeX: Float,
        likeY: Float,
        radiusX: Int,
        radiusY: Int,
        nearTolPx: Int,
        labelPrefix: String,
        onAlreadyLiked: () -> Unit,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        val verifyWait = cfg.postLikeDelayMs.coerceIn(220L, 1200L)

        val doFirstTap = {
            if (!abortIfOutsideAfree(cfg)) {
                performTap(likeX, likeY) {
                    handler.postDelayed({
                        confirmLikeAttempt(cfg, likeX, likeY, radiusX, radiusY, nearTolPx, labelPrefix, verifyWait, 1, onDone)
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

    private fun stepShortsFeed(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        val currentHandle = extractShortHandle(root, w, h)
        if (!isMainFeedBottomBarVisible(root, h) && currentHandle == null && !isProfileWallVisible(root)) {
            if (shortsWaitRetries < 5) {
                shortsWaitRetries++
                BotTelemetry.statusText = "Chargement Shorts..."
                updateOverlayUi()
                scheduleNextStep(450L)
                return
            }
        }
        shortsWaitRetries = 0

        val likeX = w * cfg.likeXPercent / 100f
        val likeY = h * cfg.likeYPercent / 100f

        val finishShortAndNext = {
            if (!abortIfOutsideAfree(cfg)) {
                if (cfg.botMode == 1) {
                    if (currentHandle != null && visitedProfiles.contains(currentHandle)) {
                        BotTelemetry.log("Profil déjà visité ($currentHandle) → suivant")
                        performScrollNext(w, h, dp) {
                            scheduleNextStep(randomWait(cfg).coerceAtMost(550L))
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
                        profilePlayerWaitRetries = 0
                        val authorPos = findAuthorHandleCenter(root, w, h)
                            ?: Pair(w * cfg.authorXPercent / 100f, h * cfg.authorYPercent / 100f)
                        performTap(authorPos.first, authorPos.second) {
                            currentStep = Step.PROFILE_GRID
                            scheduleNextStep(dp.playerLoadDelayMs + 80L)
                        }
                    }
                } else {
                    performScrollNext(w, h, dp) {
                        scheduleNextStep(randomWait(cfg))
                    }
                }
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = dp.shortRadiusX,
            radiusY = dp.shortRadiusY,
            nearTolPx = dp.nodeNearTolerancePx,
            labelPrefix = "Short",
            onAlreadyLiked = { finishShortAndNext() },
            onDone = { _ -> finishShortAndNext() }
        )
    }

    private fun stepProfileGrid(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        if (!isProfileWallVisible(root)) {
            if (profileWaitRetries < 2) {
                profileWaitRetries++
                scheduleNextStep(450L)
                return
            }
            BotTelemetry.log("Profil non ouvert → Short suivant")
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h, dp) {
                scheduleNextStep(400L)
            }
            return
        }
        profileWaitRetries = 0

        val reachedLimit = cfg.maxVideosPerProfile > 0 && profileVideosDone >= cfg.maxVideosPerProfile
        if (reachedLimit || profileConsecutiveLiked >= 2 || profileGridScrolls >= 6) {
            exitProfileToShorts(cfg, w, h, dp)
            return
        }

        if (profileTileIdx > 0 && profileTileIdx % 6 == 0) {
            profileGridScrolls++
            BotTelemetry.statusText = "Scroll mur profil..."
            updateOverlayUi()
            val tileH = (w / 3f) * 1.55f
            val scrollDist = (tileH * 2f + dp.touchSlopPx).coerceIn(h * 0.30f, h * 0.56f)
            val y1 = (dp.usableBottomPx - 40f * dp.density).coerceIn(h * 0.65f, h * 0.85f)
            val y2 = (y1 - scrollDist).coerceAtLeast(dp.statusBarPx + h * 0.18f)
            performZeroFlingSwipe(w * 0.5f, y1, w * 0.5f, y2, 260L, 120L) {
                handler.postDelayed({
                    if (!abortIfOutsideAfree(cfg)) {
                        openCurrentProfileTile(cfg, rootInActiveWindow, w, h, dp)
                    }
                }, 180L)
            }
        } else {
            openCurrentProfileTile(cfg, root, w, h, dp)
        }
    }

    private fun findProfileTilePos(
        root: AccessibilityNodeInfo?,
        cfg: BotConfig,
        slot: Int,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Pair<Float, Float> {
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
            val minTileTop = dp.statusBarPx + (h * 0.22f).toInt()

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                n.getBoundsInScreen(rect)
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
                    .coerceIn(h * 0.36f, dp.usableBottomPx - 20f * dp.density)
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
        w: Int,
        h: Int,
        dp: DeviceProfile
    ) {
        val slot = profileTileIdx % 6
        val pos = findProfileTilePos(root, cfg, slot, w, h, dp)
        profilePlayerWaitRetries = 0

        BotTelemetry.statusText = "Vidéo profil #${profileTileIdx + 1}"
        updateOverlayUi()
        performTap(pos.first, pos.second) {
            currentStep = Step.PROFILE_SHORT_PLAYER
            scheduleNextStep(dp.playerLoadDelayMs)
        }
    }

    private fun stepProfileShortPlayer(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        if (isProfileWallVisible(root)) {
            if (profilePlayerWaitRetries < 2) {
                profilePlayerWaitRetries++
                scheduleNextStep(420L)
                return
            }
            BotTelemetry.log("Fin du mur profil → retour aux Shorts")
            exitProfileToShorts(cfg, w, h, dp)
            return
        }
        profilePlayerWaitRetries = 0

        val likeX = w * cfg.likeXPercent / 100f
        val likeY = h * cfg.likeYPercent / 100f

        val afterProfileShort = {
            if (!abortIfOutsideAfree(cfg)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                profileTileIdx++
                currentStep = Step.PROFILE_GRID
                scheduleNextStep(520L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likeX,
            likeY = likeY,
            radiusX = dp.shortRadiusX,
            radiusY = dp.shortRadiusY,
            nearTolPx = dp.nodeNearTolerancePx,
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

    private fun exitProfileToShorts(cfg: BotConfig, w: Int, h: Int, dp: DeviceProfile) {
        if (abortIfOutsideAfree(cfg)) return
        BotTelemetry.statusText = "Retour aux Shorts..."
        updateOverlayUi()
        performGlobalAction(GLOBAL_ACTION_BACK)
        handler.postDelayed({
            if (abortIfOutsideAfree(cfg)) return@postDelayed
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h, dp) {
                scheduleNextStep(420L)
            }
        }, 550L)
    }

    private fun computeOneVideoCardSwipePx(w: Int, h: Int, dp: DeviceProfile): Float {
        val fallbackPitch = ((w * 0.52f) + 60f * dp.density).coerceIn(h * 0.24f, h * 0.36f)
        val pitch = if (measuredVideoCardPitchPx > h * 0.20f) measuredVideoCardPitchPx else fallbackPitch
        return (pitch + dp.touchSlopPx + 4f * dp.density).coerceIn(h * 0.22f, h * 0.48f)
    }

    private fun performSingleVideoCardScroll(w: Int, h: Int, dp: DeviceProfile, onComplete: () -> Unit) {
        val swipePx = computeOneVideoCardSwipePx(w, h, dp)
        val y1 = (dp.usableBottomPx - 80f * dp.density).coerceIn(h * 0.58f, h * 0.76f)
        val y2 = (y1 - swipePx).coerceAtLeast(dp.statusBarPx + 30f * dp.density)
        performZeroFlingSwipe(w * 0.50f, y1, w * 0.50f, y2, 260L, 145L, onComplete)
    }

    private fun stepVideosFeed(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        if (isProfileWallVisible(root)) {
            BotTelemetry.log("Sortie d'un profil → retour liste Vidéos")
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({
                if (!abortIfOutsideAfree(cfg)) scheduleNextStep(450L)
            }, 450L)
            return
        }

        if (isVideoPlayerVisible(root, h)) {
            videoWaitRetries = 0
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(220L)
            return
        }

        val hasFeedContent = isMainFeedBottomBarVisible(root, h) && hasVideoFeedCards(root, w, h)
        if (!hasFeedContent && videoFeedWaitRetries < 6) {
            videoFeedWaitRetries++
            BotTelemetry.statusText = "Chargement des vidéos..."
            updateOverlayUi()
            scheduleNextStep(450L)
            return
        }
        videoFeedWaitRetries = 0

        val target = findTopVideoCardTarget(root, cfg, w, h, dp)
        if (target.third != null && target.third == lastCompletedCardSig && sameCardScrollRetries < 2) {
            sameCardScrollRetries++
            BotTelemetry.log("Bloc précédent encore visible → passage carte suivante")
            BotTelemetry.statusText = "Passage vidéo suivante..."
            updateOverlayUi()
            val nudgePx = if (currentTopCardBottomPx > dp.statusBarPx + 20) {
                (currentTopCardBottomPx - dp.statusBarPx + dp.touchSlopPx + 8f * dp.density)
                    .coerceIn(h * 0.12f, h * 0.36f)
            } else {
                h * 0.22f
            }
            val y1 = (dp.usableBottomPx - 90f * dp.density).coerceIn(h * 0.54f, h * 0.70f)
            val y2 = (y1 - nudgePx).coerceAtLeast(dp.statusBarPx + 24f * dp.density)
            performZeroFlingSwipe(w * 0.50f, y1, w * 0.50f, y2, 220L, 145L) {
                scheduleNextStep(250L)
            }
            return
        }

        sameCardScrollRetries = 0
        currentVideoSig = target.third
        BotTelemetry.statusText = "Ouverture vidéo..."
        updateOverlayUi()
        videoWaitRetries = 0
        performTap(target.first, target.second) {
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(dp.playerLoadDelayMs + 80L)
        }
    }

    private fun stepVideoPlayer(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int, dp: DeviceProfile) {
        // 1. Sécurité anti-profil : si un profil créateur a été ouvert, ne JAMAIS liker
        if (isProfileWallVisible(root)) {
            BotTelemetry.log("Profil ouvert par erreur → retour sans liker")
            BotTelemetry.statusText = "Profil évité → retour"
            updateOverlayUi()
            performGlobalAction(GLOBAL_ACTION_BACK)
            currentStep = Step.VIDEOS_FEED
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                performSingleVideoCardScroll(w, h, dp) {
                    scheduleNextStep(240L)
                }
            }, 440L)
            return
        }

        // 2. Toujours sur la liste Vidéos : ne pas liker la liste !
        if (isMainFeedBottomBarVisible(root, h)) {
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

        // 3. Attendre l'affichage complet du lecteur vidéo avant de chercher et cliquer le cœur
        if (!isVideoPlayerVisible(root, h)) {
            if (videoWaitRetries < 4) {
                videoWaitRetries++
                BotTelemetry.statusText = "Chargement lecteur..."
                updateOverlayUi()
                scheduleNextStep(450L)
                return
            }
            BotTelemetry.log("Lecteur non détecté → retour liste Vidéos")
            performGlobalAction(GLOBAL_ACTION_BACK)
            currentStep = Step.VIDEOS_FEED
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                performSingleVideoCardScroll(w, h, dp) {
                    scheduleNextStep(240L)
                }
            }, 440L)
            return
        }

        videoWaitRetries = 0
        lastCompletedCardSig = currentVideoSig
        val likePos = findVideoPlayerLikePos(root, cfg, w, h, dp)

        val returnAndNextVideo = {
            if (!abortIfOutsideAfree(cfg)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                currentStep = Step.VIDEOS_FEED
                handler.postDelayed({
                    if (abortIfOutsideAfree(cfg)) return@postDelayed
                    // Défilement contrôlé sans inertie sur la hauteur mesurée d'1 bloc vidéo (+ touchSlop)
                    performSingleVideoCardScroll(w, h, dp) {
                        scheduleNextStep(230L)
                    }
                }, 460L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likePos.first,
            likeY = likePos.second,
            radiusX = dp.videoRadiusX,
            radiusY = dp.videoRadiusY,
            nearTolPx = dp.nodeNearTolerancePx,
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
            n.getBoundsInScreen(rect)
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

    private fun findTopVideoCardTarget(
        root: AccessibilityNodeInfo?,
        cfg: BotConfig,
        w: Int,
        h: Int,
        dp: DeviceProfile
    ): Triple<Float, Float, String?> {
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
                n.getBoundsInScreen(rect)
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
            } else if (thumbRects.isNotEmpty()) {
                currentTopCardBottomPx = thumbRects[0].bottom + (64f * dp.density).toInt()
            }

            val topThumb = thumbRects.firstOrNull()
            val topMeta = metaList.firstOrNull()
            val alignedSig = if (topThumb != null && topMeta != null && topMeta.first.top > topThumb.bottom - 20) {
                topMeta.second
            } else {
                topMeta?.second
            }

            if (topThumb != null) {
                // Moitié supérieure de la miniature (strictement au-dessus de la ligne @auteur)
                val tapX = topThumb.centerX().toFloat().coerceIn(w * 0.22f, w * 0.78f)
                val offsetInsideThumb = minOf(topThumb.height() * 0.34f, h * 0.09f)
                val tapY = (topThumb.top + offsetInsideThumb).coerceIn(dp.statusBarPx + 24f, h * 0.48f)
                return Triple(tapX, tapY, alignedSig)
            }

            if (topMeta != null) {
                // Miniature juste au-dessus du texte "N mentions J'aime"
                val tapX = w * 0.50f
                val tapY = (topMeta.first.top - (w * 0.24f)).coerceIn(dp.statusBarPx + 24f, h * 0.65f)
                return Triple(tapX, tapY, topMeta.second)
            }
        }
        return Triple(w * cfg.videoCardXPercent / 100f, h * cfg.videoCardYPercent / 100f, null)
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
                n.getBoundsInScreen(rect)
                val txt = nodeTextAll(n).lowercase()
                if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                    if (rect.bottom > likesTextBottom) likesTextBottom = rect.bottom
                }
                if (txt.contains("ajouter un commentaire") || txt.contains("commentaire public")) {
                    if (commentTop == -1 || rect.top < commentTop) commentTop = rect.top
                }
                if (n.isClickable &&
                    rect.width() in minPillW..(w * 0.42f).toInt() &&
                    rect.height() in minPillH..(h * 0.11f).toInt() &&
                    rect.centerX() in (w * 0.15f).toInt()..(w * 0.55f).toInt() &&
                    rect.centerY() in (h * 0.25f).toInt()..(h * 0.72f).toInt()
                ) {
                    pills.add(Rect(rect))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            if (likesTextBottom > 0 && commentTop > likesTextBottom + 14) {
                val bandMinY = likesTextBottom - 10
                val bandMaxY = commentTop + 10
                val pill = pills
                    .filter { it.centerY() in bandMinY..bandMaxY }
                    .minByOrNull { abs(it.centerX() - (w * cfg.videoLikeXPercent / 100f)) }
                if (pill != null) {
                    return Pair(pill.centerX().toFloat(), pill.centerY().toFloat())
                }
                return Pair(w * cfg.videoLikeXPercent / 100f, ((likesTextBottom + commentTop) / 2f))
            }
        }
        return Pair(w * cfg.videoLikeXPercent / 100f, h * cfg.videoLikeYPercent / 100f)
    }

    private fun extractShortHandle(root: AccessibilityNodeInfo?, w: Int, h: Int): String? {
        if (root == null) return null
        val rect = Rect()
        var fallback: String? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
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
            val txt = (n.text?.toString() ?: n.contentDescription?.toString() ?: "").trim()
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
                n.getBoundsInScreen(rect)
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
            n.getBoundsInScreen(rect)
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
        retryOnThrottle: Boolean = true,
        callback: (isOrange: Boolean, isWhiteHeader: Boolean) -> Unit
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(false, false)
            return
        }
        val elapsed = System.currentTimeMillis() - lastScreenshotAtMs
        if (elapsed in 0..330L) {
            handler.postDelayed({
                checkHeartOrWhiteHeader(cx, cy, screenW, screenH, radiusX, radiusY, retryOnThrottle, callback)
            }, 340L - elapsed)
            return
        }
        lastScreenshotAtMs = System.currentTimeMillis()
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
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && retryOnThrottle) {
                            handler.postDelayed({
                                checkHeartOrWhiteHeader(cx, cy, screenW, screenH, radiusX, radiusY, false, callback)
                            }, 420L)
                        } else {
                            handler.post { callback(false, false) }
                        }
                    }
                }
            )
        } catch (_: Exception) {
            callback(false, false)
        }
    }

    private fun tapTab(label: String, fallbackX: Int, fallbackY: Int) {
        val root = rootInActiveWindow
        val h = getScreenSize().second
        if (root != null) {
            val rect = Rect()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                val txt = nodeTextAll(node)
                if (txt.equals(label, ignoreCase = true)) {
                    node.getBoundsInScreen(rect)
                    if (rect.width() > 0 && rect.height() > 0 && rect.centerY() > h * 0.78f) {
                        performTap(rect.centerX().toFloat(), rect.centerY().toFloat()) {}
                        return
                    }
                }
                for (i in 0 until node.childCount) node.getChild(i)?.let { queue.add(it) }
            }
        }
        val (w, screenH) = getScreenSize()
        performTap(w * fallbackX / 100f, screenH * fallbackY / 100f) {}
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

    private fun performScrollNext(w: Int, h: Int, dp: DeviceProfile, onComplete: () -> Unit) {
        val y1 = (dp.usableBottomPx - 80f * dp.density).coerceIn(h * 0.68f, h * 0.84f)
        val y2 = (dp.statusBarPx + h * 0.16f).coerceIn(h * 0.18f, h * 0.30f)
        performCustomSwipe(w * 0.48f, y1, w * 0.48f, y2, 175L, onComplete)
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
        val dragPath = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, dragDurationMs, true)
        val dragGesture = GestureDescription.Builder().addStroke(dragStroke).build()
        val dispatched = dispatchGesture(dragGesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                try {
                    // Segment 2px sur holdDurationMs (~14 px/s) : PathMeasure valide > 0 et zéro inertie
                    val holdPath = Path().apply {
                        moveTo(x2, y2)
                        lineTo(x2, (y2 - 2f).coerceAtLeast(1f))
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
