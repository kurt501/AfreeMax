package com.fort.afreemax

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger

data class BotConfig(
    val targetPackage: String = "com.arround.afree",
    val blockedDomainsRaw: String = "afree-cloud.cfd",
    val botMode: Int = 1, // 0=Shorts rapide, 1=Shorts+Profil, 2=Onglet Vidéos, 3=Follow uniquement
    val blockMediaWithVpn: Boolean = true,
    val skipAlreadyLiked: Boolean = true,
    val autoTapShorts: Boolean = true,
    val enableVisionAi: Boolean = true,
    val minWaitMs: Long = 80L,
    val maxWaitMs: Long = 160L,
    val postLikeDelayMs: Long = 240L,
    val likeXPercent: Int = 94,
    val likeYPercent: Int = 64,
    val videoLikeXPercent: Int = 35,
    val videoLikeYPercent: Int = 45,
    val shortsXPercent: Int = 17,
    val shortsYPercent: Int = 89,
    val videosTabXPercent: Int = 50,
    val videosTabYPercent: Int = 89,
    val videoCardXPercent: Int = 50,
    val videoCardYPercent: Int = 17,
    val authorXPercent: Int = 14,
    val authorYPercent: Int = 83,
    val profileRow1YPercent: Int = 50,
    val profileRow2YPercent: Int = 75,
    val maxVideosPerProfile: Int = 6,
    val sessionLimit: Int = 0,
    val breakEveryVideos: Int = 0,
    val breakDurationSec: Int = 30
) {
    fun blockedDomainsList(): List<String> =
        blockedDomainsRaw.split(',', ';', '\n')
            .map { it.trim().lowercase().removePrefix("*.") }
            .filter { it.isNotEmpty() }

    companion object {
        private const val PREFS = "afreemax_prefs"
        private const val CONFIG_VERSION = 9

        fun load(ctx: Context): BotConfig {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val savedVersion = p.getInt("configVersion", 1)
            val dp = DeviceProfile.detect(ctx)
            if (savedVersion < 7) {
                // Auto-calibration v1.6 : IA Vision 100% autonome activée
                p.edit()
                    .putInt("configVersion", CONFIG_VERSION)
                    .putBoolean("enableVisionAi", true)
                    .putLong("minWaitMs", dp.minWaitMs)
                    .putLong("maxWaitMs", dp.maxWaitMs)
                    .putLong("postLikeDelayMs", dp.postLikeDelayMs)
                    .putInt("likeXPercent", dp.shortLikeX)
                    .putInt("likeYPercent", dp.shortLikeY)
                    .putInt("videoLikeXPercent", dp.videoLikeX)
                    .putInt("videoLikeYPercent", dp.videoLikeY)
                    .putInt("shortsXPercent", dp.shortsTabX)
                    .putInt("shortsYPercent", dp.shortsTabY)
                    .putInt("videosTabXPercent", dp.videosTabX)
                    .putInt("videosTabYPercent", dp.videosTabY)
                    .putInt("videoCardXPercent", dp.videoCardX)
                    .putInt("videoCardYPercent", dp.videoCardY)
                    .putInt("authorXPercent", dp.authorX)
                    .putInt("authorYPercent", dp.authorY)
                    .putInt("profileRow1YPercent", dp.profileRow1Y)
                    .putInt("profileRow2YPercent", dp.profileRow2Y)
                    .apply()
                BotTelemetry.log("IA Vision + Auto-calibration : ${dp.summaryLabel()}")
            } else if (savedVersion < CONFIG_VERSION) {
                p.edit()
                    .putInt("configVersion", CONFIG_VERSION)
                    .putLong("minWaitMs", dp.minWaitMs)
                    .putLong("maxWaitMs", dp.maxWaitMs)
                    .putLong("postLikeDelayMs", dp.postLikeDelayMs)
                    .apply()
            }
            val minW = p.getLong("minWaitMs", dp.minWaitMs).coerceIn(40L, 2600L)
            val maxW = p.getLong("maxWaitMs", dp.maxWaitMs).coerceIn(minW.coerceAtLeast(60L), 2700L)
            return BotConfig(
                targetPackage = p.getString("targetPackage", "com.arround.afree") ?: "com.arround.afree",
                blockedDomainsRaw = p.getString("blockedDomainsRaw", "afree-cloud.cfd") ?: "afree-cloud.cfd",
                botMode = p.getInt("botMode", 1).coerceIn(0, 3),
                blockMediaWithVpn = p.getBoolean("blockMediaWithVpn", true),
                skipAlreadyLiked = p.getBoolean("skipAlreadyLiked", true),
                autoTapShorts = p.getBoolean("autoTapShorts", true),
                enableVisionAi = p.getBoolean("enableVisionAi", true),
                minWaitMs = minW,
                maxWaitMs = maxW,
                postLikeDelayMs = p.getLong("postLikeDelayMs", dp.postLikeDelayMs).coerceIn(140L, 1500L),
                likeXPercent = p.getInt("likeXPercent", dp.shortLikeX).coerceIn(2, 98),
                likeYPercent = p.getInt("likeYPercent", dp.shortLikeY).coerceIn(5, 95),
                videoLikeXPercent = p.getInt("videoLikeXPercent", dp.videoLikeX).coerceIn(2, 98),
                videoLikeYPercent = p.getInt("videoLikeYPercent", dp.videoLikeY).coerceIn(5, 95),
                shortsXPercent = p.getInt("shortsXPercent", dp.shortsTabX).coerceIn(2, 98),
                shortsYPercent = p.getInt("shortsYPercent", dp.shortsTabY).coerceIn(5, 98),
                videosTabXPercent = p.getInt("videosTabXPercent", dp.videosTabX).coerceIn(2, 98),
                videosTabYPercent = p.getInt("videosTabYPercent", dp.videosTabY).coerceIn(5, 98),
                videoCardXPercent = p.getInt("videoCardXPercent", dp.videoCardX).coerceIn(5, 95),
                videoCardYPercent = p.getInt("videoCardYPercent", dp.videoCardY).coerceIn(5, 90),
                authorXPercent = p.getInt("authorXPercent", dp.authorX).coerceIn(2, 95),
                authorYPercent = p.getInt("authorYPercent", dp.authorY).coerceIn(5, 95),
                profileRow1YPercent = p.getInt("profileRow1YPercent", dp.profileRow1Y).coerceIn(20, 90),
                profileRow2YPercent = p.getInt("profileRow2YPercent", dp.profileRow2Y).coerceIn(25, 95),
                maxVideosPerProfile = p.getInt("maxVideosPerProfile", 6).coerceAtLeast(0),
                sessionLimit = p.getInt("sessionLimit", 0).coerceAtLeast(0),
                breakEveryVideos = p.getInt("breakEveryVideos", 0).coerceAtLeast(0),
                breakDurationSec = p.getInt("breakDurationSec", 30).coerceAtLeast(5)
            )
        }

        fun resetToDeviceCalibration(ctx: Context): BotConfig {
            val prev = load(ctx)
            val dp = DeviceProfile.detect(ctx)
            val calibrated = prev.copy(
                minWaitMs = dp.minWaitMs,
                maxWaitMs = dp.maxWaitMs,
                postLikeDelayMs = dp.postLikeDelayMs,
                likeXPercent = dp.shortLikeX,
                likeYPercent = dp.shortLikeY,
                videoLikeXPercent = dp.videoLikeX,
                videoLikeYPercent = dp.videoLikeY,
                shortsXPercent = dp.shortsTabX,
                shortsYPercent = dp.shortsTabY,
                videosTabXPercent = dp.videosTabX,
                videosTabYPercent = dp.videosTabY,
                videoCardXPercent = dp.videoCardX,
                videoCardYPercent = dp.videoCardY,
                authorXPercent = dp.authorX,
                authorYPercent = dp.authorY,
                profileRow1YPercent = dp.profileRow1Y,
                profileRow2YPercent = dp.profileRow2Y
            )
            save(ctx, calibrated)
            BotTelemetry.log("Calibration appliquée : ${dp.summaryLabel()}")
            return calibrated
        }

        fun save(ctx: Context, cfg: BotConfig) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("configVersion", CONFIG_VERSION)
                .putString("targetPackage", cfg.targetPackage)
                .putString("blockedDomainsRaw", cfg.blockedDomainsRaw)
                .putInt("botMode", cfg.botMode)
                .putBoolean("blockMediaWithVpn", cfg.blockMediaWithVpn)
                .putBoolean("skipAlreadyLiked", cfg.skipAlreadyLiked)
                .putBoolean("autoTapShorts", cfg.autoTapShorts)
                .putBoolean("enableVisionAi", cfg.enableVisionAi)
                .putLong("minWaitMs", cfg.minWaitMs)
                .putLong("maxWaitMs", cfg.maxWaitMs)
                .putLong("postLikeDelayMs", cfg.postLikeDelayMs)
                .putInt("likeXPercent", cfg.likeXPercent)
                .putInt("likeYPercent", cfg.likeYPercent)
                .putInt("videoLikeXPercent", cfg.videoLikeXPercent)
                .putInt("videoLikeYPercent", cfg.videoLikeYPercent)
                .putInt("shortsXPercent", cfg.shortsXPercent)
                .putInt("shortsYPercent", cfg.shortsYPercent)
                .putInt("videosTabXPercent", cfg.videosTabXPercent)
                .putInt("videosTabYPercent", cfg.videosTabYPercent)
                .putInt("videoCardXPercent", cfg.videoCardXPercent)
                .putInt("videoCardYPercent", cfg.videoCardYPercent)
                .putInt("authorXPercent", cfg.authorXPercent)
                .putInt("authorYPercent", cfg.authorYPercent)
                .putInt("profileRow1YPercent", cfg.profileRow1YPercent)
                .putInt("profileRow2YPercent", cfg.profileRow2YPercent)
                .putInt("maxVideosPerProfile", cfg.maxVideosPerProfile)
                .putInt("sessionLimit", cfg.sessionLimit)
                .putInt("breakEveryVideos", cfg.breakEveryVideos)
                .putInt("breakDurationSec", cfg.breakDurationSec)
                .apply()
        }
    }
}

object BotTelemetry {
    @Volatile var botRunning: Boolean = false
    @Volatile var botAutoPaused: Boolean = false
    @Volatile var vpnRunning: Boolean = false
    val likesCount = AtomicInteger(0)
    val followsCount = AtomicInteger(0)
    val skippedAlreadyLiked = AtomicInteger(0)
    val profilesVisited = AtomicInteger(0)
    val blockedDnsCount = AtomicInteger(0)
    @Volatile var activeStartElapsedMs: Long = 0L
    @Volatile var accumulatedActiveMs: Long = 0L
    @Volatile var statusText: String = "Arrêté"
    @Volatile var aiScreenText: String = "IA Vision : En veille"

    private val lock = Any()
    private val logLines = ArrayDeque<String>(60)

    fun markStarted(resetElapsed: Boolean = true) {
        if (resetElapsed) accumulatedActiveMs = 0L
        botAutoPaused = false
        activeStartElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    fun markPaused() {
        val startedAt = activeStartElapsedMs
        if (startedAt > 0L) {
            accumulatedActiveMs += (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            activeStartElapsedMs = 0L
        }
        botAutoPaused = true
    }

    fun markStopped() {
        val startedAt = activeStartElapsedMs
        if (startedAt > 0L) {
            accumulatedActiveMs += (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            activeStartElapsedMs = 0L
        }
        botAutoPaused = false
    }

    fun currentActiveMs(): Long {
        val startedAt = activeStartElapsedMs
        return if (botRunning && startedAt > 0L) {
            accumulatedActiveMs + (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
        } else {
            accumulatedActiveMs
        }
    }

    fun formatActiveDuration(): String {
        val totalSec = currentActiveMs() / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }
    }

    fun log(msg: String) {
        synchronized(lock) {
            val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date())
            if (logLines.size >= 50) logLines.removeFirst()
            logLines.addLast("[$ts] $msg")
        }
    }

    fun readLogs(): String = synchronized(lock) {
        if (logLines.isEmpty()) "Prêt." else logLines.reversed().joinToString("\n")
    }
}
