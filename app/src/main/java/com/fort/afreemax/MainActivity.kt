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
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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

    private lateinit var tvAuthStatusBadge: TextView
    private lateinit var tvDeviceIdInfo: TextView
    private lateinit var llAuthFormContainer: LinearLayout
    private lateinit var btnAuthModeLogin: Button
    private lateinit var btnAuthModeRegister: Button
    private lateinit var etAuthEmail: EditText
    private lateinit var etAuthFacebook: EditText
    private lateinit var etAuthPassword: EditText
    private lateinit var btnAuthSubmit: Button
    private lateinit var tvAuthFeedback: TextView
    private lateinit var btnAuthVerifyRefresh: Button
    private lateinit var btnAuthResendEmail: Button
    private lateinit var btnAuthLogout: Button
    private var authIsRegisterMode = false
    private var lastAuthSilentSyncMs = 0L

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpnStatus: TextView
    private lateinit var tvTargetPackage: TextView
    private lateinit var tvDeviceProfile: TextView
    private lateinit var tvAiVision: TextView
    private lateinit var tvBotState: TextView
    private lateinit var tvLikesCount: TextView
    private lateinit var tvSkippedCount: TextView
    private lateinit var tvVideosCount: TextView
    private lateinit var tvBlockedCount: TextView
    private lateinit var tvLogs: TextView
    private lateinit var btnToggleVpn: Button
    private lateinit var btnStartBot: Button
    private lateinit var btnToggleManualCoords: Button
    private lateinit var llManualCoords: LinearLayout

    private lateinit var rgMode: RadioGroup
    private lateinit var rbModeShortsFast: RadioButton
    private lateinit var rbModeShortsProfile: RadioButton
    private lateinit var rbModeVideos: RadioButton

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

        tvAuthStatusBadge = findViewById(R.id.tvAuthStatusBadge)
        tvDeviceIdInfo = findViewById(R.id.tvDeviceIdInfo)
        llAuthFormContainer = findViewById(R.id.llAuthFormContainer)
        btnAuthModeLogin = findViewById(R.id.btnAuthModeLogin)
        btnAuthModeRegister = findViewById(R.id.btnAuthModeRegister)
        etAuthEmail = findViewById(R.id.etAuthEmail)
        etAuthFacebook = findViewById(R.id.etAuthFacebook)
        etAuthPassword = findViewById(R.id.etAuthPassword)
        btnAuthSubmit = findViewById(R.id.btnAuthSubmit)
        tvAuthFeedback = findViewById(R.id.tvAuthFeedback)
        btnAuthVerifyRefresh = findViewById(R.id.btnAuthVerifyRefresh)
        btnAuthResendEmail = findViewById(R.id.btnAuthResendEmail)
        btnAuthLogout = findViewById(R.id.btnAuthLogout)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpnStatus = findViewById(R.id.tvVpnStatus)
        tvTargetPackage = findViewById(R.id.tvTargetPackage)
        tvDeviceProfile = findViewById(R.id.tvDeviceProfile)
        tvAiVision = findViewById(R.id.tvAiVision)
        tvBotState = findViewById(R.id.tvBotState)
        tvLikesCount = findViewById(R.id.tvLikesCount)
        tvSkippedCount = findViewById(R.id.tvSkippedCount)
        tvVideosCount = findViewById(R.id.tvVideosCount)
        tvBlockedCount = findViewById(R.id.tvBlockedCount)
        tvLogs = findViewById(R.id.tvLogs)
        btnToggleVpn = findViewById(R.id.btnToggleVpn)
        btnStartBot = findViewById(R.id.btnStartBot)
        btnToggleManualCoords = findViewById(R.id.btnToggleManualCoords)
        llManualCoords = findViewById(R.id.llManualCoords)

        rgMode = findViewById(R.id.rgMode)
        rbModeShortsFast = findViewById(R.id.rbModeShortsFast)
        rbModeShortsProfile = findViewById(R.id.rbModeShortsProfile)
        rbModeVideos = findViewById(R.id.rbModeVideos)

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
        val snap = FirebaseLicenseClient.currentSnapshot(this)
        if (snap.gate != LicenseGateState.LOGGED_OUT && android.os.SystemClock.elapsedRealtime() - lastAuthSilentSyncMs > 15_000L) {
            lastAuthSilentSyncMs = android.os.SystemClock.elapsedRealtime()
            Thread {
                val res = FirebaseLicenseClient.refreshLicense(applicationContext)
                uiHandler.post { renderAuthState(res) }
            }.start()
        }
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
            enableVisionAi = swVisionAi.isChecked,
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

    private fun setupAuthUiHandlers() {
        tvDeviceIdInfo.text = "Appareil : ${FirebaseLicenseClient.getDeviceModelLabel()} (${FirebaseLicenseClient.getDeviceId(this)})"
        val updateModeVisuals = {
            etAuthFacebook.visibility = if (authIsRegisterMode) View.VISIBLE else View.GONE
            btnAuthSubmit.text = if (authIsRegisterMode) "CRÉER UN COMPTE" else "SE CONNECTER"
            btnAuthModeLogin.setTextColor(if (!authIsRegisterMode) 0xFFF59E0B.toInt() else 0xFFA1A1AA.toInt())
            btnAuthModeRegister.setTextColor(if (authIsRegisterMode) 0xFFF59E0B.toInt() else 0xFFA1A1AA.toInt())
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
            val snap = FirebaseLicenseClient.currentSnapshot(this)
            if (snap.gate == LicenseGateState.NEEDS_FACEBOOK_LINK) {
                val fb = etAuthFacebook.text.toString()
                btnAuthSubmit.isEnabled = false
                Thread {
                    val res = FirebaseLicenseClient.submitFacebookProfileAndBind(applicationContext, fb)
                    uiHandler.post {
                        btnAuthSubmit.isEnabled = true
                        renderAuthState(res)
                    }
                }.start()
                return@setOnClickListener
            }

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
                    renderAuthState(res)
                    if (res.gate == LicenseGateState.EMAIL_NOT_VERIFIED) {
                        showAuthMessage("E-mail de confirmation envoyé ! Cliquez sur le lien reçu puis sur « Actualiser statut ».", isError = false)
                    } else if (res.gate == LicenseGateState.ERROR) {
                        showAuthMessage(res.message, isError = true)
                    }
                }
            }.start()
        }

        btnAuthVerifyRefresh.setOnClickListener {
            btnAuthVerifyRefresh.isEnabled = false
            Thread {
                val res = FirebaseLicenseClient.refreshLicense(applicationContext)
                uiHandler.post {
                    btnAuthVerifyRefresh.isEnabled = true
                    renderAuthState(res)
                    if (res.gate == LicenseGateState.ERROR) showAuthMessage(res.message, isError = true)
                }
            }.start()
        }

        btnAuthResendEmail.setOnClickListener {
            btnAuthResendEmail.isEnabled = false
            Thread {
                val sent = FirebaseLicenseClient.sendVerificationEmail(applicationContext)
                uiHandler.post {
                    btnAuthResendEmail.isEnabled = true
                    showAuthMessage(if (sent) "Lien de vérification renvoyé !" else "Patientez un instant avant de renvoyer.", isError = !sent)
                }
            }.start()
        }

        btnAuthLogout.setOnClickListener {
            AfreeBotService.instance?.stopTask("Déconnexion")
            FirebaseLicenseClient.logout(this)
            tvAuthFeedback.visibility = View.GONE
            renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
        }

        renderAuthState(FirebaseLicenseClient.currentSnapshot(this))
    }

    private fun showAuthMessage(msg: String, isError: Boolean) {
        tvAuthFeedback.text = msg
        tvAuthFeedback.setTextColor(if (isError) 0xFFFCA5A5.toInt() else 0xFF34D399.toInt())
        tvAuthFeedback.visibility = View.VISIBLE
    }

    private fun renderAuthState(snap: LicenseSnapshot) {
        val allowed = snap.isBotAllowed() && FirebaseLicenseClient.isAccessAllowedLocally(this)
        btnStartBot.isEnabled = allowed
        btnStartBot.alpha = if (allowed) 1f else 0.45f
        btnToggleVpn.isEnabled = allowed
        btnToggleVpn.alpha = if (allowed) 1f else 0.45f

        when (snap.gate) {
            LicenseGateState.LOGGED_OUT -> {
                tvAuthStatusBadge.text = "Compte : non connecté"
                tvAuthStatusBadge.setTextColor(0xFFFBBF24.toInt())
                llAuthFormContainer.visibility = View.VISIBLE
                etAuthEmail.visibility = View.VISIBLE
                etAuthPassword.visibility = View.VISIBLE
                btnAuthVerifyRefresh.visibility = View.GONE
                btnAuthResendEmail.visibility = View.GONE
                btnAuthLogout.visibility = View.GONE
            }
            LicenseGateState.NEEDS_FACEBOOK_LINK -> {
                tvAuthStatusBadge.text = "Finaliser : entrez votre lien Facebook"
                tvAuthStatusBadge.setTextColor(0xFF38BDF8.toInt())
                llAuthFormContainer.visibility = View.VISIBLE
                etAuthEmail.visibility = View.GONE
                etAuthPassword.visibility = View.GONE
                etAuthFacebook.visibility = View.VISIBLE
                btnAuthSubmit.text = "ENVOYER DEMANDE ADMIN"
                btnAuthVerifyRefresh.visibility = View.GONE
                btnAuthResendEmail.visibility = View.GONE
                btnAuthLogout.visibility = View.VISIBLE
            }
            LicenseGateState.EMAIL_NOT_VERIFIED -> {
                tvAuthStatusBadge.text = "E-mail non vérifié (${snap.email})"
                tvAuthStatusBadge.setTextColor(0xFFFBBF24.toInt())
                llAuthFormContainer.visibility = View.GONE
                btnAuthVerifyRefresh.visibility = View.VISIBLE
                btnAuthResendEmail.visibility = View.VISIBLE
                btnAuthLogout.visibility = View.VISIBLE
            }
            LicenseGateState.APPROVED_ACTIVE -> {
                tvAuthStatusBadge.text = "${snap.email} · ${snap.remainingLabel()}"
                tvAuthStatusBadge.setTextColor(0xFF34D399.toInt())
                llAuthFormContainer.visibility = View.GONE
                btnAuthVerifyRefresh.visibility = View.VISIBLE
                btnAuthResendEmail.visibility = View.GONE
                btnAuthLogout.visibility = View.VISIBLE
            }
            LicenseGateState.PENDING_APPROVAL -> {
                tvAuthStatusBadge.text = "${snap.email} · En attente d'approbation Admin"
                tvAuthStatusBadge.setTextColor(0xFFFBBF24.toInt())
                llAuthFormContainer.visibility = View.GONE
                btnAuthVerifyRefresh.visibility = View.VISIBLE
                btnAuthResendEmail.visibility = View.GONE
                btnAuthLogout.visibility = View.VISIBLE
            }
            else -> {
                tvAuthStatusBadge.text = "${snap.email.ifEmpty { "Accès bloqué" }} · ${snap.message}"
                tvAuthStatusBadge.setTextColor(0xFFF87171.toInt())
                llAuthFormContainer.visibility = if (snap.email.isEmpty()) View.VISIBLE else View.GONE
                btnAuthVerifyRefresh.visibility = if (snap.email.isEmpty()) View.GONE else View.VISIBLE
                btnAuthResendEmail.visibility = View.GONE
                btnAuthLogout.visibility = if (snap.email.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        if (snap.adminNote.isNotEmpty() && snap.gate != LicenseGateState.LOGGED_OUT) {
            showAuthMessage("Note Admin : ${snap.adminNote}", isError = !allowed)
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
        btnStartBot.text = if (BotTelemetry.botRunning) "ARRÊTER LA TÂCHE AFREE" else "DÉMARRER LA TÂCHE AFREE"

        tvLikesCount.text = BotTelemetry.likesCount.get().toString()
        tvSkippedCount.text = BotTelemetry.skippedAlreadyLiked.get().toString()
        tvVideosCount.text = BotTelemetry.profilesVisited.get().toString()
        tvBlockedCount.text = BotTelemetry.blockedDnsCount.get().toString()
        tvLogs.text = BotTelemetry.readLogs()
    }
}
