package com.fort.afreemax

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.max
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
        return "$brandLabel · ${widthPx}×${heightPx} · ${densityDpi} DPI ($navMode)"
    }

    companion object {
        fun detect(ctx: Context): DeviceProfile {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val dm = ctx.resources.displayMetrics
            val density = dm.density.coerceAtLeast(1f)
            val densityDpi = dm.densityDpi.coerceAtLeast(160)

            var widthPx = dm.widthPixels
            var heightPx = dm.heightPixels
            var statusBarPx = getResDimenPx(ctx, "status_bar_height", (26f * density).roundToInt())
            var navBarPx = 0

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    val metrics = wm.currentWindowMetrics
                    widthPx = metrics.bounds.width().coerceAtLeast(320)
                    heightPx = metrics.bounds.height().coerceAtLeast(480)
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
                        widthPx = realDm.widthPixels
                        heightPx = realDm.heightPixels
                    }
                    val diffH = (heightPx - dm.heightPixels).coerceAtLeast(0)
                    navBarPx = if (diffH > (18f * density).roundToInt()) {
                        diffH
                    } else {
                        getResDimenPx(ctx, "navigation_bar_height", (42f * density).roundToInt())
                    }
                } catch (_: Exception) {
                }
            }

            val isGestureNav = navBarPx < (28f * density)
            val usableBottomPx = (heightPx - navBarPx).coerceIn((heightPx * 0.78f).toInt(), heightPx)
            val usableH = (usableBottomPx - statusBarPx).coerceAtLeast(320)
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
            val minWait = if (isBudgetDpi) 220L else 180L
            val maxWait = if (isBudgetDpi) 430L else 360L
            val postLike = when {
                isBudgetDpi -> 340L
                family == "Samsung" && densityDpi >= 440 -> 260L
                else -> 290L
            }
            val playerLoad = when {
                isBudgetDpi -> 800L
                family == "Xiaomi/Redmi" -> 700L
                else -> 640L
            }

            // Positions auto-calibrées en % de l'écran réel (widthPx x heightPx)
            val shortLikeX = if (widthDp <= 360f) 93 else 94
            val shortBottomOffset = if (aspect >= 2.0f) usableH * 0.335f else usableH * 0.350f
            val shortLikeY = ((usableBottomPx - shortBottomOffset) * 100f / heightPx).roundToInt().coerceIn(55, 72)

            val bottomTabsY = ((usableBottomPx - (46f * density)) * 100f / heightPx).roundToInt().coerceIn(83, 94)
            val authorX = if (widthDp <= 360f) 16 else 14
            val authorY = ((usableBottomPx - (94f * density)) * 100f / heightPx).roundToInt().coerceIn(76, 89)

            val videoCardY = ((statusBarPx + widthPx * 0.24f) * 100f / heightPx).roundToInt().coerceIn(13, 25)
            val videoLikeX = if (widthDp <= 360f) 37 else 35
            val videoLikeY = ((statusBarPx + widthPx * 0.5625f + 132f * density) * 100f / heightPx).roundToInt().coerceIn(38, 58)

            val tileH = (widthPx / 3f) * 1.55f
            val gridTop = statusBarPx + (246f * density)
            val profileRow1Y = ((gridTop + tileH * 0.50f) * 100f / heightPx).roundToInt().coerceIn(42, 60)
            val profileRow2Y = ((gridTop + tileH * 1.50f) * 100f / heightPx).roundToInt().coerceIn(64, 86)

            val touchSlop = try {
                ViewConfiguration.get(ctx).scaledTouchSlop.coerceIn(12, 64)
            } catch (_: Exception) {
                (8f * density).roundToInt().coerceIn(12, 48)
            }

            return DeviceProfile(
                brandLabel = brandLabel,
                widthPx = widthPx,
                heightPx = heightPx,
                density = density,
                densityDpi = densityDpi,
                statusBarPx = statusBarPx,
                navBarPx = navBarPx,
                usableBottomPx = usableBottomPx,
                touchSlopPx = touchSlop,
                isGestureNav = isGestureNav,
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
                shortRadiusX = (9f * density).roundToInt().coerceIn(18, 42),
                shortRadiusY = (10f * density).roundToInt().coerceIn(20, 46),
                videoRadiusX = (21f * density).roundToInt().coerceIn(36, 84),
                videoRadiusY = (19f * density).roundToInt().coerceIn(34, 78),
                nodeNearTolerancePx = (32f * density).roundToInt().coerceIn(56, 130)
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
