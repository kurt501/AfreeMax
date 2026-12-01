package com.fort.afreemax

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {

    private val uiHandler = Handler(Looper.getMainLooper())
    private val refreshTick = object : Runnable {
        override fun run() {
            refreshStatus()
            uiHandler.postDelayed(this, 700L)
        }
    }

    private val vpnConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) startVpnService()
        else Toast.makeText(this, "Permission VPN refusée", Toast.LENGTH_SHORT).show()
    }

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpnStatus: TextView
    private lateinit var tvTargetPackage: TextView
    private lateinit var tvBotState: TextView
    private lateinit var tvLikesCount: TextView
    private lateinit var tvSkippedCount: TextView
    private lateinit var tvVideosCount: TextView
    private lateinit var tvBlockedCount: TextView
    private lateinit var tvLogs: TextView
    private lateinit var btnToggleVpn: Button
    private lateinit var btnStartBot: Button

    private lateinit var rgMode: RadioGroup
    private lateinit var rbModeShortsFast: RadioButton
    private lateinit var rbModeShortsProfile: RadioButton
    private lateinit var rbModeVideos: RadioButton

    private lateinit var swBlockMedia: SwitchMaterial
    private lateinit var swSkipAlreadyLiked: SwitchMaterial
    private lateinit var swTapShorts: SwitchMaterial
    private lateinit var etBlockedDomains: EditText
    private lateinit var etMinWaitMs: EditText
    private lateinit var etMaxWaitMs: EditText
    private lateinit var etPostLikeDelayMs: EditText
    private lateinit var etMaxProfileVideos: EditText
    private lateinit var etSessionLimit: EditText
    private lateinit var etLikeX: EditText
    private lateinit var etLikeY: EditText
    private lateinit var etVideoLikeX: EditText
    private lateinit var etVideoLikeY: EditText
    private lateinit var etShortsTabX: EditText
    private lateinit var etShortsTabY: EditText
    private lateinit var etVideosTabX: EditText
    private lateinit var etVideosTabY: EditText
    private lateinit var etVideoCardX: EditText
    private lateinit var etVideoCardY: EditText
    private lateinit var etAuthorX: EditText
    private lateinit var etAuthorY: EditText
    private lateinit var etProfileRow1Y: EditText
    private lateinit var etProfileRow2Y: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpnStatus = findViewById(R.id.tvVpnStatus)
        tvTargetPackage = findViewById(R.id.tvTargetPackage)
        tvBotState = findViewById(R.id.tvBotState)
        tvLikesCount = findViewById(R.id.tvLikesCount)
        tvSkippedCount = findViewById(R.id.tvSkippedCount)
        tvVideosCount = findViewById(R.id.tvVideosCount)
        tvBlockedCount = findViewById(R.id.tvBlockedCount)
        tvLogs = findViewById(R.id.tvLogs)
        btnToggleVpn = findViewById(R.id.btnToggleVpn)
        btnStartBot = findViewById(R.id.btnStartBot)

        rgMode = findViewById(R.id.rgMode)
        rbModeShortsFast = findViewById(R.id.rbModeShortsFast)
        rbModeShortsProfile = findViewById(R.id.rbModeShortsProfile)
        rbModeVideos = findViewById(R.id.rbModeVideos)

        swBlockMedia = findViewById(R.id.swBlockMedia)
        swSkipAlreadyLiked = findViewById(R.id.swSkipAlreadyLiked)
        swTapShorts = findViewById(R.id.swTapShorts)
        etBlockedDomains = findViewById(R.id.etBlockedDomains)
        etMinWaitMs = findViewById(R.id.etMinWaitMs)
        etMaxWaitMs = findViewById(R.id.etMaxWaitMs)
        etPostLikeDelayMs = findViewById(R.id.etPostLikeDelayMs)
        etMaxProfileVideos = findViewById(R.id.etMaxProfileVideos)
        etSessionLimit = findViewById(R.id.etSessionLimit)
        etLikeX = findViewById(R.id.etLikeX)
        etLikeY = findViewById(R.id.etLikeY)
        etVideoLikeX = findViewById(R.id.etVideoLikeX)
        etVideoLikeY = findViewById(R.id.etVideoLikeY)
        etShortsTabX = findViewById(R.id.etShortsTabX)
        etShortsTabY = findViewById(R.id.etShortsTabY)
        etVideosTabX = findViewById(R.id.etVideosTabX)
        etVideosTabY = findViewById(R.id.etVideosTabY)
        etVideoCardX = findViewById(R.id.etVideoCardX)
        etVideoCardY = findViewById(R.id.etVideoCardY)
        etAuthorX = findViewById(R.id.etAuthorX)
        etAuthorY = findViewById(R.id.etAuthorY)
        etProfileRow1Y = findViewById(R.id.etProfileRow1Y)
        etProfileRow2Y = findViewById(R.id.etProfileRow2Y)

        loadConfigIntoUi()
        requestNotificationsIfNeeded()

        findViewById<Button>(R.id.btnPickApp).setOnClickListener { showAppPickerDialog() }

        btnToggleVpn.setOnClickListener {
            saveUiToConfig()
            if (BotTelemetry.vpnRunning) {
                startService(Intent(this, AfreeMaxVpnService::class.java).apply {
                    action = AfreeMaxVpnService.ACTION_STOP
                })
            } else {
                ensureVpnStarted()
            }
        }

        btnStartBot.setOnClickListener {
            saveUiToConfig()
            val svc = AfreeBotService.instance
            if (svc == null || !isAccessibilityEnabled()) {
                Toast.makeText(this, "Activez d'abord l'Accessibilité AfreeMax", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (swBlockMedia.isChecked && !BotTelemetry.vpnRunning) {
                ensureVpnStarted()
            }
            if (BotTelemetry.botRunning) {
                svc.stopTask("Arrêt depuis l'appli")
            } else {
                val cfg = BotConfig.load(this)
                val launchedFromUi = launchTargetFromActivity(cfg.targetPackage)
                svc.startTask(launchApp = !launchedFromUi)
            }
        }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnBattery).setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }

        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            saveUiToConfig()
            Toast.makeText(this, "Réglages et positions enregistrés", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnResetPositions).setOnClickListener {
            val prev = BotConfig.load(this)
            val reset = prev.copy(
                likeXPercent = 94,
                likeYPercent = 64,
                videoLikeXPercent = 35,
                videoLikeYPercent = 45,
                shortsXPercent = 17,
                shortsYPercent = 89,
                videosTabXPercent = 50,
                videosTabYPercent = 89,
                videoCardXPercent = 50,
                videoCardYPercent = 17,
                authorXPercent = 14,
                authorYPercent = 83,
                profileRow1YPercent = 50,
                profileRow2YPercent = 75
            )
            BotConfig.save(this, reset)
            loadConfigIntoUi()
            Toast.makeText(this, "Positions par défaut restaurées", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(refreshTick)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(refreshTick)
        super.onPause()
    }

    private fun loadConfigIntoUi() {
        val cfg = BotConfig.load(this)
        when (cfg.botMode) {
            1 -> rbModeShortsProfile.isChecked = true
            2 -> rbModeVideos.isChecked = true
            else -> rbModeShortsFast.isChecked = true
        }
        swBlockMedia.isChecked = cfg.blockMediaWithVpn
        swSkipAlreadyLiked.isChecked = cfg.skipAlreadyLiked
        swTapShorts.isChecked = cfg.autoTapShorts
        etBlockedDomains.setText(cfg.blockedDomainsRaw)
        etMinWaitMs.setText(cfg.minWaitMs.toString())
        etMaxWaitMs.setText(cfg.maxWaitMs.toString())
        etPostLikeDelayMs.setText(cfg.postLikeDelayMs.toString())
        etMaxProfileVideos.setText(cfg.maxVideosPerProfile.toString())
        etSessionLimit.setText(cfg.sessionLimit.toString())
        etLikeX.setText(cfg.likeXPercent.toString())
        etLikeY.setText(cfg.likeYPercent.toString())
        etVideoLikeX.setText(cfg.videoLikeXPercent.toString())
        etVideoLikeY.setText(cfg.videoLikeYPercent.toString())
        etShortsTabX.setText(cfg.shortsXPercent.toString())
        etShortsTabY.setText(cfg.shortsYPercent.toString())
        etVideosTabX.setText(cfg.videosTabXPercent.toString())
        etVideosTabY.setText(cfg.videosTabYPercent.toString())
        etVideoCardX.setText(cfg.videoCardXPercent.toString())
        etVideoCardY.setText(cfg.videoCardYPercent.toString())
        etAuthorX.setText(cfg.authorXPercent.toString())
        etAuthorY.setText(cfg.authorYPercent.toString())
        etProfileRow1Y.setText(cfg.profileRow1YPercent.toString())
        etProfileRow2Y.setText(cfg.profileRow2YPercent.toString())
    }

    private fun saveUiToConfig() {
        val prev = BotConfig.load(this)
        val mode = when (rgMode.checkedRadioButtonId) {
            R.id.rbModeShortsProfile -> 1
            R.id.rbModeVideos -> 2
            else -> 0
        }
        val minW = (etMinWaitMs.text.toString().toLongOrNull() ?: prev.minWaitMs).coerceIn(100L, 2600L)
        val maxW = (etMaxWaitMs.text.toString().toLongOrNull() ?: prev.maxWaitMs).coerceIn(minW.coerceAtLeast(150L), 2700L)
        val updated = prev.copy(
            botMode = mode,
            blockedDomainsRaw = etBlockedDomains.text.toString().ifBlank { "afree-cloud.cfd" },
            blockMediaWithVpn = swBlockMedia.isChecked,
            skipAlreadyLiked = swSkipAlreadyLiked.isChecked,
            autoTapShorts = swTapShorts.isChecked,
            minWaitMs = minW,
            maxWaitMs = maxW,
            postLikeDelayMs = (etPostLikeDelayMs.text.toString().toLongOrNull() ?: prev.postLikeDelayMs).coerceIn(200L, 1500L),
            maxVideosPerProfile = (etMaxProfileVideos.text.toString().toIntOrNull() ?: prev.maxVideosPerProfile).coerceAtLeast(0),
            likeXPercent = (etLikeX.text.toString().toIntOrNull() ?: prev.likeXPercent).coerceIn(2, 98),
            likeYPercent = (etLikeY.text.toString().toIntOrNull() ?: prev.likeYPercent).coerceIn(5, 95),
            videoLikeXPercent = (etVideoLikeX.text.toString().toIntOrNull() ?: prev.videoLikeXPercent).coerceIn(2, 98),
            videoLikeYPercent = (etVideoLikeY.text.toString().toIntOrNull() ?: prev.videoLikeYPercent).coerceIn(5, 95),
            shortsXPercent = (etShortsTabX.text.toString().toIntOrNull() ?: prev.shortsXPercent).coerceIn(2, 98),
            shortsYPercent = (etShortsTabY.text.toString().toIntOrNull() ?: prev.shortsYPercent).coerceIn(5, 98),
            videosTabXPercent = (etVideosTabX.text.toString().toIntOrNull() ?: prev.videosTabXPercent).coerceIn(2, 98),
            videosTabYPercent = (etVideosTabY.text.toString().toIntOrNull() ?: prev.videosTabYPercent).coerceIn(5, 98),
            videoCardXPercent = (etVideoCardX.text.toString().toIntOrNull() ?: prev.videoCardXPercent).coerceIn(5, 95),
            videoCardYPercent = (etVideoCardY.text.toString().toIntOrNull() ?: prev.videoCardYPercent).coerceIn(5, 90),
            authorXPercent = (etAuthorX.text.toString().toIntOrNull() ?: prev.authorXPercent).coerceIn(2, 95),
            authorYPercent = (etAuthorY.text.toString().toIntOrNull() ?: prev.authorYPercent).coerceIn(5, 95),
            profileRow1YPercent = (etProfileRow1Y.text.toString().toIntOrNull() ?: prev.profileRow1YPercent).coerceIn(20, 90),
            profileRow2YPercent = (etProfileRow2Y.text.toString().toIntOrNull() ?: prev.profileRow2YPercent).coerceIn(25, 95),
            sessionLimit = (etSessionLimit.text.toString().toIntOrNull() ?: 0).coerceAtLeast(0)
        )
        BotConfig.save(this, updated)
    }

    private fun ensureVpnStarted() {
        val prep = VpnService.prepare(this)
        if (prep != null) vpnConsentLauncher.launch(prep) else startVpnService()
    }

    private fun startVpnService() {
        val intent = Intent(this, AfreeMaxVpnService::class.java).apply {
            action = AfreeMaxVpnService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent)
        else startService(intent)
    }

    private fun isAccessibilityEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val list = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        return list.any { it.resolveInfo.serviceInfo.packageName == packageName }
    }

    private fun requestIgnoreBatteryOptimizations() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                })
            } else {
                Toast.makeText(this, "Arrière-plan déjà autorisé", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    private fun launchTargetFromActivity(pkg: String): Boolean {
        return try {
            val direct = packageManager.getLaunchIntentForPackage(pkg)
            if (direct != null) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(direct)
                true
            } else {
                val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                    setPackage(pkg)
                }
                val resolved = packageManager.queryIntentActivities(mainIntent, 0).firstOrNull()
                if (resolved != null) {
                    startActivity(Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_LAUNCHER)
                        setClassName(resolved.activityInfo.packageName, resolved.activityInfo.name)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                    true
                } else false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun showAppPickerDialog() {
        val pm = packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.second }
            .sortedWith(
                compareByDescending<Pair<String, String>> {
                    it.first.contains("afree", ignoreCase = true) || it.second.contains("afree", ignoreCase = true)
                }.thenBy { it.first.lowercase() }
            )
        if (apps.isEmpty()) {
            Toast.makeText(this, "Aucune application détectée", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = apps.map { "${it.first} (${it.second})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Choisir l'application cible")
            .setItems(labels) { _, which ->
                val chosen = apps[which]
                BotConfig.save(this, BotConfig.load(this).copy(targetPackage = chosen.second))
                BotTelemetry.log("Cible : ${chosen.second}")
                if (BotTelemetry.vpnRunning) {
                    startService(Intent(this, AfreeMaxVpnService::class.java).apply {
                        action = AfreeMaxVpnService.ACTION_STOP
                    })
                    uiHandler.postDelayed({ startVpnService() }, 350L)
                }
                refreshStatus()
            }
            .setNegativeButton("Annuler", null)
            .show()
    }

    private fun refreshStatus() {
        val cfg = BotConfig.load(this)
        val accOk = isAccessibilityEnabled()
        tvAccessStatus.text = if (accOk) "Accessibilité : active" else "Accessibilité : inactive (à activer)"
        tvAccessStatus.setTextColor(if (accOk) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
        tvTargetPackage.text = "Appli cible : ${cfg.targetPackage}"

        tvVpnStatus.text = if (BotTelemetry.vpnRunning) {
            "Bloqueur médias VPN : ACTIF (${BotTelemetry.blockedDnsCount.get()} coupés)"
        } else {
            "Bloqueur médias VPN : arrêté"
        }
        tvVpnStatus.setTextColor(if (BotTelemetry.vpnRunning) 0xFF34D399.toInt() else 0xFFA1A1AA.toInt())

        btnToggleVpn.text = if (BotTelemetry.vpnRunning) "ARRÊTER LE BLOQUEUR MÉDIAS (VPN)" else "ACTIVER BLOQUEUR MÉDIAS (VPN)"
        tvBotState.text = "État : ${BotTelemetry.statusText}"
        btnStartBot.text = if (BotTelemetry.botRunning) "ARRÊTER LA TÂCHE AFREE" else "DÉMARRER LA TÂCHE AFREE"

        tvLikesCount.text = BotTelemetry.likesCount.get().toString()
        tvSkippedCount.text = BotTelemetry.skippedAlreadyLiked.get().toString()
        tvVideosCount.text = BotTelemetry.profilesVisited.get().toString()
        tvBlockedCount.text = BotTelemetry.blockedDnsCount.get().toString()
        tvLogs.text = BotTelemetry.readLogs()
    }
}
