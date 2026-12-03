package com.fort.afreemax

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class DeviceProfile(
    val brandLabel: String,
    val widthPx: Int,
    val heightPx: Int,
    val density: Float,
    val densityDpi: Int,
    val statusBarPx: Int,
    val navBarPx: Int,
    val usableBottomPx: Int,
    val touchSlopPx: Int,
    val isGestureNav: Boolean,
    val isFloatingWindow: Boolean,
    val isLandscape: Boolean,
    val shortLikeX: Int,
    val shortLikeY: Int,
    val videoLikeX: Int,
    val videoLikeY: Int,
    val shortsTabX: Int,
    val shortsTabY: Int,
    val videosTabX: Int,
    val videosTabY: Int,
    val videoCardX: Int,
    val videoCardY: Int,
    val authorX: Int,
    val authorY: Int,
    val profileRow1Y: Int,
    val profileRow2Y: Int,
    val minWaitMs: Long,
    val maxWaitMs: Long,
    val postLikeDelayMs: Long,
    val playerLoadDelayMs: Long,
    val shortRadiusX: Int,
    val shortRadiusY: Int,
    val videoRadiusX: Int,
    val videoRadiusY: Int,
    val nodeNearTolerancePx: Int
) {
    fun summaryLabel(): String {
        val navMode = if (isGestureNav) "Gestes" else "3 boutons"
        val modeTag = when {
            isFloatingWindow -> "Flottant"
            isLandscape -> "Paysage"
            else -> "Portrait"
        }
        return "$brandLabel · ${widthPx}×${heightPx} · $modeTag ($navMode)"
    }

    companion object {
        fun fullScreenMetrics(ctx: Context): Pair<Int, Int> {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = ctx.resources.displayMetrics
            var w = dm.widthPixels.coerceAtLeast(320)
            var h = dm.heightPixels.coerceAtLeast(320)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val b = wm.currentWindowMetrics.bounds
                    if (b.width() > 0 && b.height() > 0) {
                        w = b.width()
                        h = b.height()
                    }
                } catch (_: Exception) {
                }
            } else {
                try {
                    val realDm = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay.getRealMetrics(realDm)
                    if (realDm.widthPixels > 0 && realDm.heightPixels > 0) {
                        w = realDm.widthPixels
                        h = realDm.heightPixels
                    }
                } catch (_: Exception) {
                }
            }
            return Pair(w, h)
        }

        fun detect(ctx: Context): DeviceProfile = buildProfile(ctx, null, false)

        fun forBounds(ctx: Context, winRect: Rect, isFloating: Boolean): DeviceProfile =
            buildProfile(ctx, winRect, isFloating)

        private fun buildProfile(ctx: Context, winRect: Rect?, isFloating: Boolean): DeviceProfile {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = ctx.resources.displayMetrics
            val rawDensity = dm.density.coerceAtLeast(1f)
            val densityDpi = dm.densityDpi.coerceAtLeast(160)

            var screenW = dm.widthPixels.coerceAtLeast(320)
            var screenH = dm.heightPixels.coerceAtLeast(320)
            var statusBarPx = getResDimenPx(ctx, "status_bar_height", (26f * rawDensity).roundToInt())
            var navBarPx = 0

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val metrics = wm.currentWindowMetrics
                    screenW = metrics.bounds.width().coerceAtLeast(320)
                    screenH = metrics.bounds.height().coerceAtLeast(320)
                    val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                        WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                    )
                    if (insets.top > 0) statusBarPx = insets.top
                    navBarPx = insets.bottom.coerceAtLeast(0)
                } catch (_: Exception) {
                }
            } else {
                try {
                    val realDm = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay.getRealMetrics(realDm)
                    if (realDm.widthPixels > 0 && realDm.heightPixels > 0) {
                        screenW = realDm.widthPixels
                        screenH = realDm.heightPixels
                    }
                    val diffH = (screenH - dm.heightPixels).coerceAtLeast(0)
                    navBarPx = if (diffH > (18f * rawDensity).roundToInt()) {
                        diffH
                    } else {
                        getResDimenPx(ctx, "navigation_bar_height", (42f * rawDensity).roundToInt())
                    }
                } catch (_: Exception) {
                }
            }

            val useFloating = isFloating && winRect != null && winRect.width() >= 140 && winRect.height() >= 180
            val widthPx = if (useFloating) winRect!!.width() else screenW
            val heightPx = if (useFloating) winRect!!.height() else screenH
            val isLandscape = widthPx > heightPx

            val floatScale = if (useFloating) {
                (min(widthPx, heightPx).toFloat() / min(screenW, screenH).coerceAtLeast(1).toFloat()).coerceIn(0.30f, 1.0f)
            } else {
                1.0f
            }
            val density = (rawDensity * floatScale).coerceAtLeast(0.75f)
            val isGestureNav = !useFloating && navBarPx < (28f * rawDensity)
            val effectiveStatusPx = if (useFloating) 0 else statusBarPx
            val effectiveNavPx = if (useFloating) 0 else navBarPx
            val usableBottomPx = if (useFloating) {
                heightPx
            } else {
                (heightPx - effectiveNavPx).coerceIn((heightPx * 0.78f).toInt(), heightPx)
            }
            val usableH = (usableBottomPx - effectiveStatusPx).coerceAtLeast(200)
            val widthDp = widthPx / density
            val aspect = heightPx.toFloat() / max(1, widthPx).toFloat()

            val mfg = (Build.MANUFACTURER ?: "").lowercase()
            val brand = (Build.BRAND ?: "").lowercase()
            val model = (Build.MODEL ?: "").trim()

            val family = when {
                mfg.contains("xiaomi") || mfg.contains("redmi") || mfg.contains("poco") ||
                    brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> "Xiaomi/Redmi"
                mfg.contains("samsung") || brand.contains("samsung") -> "Samsung"
                mfg.contains("tecno") || mfg.contains("infinix") || mfg.contains("itel") ||
                    brand.contains("tecno") || brand.contains("infinix") || brand.contains("itel") -> "Tecno/Infinix"
                mfg.contains("oppo") || mfg.contains("realme") || mfg.contains("oneplus") ||
                    brand.contains("oppo") || brand.contains("realme") || brand.contains("oneplus") -> "Oppo/Realme"
                mfg.contains("vivo") || mfg.contains("iqoo") || brand.contains("vivo") -> "Vivo"
                mfg.contains("huawei") || mfg.contains("honor") || brand.contains("huawei") || brand.contains("honor") -> "Huawei/Honor"
                else -> (Build.MANUFACTURER ?: "Android").replaceFirstChar { it.uppercase() }
            }
            val brandLabel = if (model.isNotEmpty() && !model.equals(family, ignoreCase = true)) {
                val shortModel = if (model.length > 16) model.take(16) else model
                "$family ($shortModel)"
            } else {
                family
            }

            val isBudgetDpi = densityDpi <= 320 || family == "Tecno/Infinix"
            val minWait = if (isBudgetDpi) 100L else 80L
            val maxWait = if (isBudgetDpi) 190L else 160L
            val postLike = 240L
            val playerLoad = when {
                isBudgetDpi -> 440L
                family == "Xiaomi/Redmi" -> 380L
                else -> 340L
            }

            val shortLikeX = if (widthDp <= 360f) 93 else 94
            val shortBottomOffset = if (aspect >= 2.0f) usableH * 0.335f else usableH * 0.350f
            val shortLikeY = ((usableBottomPx - shortBottomOffset) * 100f / heightPx).roundToInt().coerceIn(55, 72)

            val bottomTabsY = ((usableBottomPx - (46f * density)) * 100f / heightPx).roundToInt().coerceIn(83, 94)
            val authorX = if (widthDp <= 360f) 16 else 14
            val authorY = ((usableBottomPx - (94f * density)) * 100f / heightPx).roundToInt().coerceIn(76, 89)

            val videoCardY = ((effectiveStatusPx + widthPx * 0.24f) * 100f / heightPx).roundToInt().coerceIn(13, 25)
            val videoLikeX = if (widthDp <= 360f) 37 else 35
            val videoLikeY = ((effectiveStatusPx + widthPx * 0.5625f + 132f * density) * 100f / heightPx).roundToInt().coerceIn(38, 58)

            val tileH = (widthPx / 3f) * 1.55f
            val gridTop = effectiveStatusPx + (246f * density)
            val profileRow1Y = ((gridTop + tileH * 0.50f) * 100f / heightPx).roundToInt().coerceIn(45, 62)
            val profileRow2Y = ((gridTop + tileH * 1.50f) * 100f / heightPx).roundToInt().coerceIn(66, 86)

            val baseTouchSlop = try {
                ViewConfiguration.get(ctx).scaledTouchSlop.coerceIn(12, 64)
            } catch (_: Exception) {
                (8f * rawDensity).roundToInt().coerceIn(12, 48)
            }
            val touchSlop = (baseTouchSlop * floatScale).roundToInt().coerceIn(6, 64)

            return DeviceProfile(
                brandLabel = brandLabel,
                widthPx = widthPx,
                heightPx = heightPx,
                density = density,
                densityDpi = densityDpi,
                statusBarPx = effectiveStatusPx,
                navBarPx = effectiveNavPx,
                usableBottomPx = usableBottomPx,
                touchSlopPx = touchSlop,
                isGestureNav = isGestureNav,
                isFloatingWindow = useFloating,
                isLandscape = isLandscape,
                shortLikeX = shortLikeX,
                shortLikeY = shortLikeY,
                videoLikeX = videoLikeX,
                videoLikeY = videoLikeY,
                shortsTabX = 17,
                shortsTabY = bottomTabsY,
                videosTabX = 50,
                videosTabY = bottomTabsY,
                videoCardX = 50,
                videoCardY = videoCardY,
                authorX = authorX,
                authorY = authorY,
                profileRow1Y = profileRow1Y,
                profileRow2Y = profileRow2Y,
                minWaitMs = minWait,
                maxWaitMs = maxWait,
                postLikeDelayMs = postLike,
                playerLoadDelayMs = playerLoad,
                shortRadiusX = (15f * density).roundToInt().coerceIn(12, 64),
                shortRadiusY = (18f * density).roundToInt().coerceIn(12, 72),
                videoRadiusX = (21f * density).roundToInt().coerceIn(16, 84),
                videoRadiusY = (19f * density).roundToInt().coerceIn(14, 78),
                nodeNearTolerancePx = (32f * density).roundToInt().coerceIn(22, 130)
            )
        }

        private fun getResDimenPx(ctx: Context, name: String, fallback: Int): Int {
            return try {
                val resId = ctx.resources.getIdentifier(name, "dimen", "android")
                if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else fallback
            } catch (_: Exception) {
                fallback
            }
        }
    }
}
