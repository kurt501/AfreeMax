package com.fort.afreemax

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.abs

enum class AiScreenType {
    UNKNOWN,
    LOADING_SPLASH,
    SHORTS_FEED,
    VIDEOS_FEED,
    VIDEO_PLAYER,
    PROFILE_WALL,
    PROFILE_SHORT_PLAYER,
    COMMENTS_SHEET
}

data class AiScreenAnalysis(
    val screen: AiScreenType,
    val hasBottomNav: Boolean,
    val activeMainTab: Int, // -1=inconnu, 0=Shorts, 1=Vidéos, 2=Chaînes
    val tabsBarY: Float?,
    val shortsTabPos: Pair<Float, Float>?,
    val videosTabPos: Pair<Float, Float>?,
    val shortHeartPos: Pair<Float, Float>?,
    val shortHeartOrange: Boolean,
    val shortAuthorFingerprint: IntArray?,
    val authorPos: Pair<Float, Float>?,
    val videoHeartPos: Pair<Float, Float>?,
    val videoHeartOrange: Boolean,
    val hintOrange: Boolean,
    val videoCards: List<Rect>,
    val videoPlayTargets: List<Pair<Float, Float>>,
    val isTopCardClipped: Boolean,
    val measuredCardPitchPx: Float,
    val topCardFingerprint: IntArray?,
    val profileTiles: List<Pair<Float, Float>>,
    val profileGridFingerprint: IntArray?,
    val profileFollowPos: Pair<Float, Float>?,
    val popupOkPos: Pair<Float, Float>?,
    val shortTag: String,
    val confidenceNote: String
)

object VisionAiEngine {

    fun isAfreeOrange(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return r >= 210 && g in 75..175 && b <= 60 && (r - b) >= 145 && (r - g) >= 40
    }

    private fun isWhite(px: Int): Boolean {
        return Color.red(px) >= 246 && Color.green(px) >= 246 && Color.blue(px) >= 246
    }

    private fun isPlayCircleDark(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        return r in 44..132 && g in 46..136 && b in 52..146 && spread <= 22
    }

    private fun isGrayPill(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return r in 222..246 && g in 222..246 && b in 222..246 && abs(r - g) <= 10 && abs(g - b) <= 10
    }

    private fun isRedOutline(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return r >= 185 && g in 50..145 && b in 50..145 && (r - g) >= 55 && (r - b) >= 55
    }

    private fun isBrightIcon(px: Int): Boolean {
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return (r >= 175 && g >= 175 && b >= 175) || isAfreeOrange(px)
    }

    fun fingerprintSimilarity(a: IntArray?, b: IntArray?): Float {
        if (a == null || b == null || a.size != b.size || a.isEmpty()) return 0f
        var close = 0
        for (i in a.indices) {
            if (abs(a[i] - b[i]) <= 18) close++
        }
        return close.toFloat() / a.size.toFloat()
    }

    fun checkOrangeAt(
        bmp: Bitmap,
        cx: Int,
        cy: Int,
        radiusX: Int,
        radiusY: Int,
        minHits: Int = 8
    ): Boolean {
        var hits = 0
        val sx = (cx - radiusX).coerceAtLeast(0)
        val ex = (cx + radiusX).coerceAtMost(bmp.width - 1)
        val sy = (cy - radiusY).coerceAtLeast(0)
        val ey = (cy + radiusY).coerceAtMost(bmp.height - 1)
        var y = sy
        while (y <= ey) {
            var x = sx
            while (x <= ex) {
                if (isAfreeOrange(bmp.getPixel(x, y))) {
                    hits++
                    if (hits >= minHits) return true
                }
                x += 2
            }
            y += 2
        }
        return false
    }

    fun analyze(
        bmp: Bitmap,
        dp: DeviceProfile,
        hintCheck: Triple<Float, Float, Pair<Int, Int>>? = null
    ): AiScreenAnalysis {
        val w = bmp.width.coerceAtLeast(1)
        val h = bmp.height.coerceAtLeast(1)
        val step = (3f * dp.density).toInt().coerceIn(2, 8)
        val minOrangeHits = if (dp.isFloatingWindow) 4 else 8
        val hintOrange = if (hintCheck != null) {
            checkOrangeAt(
                bmp,
                hintCheck.first.toInt(),
                hintCheck.second.toInt(),
                hintCheck.third.first.coerceAtLeast(10),
                hintCheck.third.second.coerceAtLeast(10),
                minHits = minOrangeHits
            )
        } else {
            false
        }

        // 1. Détecter la barre du bas et le centre réel du bouton orange '+'
        var plusTopY = -1
        var plusHits = 0
        var plusSumX = 0L
        val plusXMin = (w * 0.42f).toInt()
        val plusXMax = (w * 0.58f).toInt()
        val navSearchStart = (h * (if (dp.isFloatingWindow) 0.72f else 0.78f)).toInt()
        val navSearchEnd = (dp.usableBottomPx - 4).coerceAtMost(h - 1)
        var py = navSearchStart
        while (py <= navSearchEnd) {
            var px = plusXMin
            var rowOrange = 0
            while (px <= plusXMax) {
                if (isAfreeOrange(bmp.getPixel(px, py))) {
                    rowOrange++
                    plusSumX += px
                }
                px += step
            }
            if (rowOrange >= 2) {
                plusHits += rowOrange
                if (plusTopY == -1) plusTopY = py
            }
            py += step
        }

        val hasBottomNav = plusHits >= (if (dp.isFloatingWindow) 3 else 6) && plusTopY > navSearchStart
        val plusCenterX = if (hasBottomNav && plusHits > 0) (plusSumX.toFloat() / plusHits.toFloat()) else w * 0.50f
        val tabsBarY = if (hasBottomNav) {
            (plusTopY - 14f * dp.density).coerceIn(h * 0.78f, plusTopY - 4f)
        } else {
            null
        }
        val shortsTabPos = tabsBarY?.let { Pair((plusCenterX - w * 0.333f).coerceIn(w * 0.10f, w * 0.25f), it) }
        val videosTabPos = tabsBarY?.let { Pair(plusCenterX.coerceIn(w * 0.44f, w * 0.56f), it) }

        // Quel onglet principal a la barre orange active juste au-dessus de Shorts/Vidéos/Chaînes ?
        var activeMainTab = -1
        if (hasBottomNav && plusTopY > 40) {
            val indY1 = (plusTopY - 28f * dp.density).toInt().coerceAtLeast(navSearchStart - 20)
            val indY2 = (plusTopY - 14f * dp.density).toInt().coerceAtLeast(indY1 + 2)
            var c0 = 0; var c1 = 0; var c2 = 0
            var iy = indY1
            while (iy <= indY2) {
                var ix = (w * 0.08f).toInt()
                while (ix <= (w * 0.92f).toInt()) {
                    if (isAfreeOrange(bmp.getPixel(ix, iy))) {
                        when {
                            ix < w * 0.33f -> c0++
                            ix < w * 0.67f -> c1++
                            else -> c2++
                        }
                    }
                    ix += step
                }
                iy += 2
            }
            activeMainTab = when {
                c0 >= 4 && c0 >= c1 && c0 >= c2 -> 0
                c1 >= 4 && c1 >= c0 && c1 >= c2 -> 1
                c2 >= 4 && c2 >= c0 && c2 >= c1 -> 2
                else -> -1
            }
        }

        // 2. Mesurer le taux de fond blanc dans la moitié basse / haute
        val midWhite = sampleWhiteRatio(bmp, (w * 0.14f).toInt(), (w * 0.68f).toInt(), (h * 0.50f).toInt(), (h * 0.82f).toInt(), step * 3)
        val topWhite = sampleWhiteRatio(bmp, (w * 0.14f).toInt(), (w * 0.68f).toInt(), (h * 0.10f).toInt(), (h * 0.30f).toInt(), step * 3)

        // 3. Colonne d'icônes à droite : détecter la chaîne régulière des boutons circulaires (♡ en haut de la pile)
        val railBottom = if (hasBottomNav && tabsBarY != null) (tabsBarY - 14f * dp.density).toInt() else (dp.usableBottomPx - 16f * dp.density).toInt()
        val railTop = (h * 0.48f).toInt()
        val railClusters = detectRightRailClusters(bmp, w, railTop, railBottom.coerceAtLeast(railTop + 60), dp)
        val heartRect = pickHeartFromRailStack(railClusters, h, allowLowerProfile = !hasBottomNav)
        val shortHeartPos = heartRect?.let { Pair(it.centerX().toFloat().coerceIn(w * 0.90f, w * 0.97f), it.centerY().toFloat()) }
        val shortHeartOrange = if (shortHeartPos != null) {
            checkOrangeAt(bmp, shortHeartPos.first.toInt(), shortHeartPos.second.toInt(), dp.shortRadiusX + 6, dp.shortRadiusY + 8, minHits = minOrangeHits)
        } else {
            false
        }

        // 4. Vérifier si on est sur un Profil (bouton Suivre orange centré/gauche ou bouton rouge Bloquer)
        var profileFollowHits = 0
        var profileBlockRedHits = 0
        var followSumX = 0L
        var followSumY = 0L
        var followMinX = Int.MAX_VALUE
        var followMaxX = Int.MIN_VALUE
        var followMinY = Int.MAX_VALUE
        var followMaxY = Int.MIN_VALUE
        if (!hasBottomNav && topWhite > 0.55f) {
            var y = (h * 0.21f).toInt()
            while (y <= (h * 0.42f).toInt()) {
                var x = (w * 0.14f).toInt()
                while (x <= (w * 0.64f).toInt()) {
                    val px = bmp.getPixel(x, y)
                    if (x < w * 0.56f && isAfreeOrange(px)) {
                        profileFollowHits++
                        followSumX += x
                        followSumY += y
                        if (x < followMinX) followMinX = x
                        if (x > followMaxX) followMaxX = x
                        if (y < followMinY) followMinY = y
                        if (y > followMaxY) followMaxY = y
                    }
                    if (x > w * 0.45f && isRedOutline(px)) profileBlockRedHits++
                    x += step * 2
                }
                y += step * 2
            }
        }
        val minFollowSpanW = (18f * dp.density).toInt().coerceAtLeast(12)
        val minFollowSpanH = (8f * dp.density).toInt().coerceAtLeast(6)
        val followMinHits = if (dp.isFloatingWindow) 6 else 12
        val profileFollowPos: Pair<Float, Float>? = if (
            !hasBottomNav && topWhite > 0.55f &&
            profileFollowHits >= followMinHits &&
            (followMaxX - followMinX) >= minFollowSpanW &&
            (followMaxY - followMinY) >= minFollowSpanH
        ) {
            Pair(
                (followSumX.toFloat() / profileFollowHits.toFloat()).coerceIn(w * 0.18f, w * 0.56f),
                (followSumY.toFloat() / profileFollowHits.toFloat()).coerceIn(h * 0.21f, h * 0.42f)
            )
        } else {
            null
        }

        // 5. Détecter les cartes du mur Vidéos + les boutons Play circulaires (▷)
        val contentBottom = if (hasBottomNav && tabsBarY != null) (tabsBarY - 6f * dp.density).toInt() else (dp.usableBottomPx - 8f * dp.density).toInt()
        val videoPlayTargets = if (hasBottomNav && activeMainTab != 0) {
            detectCenteredPlayButtons(bmp, w, h, dp.statusBarPx + 6, contentBottom, dp)
        } else {
            emptyList()
        }
        val videoCards = if (hasBottomNav && activeMainTab != 0 && (midWhite < 0.85f || activeMainTab == 1 || videoPlayTargets.isNotEmpty())) {
            detectVideoFeedCards(bmp, w, h, dp.statusBarPx + 4, contentBottom, dp)
        } else {
            emptyList()
        }
        val topCardHasPlay = videoCards.isNotEmpty() && videoPlayTargets.any {
            it.second >= videoCards[0].top - 8 && it.second <= videoCards[0].bottom + 8
        }
        val isTopCardClipped = videoCards.isNotEmpty() &&
            videoCards[0].top <= (dp.statusBarPx + (14f * dp.density).toInt()) &&
            (!topCardHasPlay || videoCards[0].height() < (w * 0.34f).toInt())

        var measuredPitch = 0f
        if (videoPlayTargets.size >= 2) {
            val p = videoPlayTargets[1].second - videoPlayTargets[0].second
            if (p in (h * 0.20f)..(h * 0.46f)) measuredPitch = p
        }
        if (measuredPitch <= 0f && videoCards.size >= 2) {
            val p = (videoCards[1].top - videoCards[0].top).toFloat()
            if (p in (h * 0.20f)..(h * 0.46f)) measuredPitch = p
        }
        val topCardFp = if (videoCards.isNotEmpty()) extractCardFingerprint(bmp, videoCards[0], w, dp) else null

        // 6. Détecter le bouton J'aime en pilule grise dans le lecteur vidéo (sans barre du bas)
        var videoHeartPos: Pair<Float, Float>? = null
        var videoHeartOrange = false
        if (!hasBottomNav && midWhite >= 0.72f && topWhite < 0.70f) {
            videoHeartPos = detectVideoPlayerHeartPill(bmp, w, h, dp)
            if (videoHeartPos != null) {
                videoHeartOrange = checkOrangeAt(bmp, videoHeartPos.first.toInt(), videoHeartPos.second.toInt(), dp.videoRadiusX, dp.videoRadiusY, minHits = minOrangeHits)
            }
        }

        // 7. Détecter la grille 3x2 sur un Profil + son empreinte visuelle
        val isProfileVisually = !hasBottomNav && topWhite > 0.55f &&
            (profileFollowHits >= 12 || profileBlockRedHits >= 4 || (midWhite < 0.35f && videoHeartPos == null && railClusters.size < 2))
        val profileTiles = if (isProfileVisually) detectProfileGridTiles(bmp, w, h, dp) else emptyList()
        val profileGridFp = if (profileTiles.isNotEmpty()) extractProfileGridFingerprint(bmp, w, h) else null

        // 7b. Détecter l'ouverture accidentelle de la feuille Commentaires (sans barre du bas, corps blanc, flèche orange d'envoi en bas à droite)
        val isCommentsSheetVisually = !hasBottomNav && !isProfileVisually && midWhite >= 0.72f &&
            videoHeartPos == null && hasCommentsSendTriangle(bmp, w, h, dp)

        // 8. Détection du spinner orange centré sur fond blanc (profil ou Loading videos...)
        val hasWhiteSpinner = !isProfileVisually && !isCommentsSheetVisually && videoHeartPos == null && videoPlayTargets.isEmpty() &&
            topWhite >= 0.80f && midWhite >= 0.80f && detectCenterOrangeSpinner(bmp, w, h)

        // 9. Classification finale de l'écran (anti-faux positifs de chargement)
        val screen = when {
            isProfileVisually -> AiScreenType.PROFILE_WALL
            isCommentsSheetVisually -> AiScreenType.COMMENTS_SHEET
            hasWhiteSpinner -> AiScreenType.LOADING_SPLASH
            !hasBottomNav && topWhite >= 0.82f && midWhite >= 0.82f && videoHeartPos == null -> AiScreenType.LOADING_SPLASH
            hasBottomNav && activeMainTab == 1 && videoCards.isEmpty() && videoPlayTargets.isEmpty() && midWhite >= 0.76f -> AiScreenType.LOADING_SPLASH
            !hasBottomNav && midWhite >= 0.72f && (videoHeartPos != null || topWhite < 0.65f) -> AiScreenType.VIDEO_PLAYER
            hasBottomNav && (videoPlayTargets.isNotEmpty() || activeMainTab == 1 || (videoCards.size >= 2 && midWhite > 0.12f)) -> AiScreenType.VIDEOS_FEED
            hasBottomNav && (railClusters.size >= 2 || shortHeartPos != null) -> AiScreenType.SHORTS_FEED
            !hasBottomNav && (railClusters.size >= 2 || shortHeartPos != null) -> AiScreenType.PROFILE_SHORT_PLAYER
            hasBottomNav && topWhite < 0.08f && midWhite < 0.08f -> AiScreenType.LOADING_SPLASH
            hasBottomNav -> AiScreenType.SHORTS_FEED
            topWhite < 0.08f && midWhite < 0.08f -> AiScreenType.LOADING_SPLASH
            else -> AiScreenType.UNKNOWN
        }

        // 10. Détection visuelle dynamique de l'avatar / @pseudo en bas à gauche sur Shorts
        val authorPos = if (screen == AiScreenType.SHORTS_FEED && tabsBarY != null) {
            detectAuthorClusterPos(bmp, w, tabsBarY, dp)
        } else {
            null
        }
        val shortAuthorFp = if (screen == AiScreenType.SHORTS_FEED) {
            extractShortAuthorFingerprint(bmp, w, h, tabsBarY)
        } else {
            null
        }

        val shortTag = when (screen) {
            AiScreenType.SHORTS_FEED -> "S"
            AiScreenType.VIDEOS_FEED -> "V"
            AiScreenType.VIDEO_PLAYER -> "L"
            AiScreenType.PROFILE_WALL -> "P"
            AiScreenType.PROFILE_SHORT_PLAYER -> "PS"
            AiScreenType.COMMENTS_SHEET -> "C"
            AiScreenType.LOADING_SPLASH -> "⏳"
            AiScreenType.UNKNOWN -> "?"
        }

        val note = when (screen) {
            AiScreenType.VIDEOS_FEED -> "VIDÉOS (${videoPlayTargets.size}▶ / ${videoCards.size} cartes)"
            AiScreenType.VIDEO_PLAYER -> if (videoHeartPos != null) "LECTEUR · Pilule ${(videoHeartPos.first * 100 / w).toInt()}%,${(videoHeartPos.second * 100 / h).toInt()}%" else "LECTEUR"
            AiScreenType.PROFILE_WALL -> "PROFIL (${profileTiles.size} tuiles)"
            AiScreenType.SHORTS_FEED -> if (shortHeartPos != null) "SHORTS · Cœur ${(shortHeartPos.first * 100 / w).toInt()}%,${(shortHeartPos.second * 100 / h).toInt()}%" else "SHORTS"
            AiScreenType.PROFILE_SHORT_PLAYER -> if (shortHeartPos != null) "SHORT PROFIL · Cœur ${(shortHeartPos.second * 100 / h).toInt()}%" else "SHORT PROFIL"
            AiScreenType.COMMENTS_SHEET -> "COMMENTAIRES · Retour"
            AiScreenType.LOADING_SPLASH -> "CHARGEMENT"
            AiScreenType.UNKNOWN -> "ANALYSE"
        }

        // 11. Détecter une boîte de notification/erreur centrée par-dessus un écran sombre (ex: "Unable to update the like")
        val popupOkPos = if (screen != AiScreenType.PROFILE_WALL && screen != AiScreenType.LOADING_SPLASH && topWhite < 0.25f && midWhite < 0.35f) {
            detectDarkOverlayPopupOk(bmp, w, h, dp)
        } else {
            null
        }

        val finalTag = if (popupOkPos != null) "!" else shortTag
        val finalNote = if (popupOkPos != null) "POPUP ERREUR · Bouton OK repéré" else note

        return AiScreenAnalysis(
            screen = screen,
            hasBottomNav = hasBottomNav,
            activeMainTab = activeMainTab,
            tabsBarY = tabsBarY,
            shortsTabPos = shortsTabPos,
            videosTabPos = videosTabPos,
            shortHeartPos = shortHeartPos,
            shortHeartOrange = shortHeartOrange,
            shortAuthorFingerprint = shortAuthorFp,
            authorPos = authorPos,
            videoHeartPos = videoHeartPos,
            videoHeartOrange = videoHeartOrange,
            hintOrange = hintOrange,
            videoCards = videoCards,
            videoPlayTargets = videoPlayTargets,
            isTopCardClipped = isTopCardClipped,
            measuredCardPitchPx = measuredPitch,
            topCardFingerprint = topCardFp,
            profileTiles = profileTiles,
            profileGridFingerprint = profileGridFp,
            profileFollowPos = profileFollowPos,
            popupOkPos = popupOkPos,
            shortTag = finalTag,
            confidenceNote = finalNote
        )
    }

    private fun detectDarkOverlayPopupOk(bmp: Bitmap, w: Int, h: Int, dp: DeviceProfile): Pair<Float, Float>? {
        val step = (4f * dp.density).toInt().coerceIn(4, 10)
        // Vérifier que la zone supérieure (10%..28%) est sombre (pas une carte vidéo ni un mur blanc)
        var topTotal = 0
        var topBright = 0
        var ty = (h * 0.10f).toInt()
        while (ty <= (h * 0.28f).toInt()) {
            var tx = (w * 0.14f).toInt()
            while (tx <= (w * 0.84f).toInt()) {
                topTotal++
                val px = bmp.getPixel(tx, ty)
                val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                if (lum >= 85) topBright++
                tx += step * 2
            }
            ty += step * 2
        }
        if (topTotal == 0 || (topBright.toFloat() / topTotal.toFloat()) > 0.14f) return null

        // Chercher une boîte rectangulaire plus claire/grise/blanche centrée dans y = 32%..72%
        val sx = (w * 0.18f).toInt()
        val ex = (w * 0.68f).toInt()
        val xStep = ((ex - sx) / 8).coerceAtLeast(16)
        val yStep = (4f * dp.density).toInt().coerceIn(5, 12)
        var inBox = false
        var boxTop = 0
        var lastBoxY = 0
        var bestTop = 0
        var bestBottom = 0
        var y = (h * 0.32f).toInt()
        val yLimit = (h * 0.72f).toInt()

        while (y <= yLimit) {
            var total = 0
            var cardHits = 0
            var x = sx
            while (x <= ex) {
                total++
                val px = bmp.getPixel(x, y)
                val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                if (lum >= 82 && !isAfreeOrange(px)) cardHits++
                x += xStep
            }
            val isDialogRow = total > 0 && (cardHits.toFloat() / total.toFloat()) >= 0.72f
            if (isDialogRow) {
                if (!inBox) {
                    inBox = true
                    boxTop = y
                }
                lastBoxY = y
            } else if (inBox && (y - lastBoxY) > (10f * dp.density).toInt()) {
                val span = lastBoxY - boxTop
                if (span in (h * 0.11f).toInt()..(h * 0.38f).toInt() && span > (bestBottom - bestTop)) {
                    bestTop = boxTop
                    bestBottom = lastBoxY
                }
                inBox = false
            }
            y += yStep
        }
        if (inBox) {
            val span = lastBoxY - boxTop
            if (span in (h * 0.11f).toInt()..(h * 0.38f).toInt() && span > (bestBottom - bestTop)) {
                bestTop = boxTop
                bestBottom = lastBoxY
            }
        }
        if (bestBottom <= bestTop) return null

        // Mesurer les bords gauche/droit exacts de la boîte au milieu vertical
        val midY = ((bestTop + bestBottom) / 2).coerceIn(0, bmp.height - 1)
        var boxLeft = -1
        var boxRight = -1
        var hx = (w * 0.03f).toInt()
        while (hx <= (w * 0.90f).toInt()) {
            val px = bmp.getPixel(hx, midY)
            val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
            if (lum >= 82 && !isAfreeOrange(px)) {
                if (boxLeft == -1) boxLeft = hx
                boxRight = hx
            }
            hx += 4
        }
        if (boxLeft == -1 || (boxRight - boxLeft) < (w * 0.44f).toInt()) return null

        val boxW = (boxRight - boxLeft).toFloat()
        val boxH = (bestBottom - bestTop).toFloat()
        val okX = (boxRight - boxW * 0.14f).coerceIn(w * 0.45f, w * 0.88f)
        val okY = (bestBottom - boxH * 0.14f).coerceIn(h * 0.36f, h * 0.72f)
        return Pair(okX, okY)
    }

    private fun detectCenterOrangeSpinner(bmp: Bitmap, w: Int, h: Int): Boolean {
        val sx = (w * 0.43f).toInt().coerceIn(0, bmp.width - 1)
        val ex = (w * 0.57f).toInt().coerceIn(sx, bmp.width - 1)
        val sy = (h * 0.34f).toInt().coerceIn(0, bmp.height - 1)
        val ey = (h * 0.60f).toInt().coerceIn(sy, bmp.height - 1)
        var orangeHits = 0
        var total = 0
        var white = 0
        var y = sy
        while (y <= ey) {
            var x = sx
            while (x <= ex) {
                total++
                val px = bmp.getPixel(x, y)
                if (isAfreeOrange(px)) orangeHits++
                else if (isWhite(px)) white++
                x += 3
            }
            y += 3
        }
        return orangeHits in 3..260 && total > 0 && (white.toFloat() / total.toFloat()) >= 0.72f
    }

    private fun detectCenteredPlayButtons(
        bmp: Bitmap,
        w: Int,
        h: Int,
        yStart: Int,
        yEnd: Int,
        dp: DeviceProfile
    ): List<Pair<Float, Float>> {
        val sx = (w * 0.45f).toInt().coerceIn(0, bmp.width - 1)
        val ex = (w * 0.55f).toInt().coerceIn(sx, bmp.width - 1)
        val xStep = if (dp.isFloatingWindow) 2 else 3
        val yStep = if (dp.isFloatingWindow) 2 else 3
        val bandRows = ArrayList<Pair<Int, Int>>() // y, sumX/count
        var y = yStart.coerceIn(0, bmp.height - 1)
        val limitY = yEnd.coerceIn(y, bmp.height - 1)

        while (y <= limitY) {
            var darkHits = 0
            var brightHits = 0
            var sumX = 0
            var x = sx
            while (x <= ex) {
                val px = bmp.getPixel(x, y)
                if (isPlayCircleDark(px)) {
                    darkHits++
                    sumX += x
                } else {
                    val pr = Color.red(px)
                    val pg = Color.green(px)
                    val pb = Color.blue(px)
                    if (pr >= 210 && pg >= 210 && pb >= 210) {
                        brightHits++
                    }
                }
                x += xStep
            }
            // Cercle gris foncé centré contenant éventuellement le triangle blanc ▷
            val reqDark = if (dp.isFloatingWindow) 2 else 4
            val reqSum = if (dp.isFloatingWindow) 4 else 6
            if (darkHits >= reqDark && (darkHits + brightHits) >= reqSum) {
                bandRows.add(Pair(y, sumX / darkHits))
            }
            y += yStep
        }

        if (bandRows.isEmpty()) return emptyList()
        val maxGap = (7f * dp.density).toInt().coerceAtLeast(if (dp.isFloatingWindow) 5 else 10)
        val minSpan = (14f * dp.density).toInt().coerceAtLeast(if (dp.isFloatingWindow) 10 else 24)
        val maxSpan = (54f * dp.density).toInt().coerceAtLeast(if (dp.isFloatingWindow) 48 else 110)

        val out = ArrayList<Pair<Float, Float>>()
        var cStart = bandRows[0].first
        var cPrev = bandRows[0].first
        var cxSum = bandRows[0].second
        var cxCount = 1

        fun commitCluster() {
            val span = cPrev - cStart
            if (span in minSpan..maxSpan) {
                val avgX = (cxSum.toFloat() / cxCount.toFloat()).coerceIn(w * 0.44f, w * 0.56f)
                val centerY = ((cStart + cPrev) / 2f).coerceIn(yStart.toFloat(), yEnd.toFloat())
                if (out.none { abs(it.second - centerY) < h * 0.14f }) {
                    out.add(Pair(avgX, centerY))
                }
            }
        }

        for (i in 1 until bandRows.size) {
            val ry = bandRows[i].first
            val rx = bandRows[i].second
            if (ry - cPrev <= maxGap) {
                cPrev = ry
                cxSum += rx
                cxCount++
            } else {
                commitCluster()
                cStart = ry
                cPrev = ry
                cxSum = rx
                cxCount = 1
            }
        }
        commitCluster()
        return out
    }

    private fun sampleWhiteRatio(bmp: Bitmap, x1: Int, x2: Int, y1: Int, y2: Int, step: Int): Float {
        var total = 0
        var white = 0
        val sy = y1.coerceIn(0, bmp.height - 1)
        val ey = y2.coerceIn(sy, bmp.height - 1)
        val sx = x1.coerceIn(0, bmp.width - 1)
        val ex = x2.coerceIn(sx, bmp.width - 1)
        var y = sy
        while (y <= ey) {
            var x = sx
            while (x <= ex) {
                total++
                if (isWhite(bmp.getPixel(x, y))) white++
                x += step
            }
            y += step
        }
        return if (total == 0) 0f else white.toFloat() / total.toFloat()
    }

    private fun hasCommentsSendTriangle(bmp: Bitmap, w: Int, h: Int, dp: DeviceProfile): Boolean {
        val sx = (w * 0.85f).toInt().coerceIn(0, bmp.width - 1)
        val ex = (w * 0.96f).toInt().coerceIn(sx, bmp.width - 1)
        val sy = (dp.usableBottomPx - (72f * dp.density).toInt()).coerceIn((h * 0.82f).toInt(), bmp.height - 1)
        val ey = (dp.usableBottomPx - 4).coerceIn(sy, bmp.height - 1)
        var orangeHits = 0
        var y = sy
        while (y <= ey) {
            var x = sx
            while (x <= ex) {
                if (isAfreeOrange(bmp.getPixel(x, y))) {
                    orangeHits++
                    if (orangeHits >= 10) return true
                }
                x += 3
            }
            y += 3
        }
        return false
    }

    private fun detectRightRailClusters(
        bmp: Bitmap,
        w: Int,
        yStart: Int,
        yEnd: Int,
        dp: DeviceProfile
    ): List<Rect> {
        val sx = (w * 0.890f).toInt().coerceIn(0, bmp.width - 1)
        val ex = (w * 0.975f).toInt().coerceIn(sx, bmp.width - 1)
        val step = (2f * dp.density).toInt().coerceIn(2, 4)
        val rowData = ArrayList<Pair<Int, Int>>() // y, centroidX
        var y = yStart.coerceIn(0, bmp.height - 1)
        val limitY = yEnd.coerceIn(y, bmp.height - 1)
        while (y <= limitY) {
            var brightCount = 0
            var sumX = 0
            var x = sx
            while (x <= ex) {
                if (isBrightIcon(bmp.getPixel(x, y))) {
                    brightCount++
                    sumX += x
                }
                x += step
            }
            if (brightCount in 1..24) {
                rowData.add(Pair(y, sumX / brightCount))
            }
            y += step
        }
        if (rowData.isEmpty()) return emptyList()

        val maxGap = (12f * dp.density).toInt().coerceAtLeast(if (dp.isFloatingWindow) 8 else 22)
        val minSpan = (5f * dp.density).toInt().coerceIn(if (dp.isFloatingWindow) 4 else 8, 14)
        val maxSpan = (55f * dp.density).toInt().coerceAtLeast(if (dp.isFloatingWindow) 48 else 110)
        val clusters = ArrayList<Rect>()
        var cStart = rowData[0].first
        var cPrev = rowData[0].first
        var cxSum = rowData[0].second
        var cxCount = 1

        for (i in 1 until rowData.size) {
            val cy = rowData[i].first
            val cx = rowData[i].second
            if (cy - cPrev <= maxGap) {
                cPrev = cy
                cxSum += cx
                cxCount++
            } else {
                val span = cPrev - cStart
                if (span in minSpan..maxSpan) {
                    val avgX = (cxSum / cxCount).coerceIn(sx + 6, ex - 6)
                    clusters.add(Rect(avgX - 18, cStart, avgX + 18, cPrev))
                }
                cStart = cy
                cPrev = cy
                cxSum = cx
                cxCount = 1
            }
        }
        val lastSpan = cPrev - cStart
        if (lastSpan in minSpan..maxSpan) {
            val avgX = (cxSum / cxCount).coerceIn(sx + 6, ex - 6)
            clusters.add(Rect(avgX - 18, cStart, avgX + 18, cPrev))
        }
        return clusters
    }

    private fun pickHeartFromRailStack(
        clusters: List<Rect>,
        h: Int,
        allowLowerProfile: Boolean = false
    ): Rect? {
        if (clusters.isEmpty()) return null
        val maxHeartRatio = if (allowLowerProfile) 0.77f else 0.69f
        val inBand = clusters.filter { it.centerY() in (h * 0.48f).toInt()..(h * 0.86f).toInt() }
        if (inBand.isEmpty()) return null
        if (inBand.size == 1) {
            val single = inBand[0]
            // Rejeter tout bouton isolé trop bas (💬 Commentaires / ↗ Partager)
            return if (single.centerY() in (h * 0.51f).toInt()..(h * (if (allowLowerProfile) 0.75f else 0.67f)).toInt()) single else null
        }
        // Remonter depuis le bouton du bas le long de la pile régulière (espacement ~3.8%..11% de h)
        val minStep = (h * 0.038f).toInt()
        val maxStep = (h * 0.11f).toInt()
        var topIdx = inBand.lastIndex
        var steps = 0
        for (i in inBand.lastIndex - 1 downTo 0) {
            val dy = inBand[topIdx].centerY() - inBand[i].centerY()
            if (dy in minStep..maxStep && steps < 4) {
                topIdx = i
                steps++
            } else if (dy > maxStep) {
                break
            }
        }
        val candidate = inBand[topIdx]
        return if (candidate.centerY() in (h * 0.50f).toInt()..(h * maxHeartRatio).toInt()) {
            candidate
        } else {
            inBand.firstOrNull { it.centerY() in (h * 0.50f).toInt()..(h * (maxHeartRatio - 0.01f)).toInt() }
        }
    }

    private fun detectAuthorClusterPos(bmp: Bitmap, w: Int, tabsBarY: Float, dp: DeviceProfile): Pair<Float, Float> {
        val yMin = (tabsBarY - 122f * dp.density).toInt().coerceAtLeast((bmp.height * 0.68f).toInt())
        val yMax = (tabsBarY - 26f * dp.density).toInt().coerceAtLeast(yMin + 10)
        val xMin = (w * 0.03f).toInt()
        val xMax = (w * 0.40f).toInt()
        val step = 3

        // Chercher la bande horizontale de l'avatar + @pseudo (au-dessus de la ligne du titre)
        var bestBandY = (tabsBarY - 62f * dp.density)
        var bestScore = 0
        var y = yMin
        while (y <= yMax) {
            var bright = 0
            var x = xMin
            while (x <= xMax) {
                if (isBrightIcon(bmp.getPixel(x, y))) bright++
                x += step
            }
            if (bright > bestScore && y <= tabsBarY - 38f * dp.density) {
                bestScore = bright
                bestBandY = y.toFloat()
            }
            y += step
        }
        return Pair(w * 0.155f, bestBandY.coerceIn(bmp.height * 0.72f, tabsBarY - 30f))
    }

    private fun detectVideoFeedCards(
        bmp: Bitmap,
        w: Int,
        h: Int,
        yStart: Int,
        yEnd: Int,
        dp: DeviceProfile
    ): List<Rect> {
        // Échantillonner uniquement à gauche/centre (12%..62%) pour ignorer le bouton flottant GO/STOP à droite
        val sx = (w * 0.12f).toInt()
        val ex = (w * 0.62f).toInt()
        val xStep = ((ex - sx) / 8).coerceAtLeast(16)
        val yStep = (4f * dp.density).toInt().coerceIn(6, 14)

        val cards = ArrayList<Rect>()
        var inCard = false
        var cardTop = 0
        var lastMediaY = 0
        val minTopCardH = (h * 0.07f).toInt()
        val minNormalCardH = (h * 0.13f).toInt()
        val maxCardH = (h * 0.42f).toInt()
        val whiteBreakTol = (12f * dp.density).toInt()

        var y = yStart.coerceIn(0, bmp.height - 1)
        val limitY = yEnd.coerceIn(y, bmp.height - 1)
        while (y <= limitY) {
            var total = 0
            var white = 0
            var x = sx
            while (x <= ex) {
                total++
                if (isWhite(bmp.getPixel(x, y))) white++
                x += xStep
            }
            val isMediaRow = white <= (total * 0.45f)
            if (isMediaRow) {
                if (!inCard) {
                    inCard = true
                    cardTop = y
                }
                lastMediaY = y
            } else if (inCard && (y - lastMediaY) > whiteBreakTol) {
                val cardH = lastMediaY - cardTop
                val reqMinH = if (cards.isEmpty() && cardTop <= yStart + 18) minTopCardH else minNormalCardH
                if (cardH in reqMinH..maxCardH) {
                    cards.add(Rect((w * 0.04f).toInt(), cardTop, (w * 0.96f).toInt(), lastMediaY))
                }
                inCard = false
            }
            y += yStep
        }
        if (inCard) {
            val cardH = lastMediaY - cardTop
            if (cardH in minNormalCardH..maxCardH) {
                cards.add(Rect((w * 0.04f).toInt(), cardTop, (w * 0.96f).toInt(), lastMediaY))
            }
        }
        return cards
    }

    private fun extractCardFingerprint(bmp: Bitmap, cardRect: Rect, w: Int, dp: DeviceProfile): IntArray {
        // 100% sans photo : échantillonner UNIQUEMENT la zone texte (titre + @auteur + mentions j'aime) sous la carte grise
        val metaTop = (cardRect.bottom + 4).coerceIn(0, bmp.height - 1)
        val metaBottom = (cardRect.bottom + (58f * dp.density).toInt()).coerceIn(metaTop + 6, bmp.height - 1)
        val out = IntArray(36)
        var idx = 0
        for (ry in 0 until 3) {
            val y = (metaTop + (metaBottom - metaTop) * (ry + 0.5f) / 3f).toInt().coerceIn(0, bmp.height - 1)
            for (cx in 0 until 12) {
                val x = (w * (0.04f + 0.055f * cx)).toInt().coerceIn(0, bmp.width - 1)
                val px = bmp.getPixel(x, y)
                out[idx++] = (Color.red(px) * 3 + Color.green(px) * 4 + Color.blue(px) * 2) / 9
            }
        }
        return out
    }

    private fun extractShortAuthorFingerprint(bmp: Bitmap, w: Int, h: Int, tabsBarY: Float?): IntArray {
        val out = IntArray(24)
        var idx = 0
        val yBase = (tabsBarY ?: (h * 0.88f)).toInt()
        val yMin = (yBase - (h * 0.14f).toInt()).coerceIn(0, bmp.height - 1)
        val yMax = (yBase - (h * 0.03f).toInt()).coerceIn(yMin + 4, bmp.height - 1)
        for (ry in 0 until 3) {
            val y = (yMin + (yMax - yMin) * (ry + 0.5f) / 3f).toInt().coerceIn(0, bmp.height - 1)
            for (cx in 0 until 8) {
                val x = (w * (0.05f + 0.075f * cx)).toInt().coerceIn(0, bmp.width - 1)
                val px = bmp.getPixel(x, y)
                out[idx++] = (Color.red(px) * 3 + Color.green(px) * 4 + Color.blue(px) * 2) / 9
            }
        }
        return out
    }

    private fun findPillBandInRange(
        bmp: Bitmap,
        w: Int,
        h: Int,
        dp: DeviceProfile,
        orangeOnly: Boolean
    ): Pair<Float, Float>? {
        val yStart = (h * 0.37f).toInt().coerceIn(0, bmp.height - 1)
        val yEnd = (h * 0.68f).toInt().coerceIn(yStart, bmp.height - 1)
        val scanLeft = (w * 0.04f).toInt()
        val scanRight = (w * 0.92f).toInt()
        val step = (3f * dp.density).toInt().coerceIn(2, 5)
        val minPillW = (20f * dp.density).toInt().coerceAtLeast(10)
        val maxPillW = (w * 0.42f).toInt()
        val wideBoxW = (w * 0.46f).toInt()
        val maxGapPx = if (orangeOnly) (8f * dp.density).toInt().coerceAtLeast(4) else (12f * dp.density).toInt().coerceAtLeast(6)

        val rowMatches = ArrayList<Triple<Int, Int, Int>>() // y, left, right
        var y = yStart
        while (y <= yEnd) {
            var runStart = -1
            var runLast = -1
            var hasWideCommentBox = false
            var bestRowPillLeft = -1
            var bestRowPillRight = -1

            var x = scanLeft
            while (x <= scanRight) {
                val px = bmp.getPixel(x, y)
                val isPillPx = if (orangeOnly) isAfreeOrange(px) else isGrayPill(px)
                if (isPillPx) {
                    if (runStart == -1) runStart = x
                    runLast = x
                } else if (runStart != -1 && (x - runLast) > maxGapPx) {
                    val runW = runLast - runStart
                    if (!orangeOnly && runW > wideBoxW) {
                        hasWideCommentBox = true
                        break
                    }
                    val cx = (runStart + runLast) / 2
                    if (runW in minPillW..maxPillW && cx in (w * 0.16f).toInt()..(w * 0.50f).toInt() && bestRowPillLeft == -1) {
                        bestRowPillLeft = runStart
                        bestRowPillRight = runLast
                    }
                    runStart = -1
                }
                x += step
            }
            if (!hasWideCommentBox && runStart != -1) {
                val runW = runLast - runStart
                if (!orangeOnly && runW > wideBoxW) {
                    hasWideCommentBox = true
                } else {
                    val cx = (runStart + runLast) / 2
                    if (runW in minPillW..maxPillW && cx in (w * 0.16f).toInt()..(w * 0.50f).toInt() && bestRowPillLeft == -1) {
                        bestRowPillLeft = runStart
                        bestRowPillRight = runLast
                    }
                }
            }

            if (!hasWideCommentBox && bestRowPillLeft != -1) {
                rowMatches.add(Triple(y, bestRowPillLeft, bestRowPillRight))
            }
            y += step
        }

        if (rowMatches.isEmpty()) return null

        val minBandSpan = (10f * dp.density).toInt().coerceAtLeast(6)
        val maxBandGap = (12f * dp.density).toInt().coerceAtLeast(6)
        val bands = ArrayList<List<Triple<Int, Int, Int>>>()
        var current = ArrayList<Triple<Int, Int, Int>>()
        current.add(rowMatches[0])
        for (i in 1 until rowMatches.size) {
            if (rowMatches[i].first - rowMatches[i - 1].first <= maxBandGap) {
                current.add(rowMatches[i])
            } else {
                if (current.last().first - current.first().first >= minBandSpan) bands.add(current)
                current = ArrayList()
                current.add(rowMatches[i])
            }
        }
        if (current.last().first - current.first().first >= minBandSpan) bands.add(current)

        val chosenBand = bands.firstOrNull {
            val midY = (it.first().first + it.last().first) / 2
            midY in (h * 0.40f).toInt()..(h * 0.62f).toInt()
        } ?: bands.firstOrNull() ?: return null

        val midEntry = chosenBand[chosenBand.size / 2]
        val centerY = (chosenBand.first().first + chosenBand.last().first) / 2f
        val centerX = ((midEntry.second + midEntry.third) / 2f).coerceIn(w * 0.20f, w * 0.48f)
        return Pair(centerX, centerY)
    }

    private fun detectVideoPlayerHeartPill(bmp: Bitmap, w: Int, h: Int, dp: DeviceProfile): Pair<Float, Float>? {
        // Chercher d'abord une pilule strictement orange (évite la fusion horizontale avec 💬/↗/⚑)
        return findPillBandInRange(bmp, w, h, dp, orangeOnly = true)
            ?: findPillBandInRange(bmp, w, h, dp, orangeOnly = false)
    }

    private fun detectProfileGridTiles(bmp: Bitmap, w: Int, h: Int, dp: DeviceProfile): List<Pair<Float, Float>> {
        val yStart = (h * 0.44f).toInt().coerceIn(0, bmp.height - 1)
        val yEnd = (dp.usableBottomPx - 8).coerceIn(yStart + 40, bmp.height - 1)
        val step = (4f * dp.density).toInt().coerceIn(5, 12)
        val colSamplesX = arrayOf(
            intArrayOf((w * 0.10f).toInt(), (w * 0.18f).toInt(), (w * 0.26f).toInt()),
            intArrayOf((w * 0.42f).toInt(), (w * 0.50f).toInt(), (w * 0.58f).toInt()),
            intArrayOf((w * 0.74f).toInt(), (w * 0.82f).toInt(), (w * 0.90f).toInt())
        )
        val colCentersX = floatArrayOf(0.17f, 0.50f, 0.83f)

        val rows = ArrayList<Pair<Int, Int>>()
        var inRow = false
        var rowTop = 0
        var lastContent = 0
        val minRowH = (h * 0.13f).toInt()
        var y = yStart
        while (y <= yEnd) {
            var nonWhiteCols = 0
            for (c in 0 until 3) {
                var colNonWhite = 0
                for (cx in colSamplesX[c]) {
                    if (!isWhite(bmp.getPixel(cx, y))) colNonWhite++
                }
                if (colNonWhite >= 2) nonWhiteCols++
            }
            if (nonWhiteCols >= 1) {
                if (!inRow) {
                    inRow = true
                    rowTop = y
                }
                lastContent = y
            } else if (inRow && (y - lastContent) > (4f * dp.density).toInt()) {
                if (lastContent - rowTop >= minRowH) {
                    rows.add(Pair(rowTop, lastContent))
                }
                inRow = false
            }
            y += step
        }
        if (inRow && lastContent - rowTop >= minRowH) {
            rows.add(Pair(rowTop, lastContent))
        }

        if (rows.isEmpty()) return emptyList()

        // Ajouter UNIQUEMENT les tuiles réellement présentes colonne par colonne (jamais de rangée fictive)
        val tiles = ArrayList<Pair<Float, Float>>()
        for (rIdx in 0 until minOf(rows.size, 2)) {
            val rowBand = rows[rIdx]
            val rowCenterY = (rowBand.first + rowBand.second) / 2f
            for (c in 0 until 3) {
                var totalSteps = 0
                var filledSteps = 0
                var sy = rowBand.first
                while (sy <= rowBand.second) {
                    totalSteps++
                    var colHits = 0
                    for (cx in colSamplesX[c]) {
                        if (!isWhite(bmp.getPixel(cx, sy))) colHits++
                    }
                    if (colHits >= 2) filledSteps++
                    sy += step * 2
                }
                if (totalSteps > 0 && (filledSteps.toFloat() / totalSteps.toFloat()) >= 0.42f) {
                    tiles.add(Pair(w * colCentersX[c], rowCenterY))
                }
            }
        }
        return tiles
    }

    private fun extractProfileGridFingerprint(bmp: Bitmap, w: Int, h: Int): IntArray {
        val out = IntArray(24)
        var idx = 0
        // Échantillonner les bandes de titres / légendes sous chaque ligne de tuiles (fiable même quand VPN bloque les miniatures)
        val bands = floatArrayOf(0.45f, 0.56f, 0.71f, 0.83f)
        for (r in 0 until 4) {
            val y = (h * bands[r]).toInt().coerceIn(0, bmp.height - 1)
            for (c in 0 until 6) {
                val x = (w * (0.07f + 0.165f * c)).toInt().coerceIn(0, bmp.width - 1)
                val px = bmp.getPixel(x, y)
                out[idx++] = (Color.red(px) * 3 + Color.green(px) * 4 + Color.blue(px) * 2) / 9
            }
        }
        return out
    }
}
