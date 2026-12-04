package com.fort.afreemax

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Spinner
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

    private lateinit var screenAuth: View
    private lateinit var screenGate: View
    private lateinit var screenDashboard: View
    private lateinit var screenAdmin: View
    private lateinit var tvAuthDeviceInfo: TextView
    private lateinit var btnAuthModeLogin: Button
    private lateinit var btnAuthModeRegister: Button
    private lateinit var etAuthEmail: EditText
    private lateinit var etAuthFacebook: EditText
    private lateinit var etAuthPassword: EditText
    private lateinit var btnAuthSubmit: Button
    private lateinit var btnAuthForgotPwd: Button
    private lateinit var tvAuthFeedback: TextView
    private lateinit var tvGateTitle: TextView
    private lateinit var tvGateEmail: TextView
    private lateinit var tvGateSubtitle: TextView
    private lateinit var tvGateDeviceInfo: TextView
    private lateinit var tvGateNote: TextView
    private lateinit var etGateFacebook: EditText
    private lateinit var btnGateSubmitFb: Button
    private lateinit var btnAuthVerifyRefresh: Button
    private lateinit var btnAuthResendEmail: Button
    private lateinit var btnGateLogout: Button
    private lateinit var tvDashAccountInfo: TextView
    private lateinit var btnDashAdmin: Button
    private lateinit var btnDashRefresh: Button
    private lateinit var btnAuthLogout: Button

    private lateinit var btnAdminRefresh: Button
    private lateinit var btnAdminBackToBot: Button
    private lateinit var btnAdminLogout: Button
    private lateinit var tvAdminEmail: TextView
    private lateinit var tvAdminKpiPending: TextView
    private lateinit var tvAdminKpiActive: TextView
    private lateinit var tvAdminKpiOther: TextView
    private lateinit var btnAdminFilterPending: Button
    private lateinit var btnAdminFilterActive: Button
    private lateinit var btnAdminFilterAll: Button
    private lateinit var etAdminSearch: EditText
    private lateinit var tvAdminStatusMsg: TextView
    private lateinit var llAdminUsersContainer: LinearLayout

    private var authIsRegisterMode = false
    private var lastAuthSilentSyncMs = 0L
    private var adminScreenOpen = false
    private var adminFilter = "pending"
    private var adminUsersCache: List<AdminUserEntry> = emptyList()

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpnStatus: TextView
    private lateinit var tvTargetPackage: TextView
    private lateinit var tvDeviceProfile: TextView
    private lateinit var tvAiVision: TextView
    private lateinit var tvBotState: TextView
    private lateinit var tvLikesCount: TextView
    private lateinit var tvLikesLabel: TextView
    private lateinit var tvSkippedCount: TextView
    private lateinit var tvSkippedLabel: TextView
    private lateinit var tvVideosCount: TextView
    private lateinit var tvBlockedCount: TextView
    private lateinit var tvActiveTime: TextView
    private lateinit var tvLogs: TextView
    private lateinit var btnToggleVpn: Button
    private lateinit var btnStartBot: Button
    private lateinit var btnToggleManualCoords: Button
    private lateinit var llManualCoords: LinearLayout

    private lateinit var rgMode: RadioGroup
    private lateinit var rbModeShortsFast: RadioButton
    private lateinit var rbModeShortsProfile: RadioButton
    private lateinit var rbModeVideos: RadioButton
    private lateinit var rbModeFollowOnly: RadioButton

    private lateinit var swBlockMedia: SwitchMaterial
    private lateinit var swSkipAlreadyLiked: SwitchMaterial
    private lateinit var swVisionAi: SwitchMaterial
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

        screenAuth = findViewById(R.id.screenAuth)
        screenGate = findViewById(R.id.screenGate)
        screenDashboard = findViewById(R.id.screenDashboard)
        screenAdmin = findViewById(R.id.screenAdmin)
        tvAuthDeviceInfo = findViewById(R.id.tvAuthDeviceInfo)
        btnAuthModeLogin = findViewById(R.id.btnAuthModeLogin)
        btnAuthModeRegister = findViewById(R.id.btnAuthModeRegister)
        etAuthEmail = findViewById(R.id.etAuthEmail)
        etAuthFacebook = findViewById(R.id.etAuthFacebook)
        etAuthPassword = findViewById(R.id.etAuthPassword)
        btnAuthSubmit = findViewById(R.id.btnAuthSubmit)
        btnAuthForgotPwd = findViewById(R.id.btnAuthForgotPwd)
        tvAuthFeedback = findViewById(R.id.tvAuthFeedback)
        tvGateTitle = findViewById(R.id.tvGateTitle)
        tvGateEmail = findViewById(R.id.tvGateEmail)
        tvGateSubtitle = findViewById(R.id.tvGateSubtitle)
        tvGateDeviceInfo = findViewById(R.id.tvGateDeviceInfo)
        tvGateNote = findViewById(R.id.tvGateNote)
        etGateFacebook = findViewById(R.id.etGateFacebook)
        btnGateSubmitFb = findViewById(R.id.btnGateSubmitFb)
        btnAuthVerifyRefresh = findViewById(R.id.btnAuthVerifyRefresh)
        btnAuthResendEmail = findViewById(R.id.btnAuthResendEmail)
        btnGateLogout = findViewById(R.id.btnGateLogout)
        tvDashAccountInfo = findViewById(R.id.tvDashAccountInfo)
        btnDashAdmin = findViewById(R.id.btnDashAdmin)
        btnDashRefresh = findViewById(R.id.btnDashRefresh)
        btnAuthLogout = findViewById(R.id.btnAuthLogout)

        btnAdminRefresh = findViewById(R.id.btnAdminRefresh)
        btnAdminBackToBot = findViewById(R.id.btnAdminBackToBot)
        btnAdminLogout = findViewById(R.id.btnAdminLogout)
        tvAdminEmail = findViewById(R.id.tvAdminEmail)
        tvAdminKpiPending = findViewById(R.id.tvAdminKpiPending)
        tvAdminKpiActive = findViewById(R.id.tvAdminKpiActive)
        tvAdminKpiOther = findViewById(R.id.tvAdminKpiOther)
        btnAdminFilterPending = findViewById(R.id.btnAdminFilterPending)
        btnAdminFilterActive = findViewById(R.id.btnAdminFilterActive)
        btnAdminFilterAll = findViewById(R.id.btnAdminFilterAll)
        etAdminSearch = findViewById(R.id.etAdminSearch)
        tvAdminStatusMsg = findViewById(R.id.tvAdminStatusMsg)
        llAdminUsersContainer = findViewById(R.id.llAdminUsersContainer)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpnStatus = findViewById(R.id.tvVpnStatus)
        tvTargetPackage = findViewById(R.id.tvTargetPackage)
        tvDeviceProfile = findViewById(R.id.tvDeviceProfile)
        tvAiVision = findViewById(R.id.tvAiVision)
        tvBotState = findViewById(R.id.tvBotState)
        tvLikesCount = findViewById(R.id.tvLikesCount)
        tvLikesLabel = findViewById(R.id.tvLikesLabel)
        tvSkippedCount = findViewById(R.id.tvSkippedCount)
        tvSkippedLabel = findViewById(R.id.tvSkippedLabel)
        tvVideosCount = findViewById(R.id.tvVideosCount)
        tvBlockedCount = findViewById(R.id.tvBlockedCount)
        tvActiveTime = findViewById(R.id.tvActiveTime)
        tvLogs = findViewById(R.id.tvLogs)
        btnToggleVpn = findViewById(R.id.btnToggleVpn)
        btnStartBot = findViewById(R.id.btnStartBot)
        btnToggleManualCoords = findViewById(R.id.btnToggleManualCoords)
        llManualCoords = findViewById(R.id.llManualCoords)

        rgMode = findViewById(R.id.rgMode)
        rbModeShortsFast = findViewById(R.id.rbModeShortsFast)
        rbModeShortsProfile = findViewById(R.id.rbModeShortsProfile)
        rbModeVideos = findViewById(R.id.rbModeVideos)
        rbModeFollowOnly = findViewById(R.id.rbModeFollowOnly)

        swBlockMedia = findViewById(R.id.swBlockMedia)
        swSkipAlreadyLiked = findViewById(R.id.swSkipAlreadyLiked)
        swVisionAi = findViewById(R.id.swVisionAi)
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
        setupAuthUiHandlers()
        setupAdminUiHandlers()

        btnToggleManualCoords.setOnClickListener {
            val showing = llManualCoords.visibility == View.VISIBLE
            llManualCoords.visibility = if (showing) View.GONE else View.VISIBLE
            btnToggleManualCoords.text = if (showing) {
                "Afficher calibrage manuel X/Y (secours si IA coupée)"
            } else {
                "Masquer calibrage manuel X/Y"
            }
        }

        findViewById<Button>(R.id.btnPickApp).setOnClickListener { showAppPickerDialog() }

        btnToggleVpn.setOnClickListener {
            if (!FirebaseLicenseClient.isAccessAllowedLocally(this)) {
                Toast.makeText(this, "Connectez un compte approuvé ci-dessus", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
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
            if (!FirebaseLicenseClient.isAccessAllowedLocally(this)) {
                Toast.makeText(this, "Accès refusé : compte non approuvé ou expiré", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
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
            if (BotTelemetry.botRunning || BotTelemetry.botAutoPaused) {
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
            Toast.makeText(this, "Réglages enregistrés", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnResetPositions).setOnClickListener {
            BotConfig.resetToDeviceCalibration(this)
            loadConfigIntoUi()
            val dp = DeviceProfile.detect(this)
            Toast.makeText(this, "Auto-calibré : ${dp.summaryLabel()}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(refreshTick)
        renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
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
            3 -> rbModeFollowOnly.isChecked = true
            else -> rbModeShortsFast.isChecked = true
        }
        swBlockMedia.isChecked = cfg.blockMediaWithVpn
        swSkipAlreadyLiked.isChecked = cfg.skipAlreadyLiked
        swVisionAi.isChecked = cfg.enableVisionAi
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
        val snap = FirebaseLicenseClient.currentSnapshot(this)
        val rawMode = when (rgMode.checkedRadioButtonId) {
            R.id.rbModeShortsProfile -> 1
            R.id.rbModeVideos -> 2
            R.id.rbModeFollowOnly -> 3
            else -> 0
        }
        val mode = if (snap.isModeAllowed(rawMode)) {
            rawMode
        } else {
            (0..3).firstOrNull { snap.isModeAllowed(it) } ?: 0
        }
        val minW = (etMinWaitMs.text.toString().toLongOrNull() ?: prev.minWaitMs).coerceIn(40L, 2600L)
        val maxW = (etMaxWaitMs.text.toString().toLongOrNull() ?: prev.maxWaitMs).coerceIn(minW.coerceAtLeast(60L), 2700L)
        val updated = prev.copy(
            botMode = mode,
            blockedDomainsRaw = etBlockedDomains.text.toString().ifBlank { "afree-cloud.cfd" },
            blockMediaWithVpn = swBlockMedia.isChecked,
            skipAlreadyLiked = swSkipAlreadyLiked.isChecked,
            enableVisionAi = swVisionAi.isChecked,
            autoTapShorts = swTapShorts.isChecked,
            minWaitMs = minW,
            maxWaitMs = maxW,
            postLikeDelayMs = (etPostLikeDelayMs.text.toString().toLongOrNull() ?: prev.postLikeDelayMs).coerceIn(140L, 1500L),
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

    private fun performLogout() {
        AfreeBotService.instance?.stopTask("Déconnexion")
        adminScreenOpen = false
        adminUsersCache = emptyList()
        FirebaseLicenseClient.logout(this)
        tvAuthFeedback.visibility = View.GONE
        renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
    }

    private fun setupAuthUiHandlers() {
        val deviceText = "Appareil : ${FirebaseLicenseClient.getDeviceModelLabel()} (${FirebaseLicenseClient.getDeviceId(this)})"
        tvAuthDeviceInfo.text = deviceText
        tvGateDeviceInfo.text = deviceText

        val updateModeVisuals = {
            etAuthFacebook.visibility = if (authIsRegisterMode) View.VISIBLE else View.GONE
            btnAuthSubmit.text = if (authIsRegisterMode) "CRÉER UN COMPTE" else "SE CONNECTER"
            btnAuthForgotPwd.visibility = if (authIsRegisterMode) View.GONE else View.VISIBLE
            btnAuthModeLogin.setTextColor(if (!authIsRegisterMode) 0xFFF59E0B.toInt() else 0xFF94A3B8.toInt())
            btnAuthModeRegister.setTextColor(if (authIsRegisterMode) 0xFFF59E0B.toInt() else 0xFF94A3B8.toInt())
        }
        updateModeVisuals()

        btnAuthModeLogin.setOnClickListener {
            authIsRegisterMode = false
            tvAuthFeedback.visibility = View.GONE
            updateModeVisuals()
        }
        btnAuthModeRegister.setOnClickListener {
            authIsRegisterMode = true
            tvAuthFeedback.visibility = View.GONE
            updateModeVisuals()
        }

        btnAuthSubmit.setOnClickListener {
            val email = etAuthEmail.text.toString()
            val fb = etAuthFacebook.text.toString()
            val pwd = etAuthPassword.text.toString()
            btnAuthSubmit.isEnabled = false
            tvAuthFeedback.visibility = View.GONE
            Thread {
                val res = if (authIsRegisterMode) {
                    FirebaseLicenseClient.register(applicationContext, email, fb, pwd)
                } else {
                    FirebaseLicenseClient.signIn(applicationContext, email, pwd)
                }
                uiHandler.post {
                    btnAuthSubmit.isEnabled = true
                    if (res.isAdmin && res.isBotAllowed()) {
                        openAdminWorkspace()
                        return@post
                    }
                    renderAuthState(res)
                    if (res.gate == LicenseGateState.ERROR) {
                        showAuthMessage(res.message, isError = true)
                    } else if (res.gate == LicenseGateState.EMAIL_NOT_VERIFIED) {
                        Toast.makeText(this, "E-mail de confirmation envoyé !", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        btnGateSubmitFb.setOnClickListener {
            val fb = etGateFacebook.text.toString()
            btnGateSubmitFb.isEnabled = false
            Thread {
                val res = FirebaseLicenseClient.submitFacebookProfileAndBind(applicationContext, fb)
                uiHandler.post {
                    btnGateSubmitFb.isEnabled = true
                    renderAuthState(res)
                    if (res.gate == LicenseGateState.ERROR) {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }

        btnAuthForgotPwd.setOnClickListener {
            val email = etAuthEmail.text.toString()
            btnAuthForgotPwd.isEnabled = false
            tvAuthFeedback.visibility = View.GONE
            Thread {
                val (ok, msg) = FirebaseLicenseClient.sendPasswordReset(applicationContext, email)
                uiHandler.post {
                    btnAuthForgotPwd.isEnabled = true
                    showAuthMessage(msg, isError = !ok)
                }
            }.start()
        }

        val performRefresh = { button: Button ->
            button.isEnabled = false
            Thread {
                val res = FirebaseLicenseClient.refreshLicense(applicationContext)
                uiHandler.post {
                    button.isEnabled = true
                    renderAuthState(res)
                    if (res.gate == LicenseGateState.ERROR) {
                        Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                    } else if (!res.isBotAllowed()) {
                        Toast.makeText(this, res.message, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, "Statut synchronisé ✓", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        btnAuthVerifyRefresh.setOnClickListener { performRefresh(btnAuthVerifyRefresh) }
        btnDashRefresh.setOnClickListener { performRefresh(btnDashRefresh) }

        btnAuthResendEmail.setOnClickListener {
            btnAuthResendEmail.isEnabled = false
            Thread {
                val sent = FirebaseLicenseClient.sendVerificationEmail(applicationContext)
                uiHandler.post {
                    btnAuthResendEmail.isEnabled = true
                    Toast.makeText(
                        this,
                        if (sent) "Lien de vérification renvoyé !" else "Patientez un instant avant de renvoyer.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
        }

        btnAuthLogout.setOnClickListener { performLogout() }
        btnGateLogout.setOnClickListener { performLogout() }

        adminScreenOpen = false
        renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
    }

    private fun setupAdminUiHandlers() {
        btnDashAdmin.setOnClickListener { openAdminWorkspace() }
        btnAdminBackToBot.setOnClickListener {
            adminScreenOpen = false
            renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
        }
        btnAdminLogout.setOnClickListener { performLogout() }
        btnAdminRefresh.setOnClickListener { loadAdminUsers() }

        val selectFilter = { f: String ->
            adminFilter = f
            updateAdminFilterButtons()
            renderAdminUsersList()
        }
        btnAdminFilterPending.setOnClickListener { selectFilter("pending") }
        btnAdminFilterActive.setOnClickListener { selectFilter("active") }
        btnAdminFilterAll.setOnClickListener { selectFilter("all") }

        etAdminSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderAdminUsersList()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        updateAdminFilterButtons()
    }

    private fun updateAdminFilterButtons() {
        val activeBg = android.content.res.ColorStateList.valueOf(0xFFF59E0B.toInt())
        val idleBg = android.content.res.ColorStateList.valueOf(0xFF1E293B.toInt())
        val activeTxt = 0xFF0A0D12.toInt()
        val idleTxt = 0xFFE2E8F0.toInt()

        btnAdminFilterPending.backgroundTintList = if (adminFilter == "pending") activeBg else idleBg
        btnAdminFilterPending.setTextColor(if (adminFilter == "pending") activeTxt else idleTxt)
        btnAdminFilterActive.backgroundTintList = if (adminFilter == "active") activeBg else idleBg
        btnAdminFilterActive.setTextColor(if (adminFilter == "active") activeTxt else idleTxt)
        btnAdminFilterAll.backgroundTintList = if (adminFilter == "all") activeBg else idleBg
        btnAdminFilterAll.setTextColor(if (adminFilter == "all") activeTxt else idleTxt)
    }

    private fun openAdminWorkspace() {
        val snap = FirebaseLicenseClient.currentSnapshot(this)
        if (!snap.isAdmin) return
        adminScreenOpen = true
        updateAdminFilterButtons()
        renderAuthState(snap)
        loadAdminUsers()
    }

    private fun loadAdminUsers() {
        btnAdminRefresh.isEnabled = false
        tvAdminStatusMsg.text = "Chargement des utilisateurs depuis Firestore..."
        tvAdminStatusMsg.setTextColor(0xFF94A3B8.toInt())
        Thread {
            val (list, err) = FirebaseLicenseClient.adminFetchUsers(applicationContext)
            uiHandler.post {
                btnAdminRefresh.isEnabled = true
                if (err != null) {
                    tvAdminStatusMsg.text = err
                    tvAdminStatusMsg.setTextColor(0xFFFCA5A5.toInt())
                } else {
                    adminUsersCache = list
                    val nonAdmins = list.filter { it.role != "admin" }
                    val now = FirebaseLicenseClient.trustedNowMs(this).takeIf { it > 0L } ?: System.currentTimeMillis()
                    val pendingCount = nonAdmins.count { it.status == "pending" }
                    val activeCount = nonAdmins.count {
                        it.status == "approved" && (it.validityPreset == "unlimited" || it.expiresAtMs == 0L || it.expiresAtMs > now)
                    }
                    val otherCount = (nonAdmins.size - pendingCount - activeCount).coerceAtLeast(0)
                    tvAdminKpiPending.text = pendingCount.toString()
                    tvAdminKpiActive.text = activeCount.toString()
                    tvAdminKpiOther.text = otherCount.toString()
                    tvAdminStatusMsg.text = "${nonAdmins.size} utilisateur(s) · Choisis le type d'accès + la durée avant validation finale."
                    tvAdminStatusMsg.setTextColor(0xFF34D399.toInt())
                    renderAdminUsersList()
                }
            }
        }.start()
    }

    private fun renderAdminUsersList() {
        llAdminUsersContainer.removeAllViews()
        val now = FirebaseLicenseClient.trustedNowMs(this).takeIf { it > 0L } ?: System.currentTimeMillis()
        val q = etAdminSearch.text.toString().trim().lowercase()

        val filtered = adminUsersCache.filter { u ->
            if (u.role == "admin") return@filter false
            val isExpired = u.status == "approved" && u.validityPreset != "unlimited" && u.expiresAtMs > 0L && u.expiresAtMs <= now
            val isActive = u.status == "approved" && !isExpired
            val matchesFilter = when (adminFilter) {
                "pending" -> u.status == "pending"
                "active" -> isActive
                else -> true
            }
            if (!matchesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            u.email.lowercase().contains(q) || u.facebookUrl.lowercase().contains(q) || u.deviceModel.lowercase().contains(q)
        }

        if (filtered.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = "Aucun compte dans cette catégorie."
                setTextColor(0xFF94A3B8.toInt())
                textSize = 13f
                setPadding(16, 24, 16, 24)
            }
            llAdminUsersContainer.addView(emptyTv)
            return
        }

        val dp = resources.displayMetrics.density
        val pad = (12 * dp).toInt()
        val gap = (8 * dp).toInt()

        val tierCodes = arrayOf("full", "shorts_profile", "shorts_only", "videos_only")
        val tierLabels = arrayOf("Accès complet (tout)", "Shorts + Profil", "Shorts seul", "Vidéos seul")
        val presetCodes = arrayOf("15m", "5h", "1d", "5d", "1m", "unlimited")
        val presetLabels = arrayOf("15 minutes", "5 heures", "1 jour", "5 jours", "1 mois", "Illimité")

        for (u in filtered) {
            val isExpired = u.status == "approved" && u.validityPreset != "unlimited" && u.expiresAtMs > 0L && u.expiresAtMs <= now
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card)
                setPadding(pad, pad, pad, pad)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (10 * dp).toInt() }
            }

            val badgeText = when {
                u.status == "pending" -> if (u.validityPreset != "none") "PRÉ-CONFIGURÉ · EN ATTENTE" else "EN ATTENTE"
                isExpired -> "EXPIRÉ"
                u.status == "approved" -> "ACTIF"
                u.status == "rejected" -> "REFUSÉ"
                else -> "COUPÉ"
            }
            val badgeColor = when {
                u.status == "pending" -> 0xFFFBBF24.toInt()
                isExpired || u.status == "rejected" || u.status == "revoked" -> 0xFFF87171.toInt()
                else -> 0xFF34D399.toInt()
            }

            val tvMail = TextView(this).apply {
                text = "${u.email}  [$badgeText]"
                setTextColor(badgeColor)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvMail)

            val fbLabel = u.facebookUrl.ifEmpty { "Aucun lien Facebook" }
            val tvFb = TextView(this).apply {
                text = "FB : $fbLabel"
                setTextColor(0xFF38BDF8.toInt())
                textSize = 12f
                setPadding(0, (4 * dp).toInt(), 0, 0)
                if (u.facebookUrl.startsWith("http")) {
                    setOnClickListener {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.facebookUrl)))
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            card.addView(tvFb)

            val devStatus = if (u.deviceId == "unbound") "Téléphone délié" else "${u.deviceModel.ifEmpty { "Android" }} (${u.deviceId})"
            val tvDev = TextView(this).apply {
                text = "Appareil : $devStatus"
                setTextColor(0xFF94A3B8.toInt())
                textSize = 11f
                setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
            }
            card.addView(tvDev)

            val lblAccess = TextView(this).apply {
                text = "Type d'accès :"
                setTextColor(0xFFCBD5E1.toInt())
                textSize = 11f
            }
            card.addView(lblAccess)

            val spTier = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, tierLabels).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                setSelection(tierCodes.indexOf(u.accessTier).coerceAtLeast(0))
            }
            card.addView(spTier)

            val lblDur = TextView(this).apply {
                text = "Durée de licence :"
                setTextColor(0xFFCBD5E1.toInt())
                textSize = 11f
                setPadding(0, (4 * dp).toInt(), 0, 0)
            }
            card.addView(lblDur)

            val defaultPresetIdx = presetCodes.indexOf(u.validityPreset).let { if (it >= 0) it else 2 }
            val spPreset = Spinner(this).apply {
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, presetLabels).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                setSelection(defaultPresetIdx)
            }
            card.addView(spPreset)

            val etNote = EditText(this).apply {
                hint = "Note pour l'utilisateur (optionnel)"
                setText(u.adminNote)
                setTextColor(0xFFF8FAFC.toInt())
                setHintTextColor(0xFF64748B.toInt())
                textSize = 12f
                setBackgroundResource(R.drawable.bg_input)
            }
            card.addView(etNote)

            val btnRow1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, gap, 0, 0)
            }

            val runUpdate = { approveFinal: Boolean, nextStatus: String ->
                val chosenTier = tierCodes[spTier.selectedItemPosition]
                val chosenPreset = presetCodes[spPreset.selectedItemPosition]
                val noteVal = etNote.text.toString().trim()
                tvAdminStatusMsg.text = "Enregistrement pour ${u.email}..."
                tvAdminStatusMsg.setTextColor(0xFFFBBF24.toInt())
                Thread {
                    val (ok, msg) = FirebaseLicenseClient.adminUpdateUserAccess(
                        applicationContext,
                        u.uid,
                        approveFinal,
                        nextStatus,
                        chosenPreset,
                        chosenTier,
                        noteVal
                    )
                    uiHandler.post {
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        if (ok) loadAdminUsers()
                        else {
                            tvAdminStatusMsg.text = msg
                            tvAdminStatusMsg.setTextColor(0xFFFCA5A5.toInt())
                        }
                    }
                }.start()
            }

            if (u.status == "pending") {
                val btnPre = Button(this).apply {
                    text = "Pré-config."
                    textSize = 11f
                    setTextColor(0xFF0A0D12.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF38BDF8.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 }
                    setOnClickListener { runUpdate(false, "pending") }
                }
                val btnApprove = Button(this).apply {
                    text = "Valider"
                    textSize = 11f
                    setTextColor(0xFF0A0D12.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF34D399.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 }
                    setOnClickListener { runUpdate(true, "approved") }
                }
                val btnReject = Button(this).apply {
                    text = "Refuser"
                    textSize = 11f
                    setTextColor(0xFFF8FAFC.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFEF4444.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
                    setOnClickListener { runUpdate(false, "rejected") }
                }
                btnRow1.addView(btnPre)
                btnRow1.addView(btnApprove)
                btnRow1.addView(btnReject)
            } else {
                val btnApply = Button(this).apply {
                    text = if (u.status == "approved" && !isExpired) "Mettre à jour" else "Réactiver"
                    textSize = 11f
                    setTextColor(0xFF0A0D12.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF34D399.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = 6 }
                    setOnClickListener { runUpdate(true, "approved") }
                }
                val btnRevoke = Button(this).apply {
                    text = "Couper"
                    textSize = 11f
                    setTextColor(0xFFF8FAFC.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFFEF4444.toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.9f)
                    setOnClickListener { runUpdate(false, "revoked") }
                }
                btnRow1.addView(btnApply)
                btnRow1.addView(btnRevoke)
            }
            card.addView(btnRow1)

            if (u.deviceId != "unbound" && u.deviceId != "multi_device") {
                val btnUnlink = Button(this).apply {
                    text = "Délier ce téléphone"
                    textSize = 11f
                    setTextColor(0xFFFDE68A.toInt())
                    backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF334155.toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = 4 }
                    setOnClickListener {
                        Thread {
                            val (ok, msg) = FirebaseLicenseClient.adminUnlinkDevice(applicationContext, u.uid, u.deviceId)
                            uiHandler.post {
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                if (ok) loadAdminUsers()
                            }
                        }.start()
                    }
                }
                card.addView(btnUnlink)
            }

            llAdminUsersContainer.addView(card)
        }
    }

    private fun showAuthMessage(msg: String, isError: Boolean) {
        tvAuthFeedback.text = msg
        tvAuthFeedback.setTextColor(if (isError) 0xFFFCA5A5.toInt() else 0xFF34D399.toInt())
        tvAuthFeedback.visibility = View.VISIBLE
    }

    private fun renderAuthState(snap: LicenseSnapshot) {
        adminScreenOpen = false
        btnDashAdmin.visibility = View.GONE
        btnDashRefresh.visibility = View.GONE
        btnAuthLogout.visibility = View.GONE
        screenAuth.visibility = View.GONE
        screenGate.visibility = View.GONE
        screenAdmin.visibility = View.GONE
        screenDashboard.visibility = View.VISIBLE
        tvDashAccountInfo.text = "v1.9.7 · Accès libre (IA Vision)"

        rbModeShortsFast.isEnabled = true
        rbModeShortsFast.alpha = 1f
        rbModeShortsProfile.isEnabled = true
        rbModeShortsProfile.alpha = 1f
        rbModeVideos.isEnabled = true
        rbModeVideos.alpha = 1f
        rbModeFollowOnly.isEnabled = true
        rbModeFollowOnly.alpha = 1f
        btnStartBot.isEnabled = true
        btnStartBot.alpha = 1f
        btnToggleVpn.isEnabled = true
        btnToggleVpn.alpha = 1f
        return
    }

    private fun renderAuthStateLegacy(snap: LicenseSnapshot) {
        val allowed = snap.isBotAllowed() && FirebaseLicenseClient.isAccessAllowedLocally(this)
        if (!allowed && (BotTelemetry.botRunning || BotTelemetry.botAutoPaused)) {
            AfreeBotService.instance?.stopTask("Licence inactive ou expirée")
        }
        if (!snap.isAdmin) {
            adminScreenOpen = false
        }

        val pendingAdminCount = adminUsersCache.count { it.role != "admin" && it.status == "pending" }
        btnDashAdmin.visibility = if (snap.isAdmin) View.VISIBLE else View.GONE
        btnDashAdmin.text = if (pendingAdminCount > 0) "Admin ($pendingAdminCount)" else "Admin"

        val showAuthScreen = snap.gate == LicenseGateState.LOGGED_OUT ||
            (snap.gate == LicenseGateState.ERROR && snap.email.isEmpty())

        if (showAuthScreen) {
            screenAuth.visibility = View.VISIBLE
            screenGate.visibility = View.GONE
            screenDashboard.visibility = View.GONE
            screenAdmin.visibility = View.GONE
            etAuthEmail.visibility = View.VISIBLE
            etAuthPassword.visibility = View.VISIBLE
            etAuthFacebook.visibility = if (authIsRegisterMode) View.VISIBLE else View.GONE
            btnAuthSubmit.text = if (authIsRegisterMode) "CRÉER UN COMPTE" else "SE CONNECTER"
            btnAuthForgotPwd.visibility = if (authIsRegisterMode) View.GONE else View.VISIBLE
            return
        }

        if (allowed && snap.isAdmin && adminScreenOpen) {
            screenAuth.visibility = View.GONE
            screenGate.visibility = View.GONE
            screenDashboard.visibility = View.GONE
            screenAdmin.visibility = View.VISIBLE
            tvAdminEmail.text = snap.email
            return
        }

        if (allowed) {
            screenAuth.visibility = View.GONE
            screenGate.visibility = View.GONE
            screenAdmin.visibility = View.GONE
            screenDashboard.visibility = View.VISIBLE
            tvDashAccountInfo.text = "${snap.email} · ${snap.remainingLabel()}"

            rbModeShortsFast.isEnabled = snap.isModeAllowed(0)
            rbModeShortsFast.alpha = if (rbModeShortsFast.isEnabled) 1f else 0.4f
            rbModeShortsProfile.isEnabled = snap.isModeAllowed(1)
            rbModeShortsProfile.alpha = if (rbModeShortsProfile.isEnabled) 1f else 0.4f
            rbModeVideos.isEnabled = snap.isModeAllowed(2)
            rbModeVideos.alpha = if (rbModeVideos.isEnabled) 1f else 0.4f

            val checkedMode = when (rgMode.checkedRadioButtonId) {
                R.id.rbModeShortsProfile -> 1
                R.id.rbModeVideos -> 2
                else -> 0
            }
            if (!snap.isModeAllowed(checkedMode)) {
                val fallbackMode = (0..2).firstOrNull { snap.isModeAllowed(it) } ?: 0
                when (fallbackMode) {
                    1 -> rbModeShortsProfile.isChecked = true
                    2 -> rbModeVideos.isChecked = true
                    else -> rbModeShortsFast.isChecked = true
                }
                val curCfg = BotConfig.load(this)
                if (curCfg.botMode != fallbackMode) {
                    BotConfig.save(this, curCfg.copy(botMode = fallbackMode))
                }
            }

            btnStartBot.isEnabled = true
            btnStartBot.alpha = 1f
            btnToggleVpn.isEnabled = true
            btnToggleVpn.alpha = 1f
            return
        }

        // Écran 2 strict : Vérification / Attente Admin / Erreur licence
        screenAuth.visibility = View.GONE
        screenGate.visibility = View.VISIBLE
        screenDashboard.visibility = View.GONE
        screenAdmin.visibility = View.GONE

        tvGateEmail.text = snap.email
        tvGateEmail.visibility = if (snap.email.isNotEmpty()) View.VISIBLE else View.GONE

        when (snap.gate) {
            LicenseGateState.NEEDS_FACEBOOK_LINK -> {
                tvGateTitle.text = "Finaliser votre inscription"
                tvGateTitle.setTextColor(0xFF38BDF8.toInt())
                tvGateSubtitle.text = "Entrez le lien de votre profil Facebook pour lier ce téléphone et envoyer la demande à l'administrateur."
                etGateFacebook.visibility = View.VISIBLE
                btnGateSubmitFb.visibility = View.VISIBLE
                btnAuthResendEmail.visibility = View.GONE
            }
            LicenseGateState.EMAIL_NOT_VERIFIED -> {
                tvGateTitle.text = "Vérification de l'e-mail"
                tvGateTitle.setTextColor(0xFFFBBF24.toInt())
                tvGateSubtitle.text = "Un lien de confirmation a été envoyé à votre adresse. Cliquez dessus puis appuyez sur « Actualiser mon statut »."
                etGateFacebook.visibility = View.GONE
                btnGateSubmitFb.visibility = View.GONE
                btnAuthResendEmail.visibility = View.VISIBLE
            }
            LicenseGateState.PENDING_APPROVAL -> {
                tvGateTitle.text = "En attente de validation Admin"
                tvGateTitle.setTextColor(0xFFFBBF24.toInt())
                tvGateSubtitle.text = if (snap.validityPreset != "none") {
                    "Votre accès a été pré-configuré (${snap.accessTierLabel()} · ${snap.validityPreset}). En attente de la validation finale de l'administrateur."
                } else {
                    "Votre compte est confirmé et associé à ce téléphone. L'administrateur va choisir votre type d'accès puis valider votre compte."
                }
                etGateFacebook.visibility = View.GONE
                btnGateSubmitFb.visibility = View.GONE
                btnAuthResendEmail.visibility = View.GONE
            }
            else -> {
                tvGateTitle.text = "Accès bloqué ou expiré"
                tvGateTitle.setTextColor(0xFFF87171.toInt())
                tvGateSubtitle.text = snap.message.ifEmpty { "Votre licence est expirée, refusée ou liée à un autre appareil." }
                etGateFacebook.visibility = View.GONE
                btnGateSubmitFb.visibility = View.GONE
                btnAuthResendEmail.visibility = View.GONE
            }
        }

        if (snap.adminNote.isNotEmpty()) {
            tvGateNote.text = "Note Admin : ${snap.adminNote}"
            tvGateNote.setTextColor(0xFFFDE68A.toInt())
            tvGateNote.visibility = View.VISIBLE
        } else {
            tvGateNote.visibility = View.GONE
        }
    }

    private fun refreshStatus() {
        val cfg = BotConfig.load(this)
        val snap = FirebaseLicenseClient.currentSnapshot(this)
        renderAuthState(snap)
        val accOk = isAccessibilityEnabled()
        tvAccessStatus.text = if (accOk) "Accessibilité : active" else "Accessibilité : inactive (à activer)"
        tvAccessStatus.setTextColor(if (accOk) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
        tvTargetPackage.text = "Appli cible : ${cfg.targetPackage}"
        tvDeviceProfile.text = "Calibration auto : ${DeviceProfile.detect(this).summaryLabel()}"
        tvAiVision.text = BotTelemetry.aiScreenText

        tvVpnStatus.text = if (BotTelemetry.vpnRunning) {
            "Bloqueur médias VPN : ACTIF (${BotTelemetry.blockedDnsCount.get()} coupés)"
        } else {
            "Bloqueur médias VPN : arrêté"
        }
        tvVpnStatus.setTextColor(if (BotTelemetry.vpnRunning) 0xFF34D399.toInt() else 0xFFA1A1AA.toInt())

        btnToggleVpn.text = if (BotTelemetry.vpnRunning) "ARRÊTER LE BLOQUEUR MÉDIAS (VPN)" else "ACTIVER BLOQUEUR MÉDIAS (VPN)"
        tvBotState.text = "État : ${BotTelemetry.statusText}"
        btnStartBot.text = when {
            BotTelemetry.botRunning -> "ARRÊTER LA TÂCHE AFREE"
            BotTelemetry.botAutoPaused -> "ARRÊTER (EN PAUSE AUTO)"
            else -> "DÉMARRER LA TÂCHE AFREE"
        }

        val isFollowOnly = cfg.botMode == 3
        tvLikesLabel.text = if (isFollowOnly) "Follows" else "Likés"
        tvSkippedLabel.text = if (isFollowOnly) "Déjà suivis" else "Déjà likés"
        tvLikesCount.text = if (isFollowOnly) BotTelemetry.followsCount.get().toString() else BotTelemetry.likesCount.get().toString()
        tvSkippedCount.text = BotTelemetry.skippedAlreadyLiked.get().toString()
        tvVideosCount.text = BotTelemetry.profilesVisited.get().toString()
        tvBlockedCount.text = BotTelemetry.blockedDnsCount.get().toString()
        tvActiveTime.text = BotTelemetry.formatActiveDuration()
        tvLogs.text = BotTelemetry.readLogs()
    }
}
