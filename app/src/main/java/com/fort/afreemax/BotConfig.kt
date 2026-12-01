package com.fort.afreemax

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger

data class BotConfig(
    val targetPackage: String = "com.arround.afree",
    val blockedDomainsRaw: String = "afree-cloud.cfd",
    val botMode: Int = 1, // 0=Shorts rapide, 1=Shorts+Profil, 2=Onglet Vidéos
    val blockMediaWithVpn: Boolean = true,
    val skipAlreadyLiked: Boolean = true,
    val autoTapShorts: Boolean = true,
    val minWaitMs: Long = 180L,
    val maxWaitMs: Long = 360L,
    val postLikeDelayMs: Long = 280L,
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
        private const val CONFIG_VERSION = 3

        fun load(ctx: Context): BotConfig {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val savedVersion = p.getInt("configVersion", 1)
            if (savedVersion < CONFIG_VERSION) {
                // Mise à niveau automatique vers les délais rapides v1.2 une seule fois
                p.edit()
                    .putInt("configVersion", CONFIG_VERSION)
                    .putLong("minWaitMs", 180L)
                    .putLong("maxWaitMs", 360L)
                    .putLong("postLikeDelayMs", 280L)
                    .apply()
            }
            val minW = p.getLong("minWaitMs", 180L).coerceIn(100L, 2600L)
            val maxW = p.getLong("maxWaitMs", 360L).coerceIn(minW.coerceAtLeast(150L), 2700L)
            return BotConfig(
                targetPackage = p.getString("targetPackage", "com.arround.afree") ?: "com.arround.afree",
                blockedDomainsRaw = p.getString("blockedDomainsRaw", "afree-cloud.cfd") ?: "afree-cloud.cfd",
                botMode = p.getInt("botMode", 1).coerceIn(0, 2),
                blockMediaWithVpn = p.getBoolean("blockMediaWithVpn", true),
                skipAlreadyLiked = p.getBoolean("skipAlreadyLiked", true),
                autoTapShorts = p.getBoolean("autoTapShorts", true),
                minWaitMs = minW,
                maxWaitMs = maxW,
                postLikeDelayMs = p.getLong("postLikeDelayMs", 280L).coerceIn(200L, 1500L),
                likeXPercent = p.getInt("likeXPercent", 94).coerceIn(2, 98),
                likeYPercent = p.getInt("likeYPercent", 64).coerceIn(5, 95),
                videoLikeXPercent = p.getInt("videoLikeXPercent", 35).coerceIn(2, 98),
                videoLikeYPercent = p.getInt("videoLikeYPercent", 45).coerceIn(5, 95),
                shortsXPercent = p.getInt("shortsXPercent", 17).coerceIn(2, 98),
                shortsYPercent = p.getInt("shortsYPercent", 89).coerceIn(5, 98),
                videosTabXPercent = p.getInt("videosTabXPercent", 50).coerceIn(2, 98),
                videosTabYPercent = p.getInt("videosTabYPercent", 89).coerceIn(5, 98),
                videoCardXPercent = p.getInt("videoCardXPercent", 50).coerceIn(5, 95),
                videoCardYPercent = p.getInt("videoCardYPercent", 17).coerceIn(5, 90),
                authorXPercent = p.getInt("authorXPercent", 14).coerceIn(2, 95),
                authorYPercent = p.getInt("authorYPercent", 83).coerceIn(5, 95),
                profileRow1YPercent = p.getInt("profileRow1YPercent", 50).coerceIn(20, 90),
                profileRow2YPercent = p.getInt("profileRow2YPercent", 75).coerceIn(25, 95),
                maxVideosPerProfile = p.getInt("maxVideosPerProfile", 6).coerceAtLeast(0),
                sessionLimit = p.getInt("sessionLimit", 0).coerceAtLeast(0),
                breakEveryVideos = p.getInt("breakEveryVideos", 0).coerceAtLeast(0),
                breakDurationSec = p.getInt("breakDurationSec", 30).coerceAtLeast(5)
            )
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
    @Volatile var vpnRunning: Boolean = false
    val likesCount = AtomicInteger(0)
    val skippedAlreadyLiked = AtomicInteger(0)
    val profilesVisited = AtomicInteger(0)
    val blockedDnsCount = AtomicInteger(0)
    @Volatile var statusText: String = "Arrêté"

    private val lock = Any()
    private val logLines = ArrayDeque<String>(60)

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
