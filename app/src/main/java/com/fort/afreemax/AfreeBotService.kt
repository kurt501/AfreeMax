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
    private var videoWaitRetries = 0
    private var launchGraceUntilMs = 0L
    private var outsideAfreeCount = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        BotTelemetry.log("AfreeMax v1.2 connecté")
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
        videoWaitRetries = 0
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

        val startDelay = if (alreadyInsideAfree) 200L else 1200L
        handler.postDelayed({
            if (!BotTelemetry.botRunning) return@postDelayed
            if (cfg.autoTapShorts) {
                val nowPkg = rootInActiveWindow?.packageName?.toString() ?: ""
                if (isTargetAfreePackage(nowPkg, cfg)) {
                    launchGraceUntilMs = 0L
                    if (cfg.botMode == 2) {
                        tapTab("Vidéos", cfg.videosTabXPercent, cfg.videosTabYPercent)
                        scheduleNextStep(620L)
                    } else {
                        tapTab("Shorts", cfg.shortsXPercent, cfg.shortsYPercent)
                        scheduleNextStep(480L)
                    }
                } else {
                    scheduleNextStep(650L)
                }
            } else {
                scheduleNextStep(220L)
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
            Step.VIDEOS_FEED -> stepVideosFeed(cfg, root, w, h)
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
        labelPrefix: String,
        onAlreadyLiked: () -> Unit,
        onDone: (likedNow: Boolean) -> Unit
    ) {
        val verifyWait = cfg.postLikeDelayMs.coerceIn(220L, 1200L)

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
                        val authorPos = findAuthorHandleCenter(root, w, h)
                            ?: Pair(w * cfg.authorXPercent / 100f, h * cfg.authorYPercent / 100f)
                        performTap(authorPos.first, authorPos.second) {
                            currentStep = Step.PROFILE_GRID
                            scheduleNextStep(750L)
                        }
                    }
                } else {
                    performScrollNext(w, h) {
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
                scheduleNextStep(550L)
                return
            }
            BotTelemetry.log("Profil non ouvert → Short suivant")
            currentStep = Step.SHORTS_FEED
            performScrollNext(w, h) {
                scheduleNextStep(400L)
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
            performZeroFlingSwipe(w * 0.5f, h * 0.78f, w * 0.5f, h * 0.34f, 260L, 110L) {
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
            scheduleNextStep(650L)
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
                scheduleNextStep(500L)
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
                scheduleNextStep(420L)
            }
        }, 550L)
    }

    private fun stepVideosFeed(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        if (isProfileWallVisible(root)) {
            BotTelemetry.log("Sortie d'un profil détectée → retour liste Vidéos")
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed({
                if (!abortIfOutsideAfree(cfg)) scheduleNextStep(350L)
            }, 400L)
            return
        }

        if (isVideoPlayerVisible(root) && !isMainFeedBottomBarVisible(root, h)) {
            videoWaitRetries = 0
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(180L)
            return
        }

        val tapPos = findTopVideoCardTapPoint(root, cfg, w, h)
        BotTelemetry.statusText = "Ouverture vidéo..."
        updateOverlayUi()
        videoWaitRetries = 0
        performTap(tapPos.first, tapPos.second) {
            currentStep = Step.VIDEO_PLAYER
            scheduleNextStep(650L)
        }
    }

    private fun stepVideoPlayer(cfg: BotConfig, root: AccessibilityNodeInfo?, w: Int, h: Int) {
        // 1. Sécurité anti-profil : si un profil créateur a été ouvert, ne JAMAIS liker
        if (isProfileWallVisible(root)) {
            BotTelemetry.log("Profil ouvert par erreur → retour sans liker")
            BotTelemetry.statusText = "Profil évité → retour"
            updateOverlayUi()
            performGlobalAction(GLOBAL_ACTION_BACK)
            currentStep = Step.VIDEOS_FEED
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                performZeroFlingSwipe(w * 0.50f, h * 0.56f, w * 0.50f, h * 0.36f, 200L, 110L) {
                    scheduleNextStep(180L)
                }
            }, 380L)
            return
        }

        // 2. Toujours sur la liste Vidéos : avancer doucement sans cliquer dans le vide
        if (isMainFeedBottomBarVisible(root, h)) {
            BotTelemetry.log("Vidéo non ouverte → petit défilement contrôlé")
            currentStep = Step.VIDEOS_FEED
            performZeroFlingSwipe(w * 0.50f, h * 0.56f, w * 0.50f, h * 0.34f, 220L, 110L) {
                scheduleNextStep(180L)
            }
            return
        }

        // 3. Vérifier que le lecteur vidéo complet est réellement affiché avant de cliquer Like
        if (!isVideoPlayerVisible(root)) {
            if (videoWaitRetries < 2) {
                videoWaitRetries++
                scheduleNextStep(420L)
                return
            }
            BotTelemetry.log("Lecteur non détecté → retour liste Vidéos")
            performGlobalAction(GLOBAL_ACTION_BACK)
            currentStep = Step.VIDEOS_FEED
            handler.postDelayed({
                if (abortIfOutsideAfree(cfg)) return@postDelayed
                performZeroFlingSwipe(w * 0.50f, h * 0.58f, w * 0.50f, h * 0.32f, 230L, 110L) {
                    scheduleNextStep(180L)
                }
            }, 380L)
            return
        }

        videoWaitRetries = 0
        val likePos = findVideoPlayerLikePos(root, cfg, w, h)

        val returnAndNextVideo = {
            if (!abortIfOutsideAfree(cfg)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                currentStep = Step.VIDEOS_FEED
                handler.postDelayed({
                    if (abortIfOutsideAfree(cfg)) return@postDelayed
                    // Défilement à arrêt sec (0 inertie) sur exactement 1 carte (~30% hauteur)
                    performZeroFlingSwipe(w * 0.50f, h * 0.60f, w * 0.50f, h * 0.30f, 240L, 110L) {
                        scheduleNextStep(180L)
                    }
                }, 380L)
            }
        }

        likeWithVerification(
            cfg = cfg,
            root = root,
            likeX = likePos.first,
            likeY = likePos.second,
            radiusX = 52,
            radiusY = 50,
            labelPrefix = "Vidéo",
            onAlreadyLiked = { returnAndNextVideo() },
            onDone = { _ -> returnAndNextVideo() }
        )
    }

    private fun findTopVideoCardTapPoint(
        root: AccessibilityNodeInfo?,
        cfg: BotConfig,
        w: Int,
        h: Int
    ): Pair<Float, Float> {
        if (root != null) {
            val rect = Rect()
            var bestRect: Rect? = null
            val minW = (w * 0.65f).toInt()
            val minH = (h * 0.14f).toInt()
            val maxH = (h * 0.38f).toInt()
            val minTop = (h * 0.04f).toInt()
            val maxTop = (h * 0.52f).toInt()

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                n.getBoundsInScreen(rect)
                val txt = (n.text?.toString() ?: "").trim()
                if (rect.width() >= minW &&
                    rect.height() in minH..maxH &&
                    rect.top in minTop..maxTop &&
                    !txt.startsWith("@")
                ) {
                    if (bestRect == null || rect.top < bestRect.top) {
                        bestRect = Rect(rect)
                    }
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            if (bestRect != null) {
                // Appuyer uniquement dans la moitié supérieure de la miniature (jamais la ligne @auteur en bas)
                val tapX = bestRect.centerX().toFloat().coerceIn(w * 0.22f, w * 0.78f)
                val offsetInsideThumb = minOf(bestRect.height() * 0.35f, h * 0.10f)
                val tapY = (bestRect.top + offsetInsideThumb).coerceIn(h * 0.08f, h * 0.45f)
                return Pair(tapX, tapY)
            }
        }
        return Pair(w * cfg.videoCardXPercent / 100f, h * cfg.videoCardYPercent / 100f)
    }

    private fun isVideoPlayerVisible(root: AccessibilityNodeInfo?): Boolean {
        if (root == null) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val txt = (n.text?.toString() ?: "").trim().lowercase()
            if (txt.contains("mentions j'aime") ||
                txt.contains("mention j'aime") ||
                txt.contains("ajouter un commentaire") ||
                txt.contains("commentaire")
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
        h: Int
    ): Pair<Float, Float> {
        if (root != null) {
            val rect = Rect()
            var likesTextBottom = -1
            var commentTop = -1
            val pills = ArrayList<Rect>()

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val n = queue.removeFirst()
                n.getBoundsInScreen(rect)
                val txt = (n.text?.toString() ?: "").trim().lowercase()
                if (txt.contains("mentions j'aime") || txt.contains("mention j'aime")) {
                    if (rect.bottom > likesTextBottom) likesTextBottom = rect.bottom
                }
                if (txt.contains("ajouter un commentaire") || txt == "commentaires") {
                    if (commentTop == -1 || rect.top < commentTop) commentTop = rect.top
                }
                if (n.isClickable &&
                    rect.width() in 45..(w * 0.42f).toInt() &&
                    rect.height() in 36..(h * 0.11f).toInt() &&
                    rect.centerX() in (w * 0.15f).toInt()..(w * 0.55f).toInt() &&
                    rect.centerY() in (h * 0.25f).toInt()..(h * 0.72f).toInt()
                ) {
                    pills.add(Rect(rect))
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
            }

            if (likesTextBottom > 0 && commentTop > likesTextBottom + 20) {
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
        val lo = cfg.minWaitMs.coerceAtLeast(100L)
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
        performCustomSwipe(w * 0.48f, h * 0.78f, w * 0.48f, h * 0.24f, 175L, onComplete)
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
                val holdPath = Path().apply { moveTo(x2, y2) }
                val holdStroke = dragStroke.continueStroke(holdPath, 0L, holdDurationMs, false)
                val holdGesture = GestureDescription.Builder().addStroke(holdStroke).build()
                val holdDispatched = dispatchGesture(holdGesture, object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) = onComplete()
                    override fun onCancelled(g: GestureDescription?) = onComplete()
                }, handler)
                if (!holdDispatched) onComplete()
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
