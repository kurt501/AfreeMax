package com.fort.afreemax

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class LicenseGateState {
    LOGGED_OUT,
    EMAIL_NOT_VERIFIED,
    NEEDS_FACEBOOK_LINK,
    PENDING_APPROVAL,
    APPROVED_ACTIVE,
    EXPIRED,
    REJECTED_OR_REVOKED,
    DEVICE_USED_BY_OTHER,
    WRONG_DEVICE,
    ERROR
}

data class LicenseSnapshot(
    val gate: LicenseGateState,
    val email: String,
    val facebookUrl: String,
    val status: String,
    val validityPreset: String,
    val accessTier: String,
    val expiresAtMs: Long,
    val isAdmin: Boolean,
    val deviceId: String,
    val adminNote: String,
    val message: String,
    val trustedNowMs: Long
) {
    fun isBotAllowed(): Boolean = gate == LicenseGateState.APPROVED_ACTIVE

    fun isModeAllowed(mode: Int): Boolean {
        if (isAdmin) return true
        return when (accessTier) {
            "shorts_only" -> mode == 0
            "shorts_profile" -> mode == 0 || mode == 1
            "videos_only" -> mode == 2
            else -> true
        }
    }

    fun accessTierLabel(): String = when (accessTier) {
        "shorts_profile" -> "Shorts + Profil"
        "shorts_only" -> "Shorts seul"
        "videos_only" -> "Vidéos seul"
        else -> "Accès complet"
    }

    fun remainingLabel(): String {
        if (isAdmin) return "Admin Multi-Appareils (Illimité)"
        if (gate != LicenseGateState.APPROVED_ACTIVE) return message
        val tierTag = accessTierLabel()
        if (validityPreset == "unlimited" || expiresAtMs <= 0L) return "$tierTag · Illimité ✓"
        val now = if (trustedNowMs > 0L) trustedNowMs else return "Synchronisation..."
        val diff = (expiresAtMs - now).coerceAtLeast(0L)
        val totalSec = diff / 1000L
        val d = totalSec / 86400L
        val hr = (totalSec % 86400L) / 3600L
        val min = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        return when {
            d > 0 -> "$tierTag · reste ${d}j ${hr}h ${min}m"
            hr > 0 -> "$tierTag · reste ${hr}h ${min}m"
            min > 0 -> "$tierTag · reste ${min}m ${sec}s"
            else -> "$tierTag · reste ${sec}s"
        }
    }
}

data class AdminUserEntry(
    val uid: String,
    val email: String,
    val facebookUrl: String,
    val deviceId: String,
    val deviceModel: String,
    val role: String,
    val status: String,
    val validityPreset: String,
    val accessTier: String,
    val expiresAtMs: Long,
    val adminNote: String
)

object FirebaseLicenseClient {
    private const val PREFS = "afreemax_license_prefs"
    private const val ADMIN_EMAIL = "stiveolivierflorian501@gmail.com"
    private const val FIREBASE_API_KEY = "AIzaSyAWAaahO-VdZTXDJYgz6Jvu65wKM6MfBQk"
    private const val FIREBASE_PROJECT_ID = "alien-hash-8g33w"
    private const val FIRESTORE_DB_ID = "ai-studio-instaflowautomat-e8fdd44b-b766-423f-a8e6-0d4cc7b26b6c"

    private val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    private val FB_REGEX = Regex("^https?://([a-zA-Z0-9-]+\\.)?(facebook\\.com|fb\\.com)/.+$")

    fun getDeviceId(ctx: Context): String {
        val raw = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: ""
        } catch (_: Exception) {
            ""
        }
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_-]"), "")
        if (cleaned.length >= 6) return "and_$cleaned"
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cached = p.getString("fallbackDeviceId", null)
        if (!cached.isNullOrBlank()) return cached
        val gen = "and_" + UUID.randomUUID().toString().replace("-", "").take(16)
        p.edit().putString("fallbackDeviceId", gen).apply()
        return gen
    }

    fun getDeviceModelLabel(): String {
        val mfg = (Build.MANUFACTURER ?: "").trim()
        val mod = (Build.MODEL ?: "").trim()
        val combined = listOf(mfg, mod).filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { "Android" }
        return if (combined.length > 80) combined.take(80) else combined
    }

    fun trustedNowMs(ctx: Context): Long {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val serverAnchor = p.getLong("serverTimeAnchorMs", 0L)
        val elapsedAnchor = p.getLong("serverElapsedAnchorMs", 0L)
        if (serverAnchor <= 0L || elapsedAnchor <= 0L) return 0L
        val delta = (SystemClock.elapsedRealtime() - elapsedAnchor).coerceAtLeast(0L)
        return serverAnchor + delta
    }

    fun currentSnapshot(ctx: Context): LicenseSnapshot {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val uid = p.getString("uid", "") ?: ""
        val email = p.getString("email", "") ?: ""
        val fb = p.getString("facebookUrl", "") ?: ""
        val status = p.getString("status", "") ?: ""
        val preset = p.getString("validityPreset", "none") ?: "none"
        val tier = (p.getString("accessTier", "full") ?: "full").ifBlank { "full" }
        val expiresAtMs = p.getLong("expiresAtMs", 0L)
        val isAdmin = p.getBoolean("isAdmin", false)
        val verified = p.getBoolean("emailVerified", false)
        val boundDevice = p.getString("boundDeviceId", "") ?: ""
        val adminNote = p.getString("adminNote", "") ?: ""
        val gateStr = p.getString("gateState", LicenseGateState.LOGGED_OUT.name) ?: LicenseGateState.LOGGED_OUT.name
        val savedMsg = p.getString("gateMessage", "Connectez-vous pour débloquer le bot") ?: ""
        val myDev = getDeviceId(ctx)
        val now = trustedNowMs(ctx)

        if (uid.isEmpty()) {
            return LicenseSnapshot(LicenseGateState.LOGGED_OUT, "", "", "", "none", "full", 0L, false, myDev, "", "Non connecté", now)
        }
        if (!verified) {
            return LicenseSnapshot(LicenseGateState.EMAIL_NOT_VERIFIED, email, fb, status, preset, tier, expiresAtMs, isAdmin, myDev, adminNote, "Vérifiez votre e-mail puis appuyez sur Actualiser", now)
        }
        if (isAdmin && email.equals(ADMIN_EMAIL, ignoreCase = true)) {
            return LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", "unlimited", "full", 0L, true, "multi_device", adminNote, "Admin Multi-Appareils", now)
        }
        if (gateStr == LicenseGateState.DEVICE_USED_BY_OTHER.name || gateStr == LicenseGateState.WRONG_DEVICE.name || gateStr == LicenseGateState.NEEDS_FACEBOOK_LINK.name) {
            return LicenseSnapshot(LicenseGateState.valueOf(gateStr), email, fb, status, preset, tier, expiresAtMs, false, myDev, adminNote, savedMsg, now)
        }
        if (boundDevice.isNotEmpty() && boundDevice != "unbound" && boundDevice != myDev) {
            return LicenseSnapshot(LicenseGateState.WRONG_DEVICE, email, fb, status, preset, tier, expiresAtMs, false, myDev, adminNote, "Compte déjà lié à un autre téléphone", now)
        }
        return when (status) {
            "approved" -> {
                if (preset != "unlimited") {
                    if (now <= 0L || expiresAtMs <= 0L || now >= expiresAtMs) {
                        LicenseSnapshot(LicenseGateState.EXPIRED, email, fb, "approved", preset, tier, expiresAtMs, false, myDev, adminNote, "Abonnement expiré", now)
                    } else {
                        LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", preset, tier, expiresAtMs, false, myDev, adminNote, "Accès actif", now)
                    }
                } else {
                    LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", "unlimited", tier, 0L, false, myDev, adminNote, "Accès illimité", now)
                }
            }
            "rejected", "revoked" -> LicenseSnapshot(LicenseGateState.REJECTED_OR_REVOKED, email, fb, status, preset, tier, expiresAtMs, false, myDev, adminNote, "Accès refusé ou coupé par l'administrateur", now)
            else -> {
                val pendingMsg = if (preset != "none") {
                    "Accès pré-configuré (${tierLabel(tier)} · $preset) · En attente de validation finale"
                } else {
                    "En attente d'approbation Admin"
                }
                LicenseSnapshot(LicenseGateState.PENDING_APPROVAL, email, fb, "pending", preset, tier, expiresAtMs, false, myDev, adminNote, pendingMsg, now)
            }
        }
    }

    private fun tierLabel(tier: String): String = when (tier) {
        "shorts_profile" -> "Shorts + Profil"
        "shorts_only" -> "Shorts seul"
        "videos_only" -> "Vidéos seul"
        else -> "Accès complet"
    }

    fun isAccessAllowedLocally(ctx: Context): Boolean {
        val snap = currentSnapshot(ctx)
        if (!snap.isBotAllowed()) return false
        if (snap.isAdmin) return true
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastSync = p.getLong("serverElapsedAnchorMs", 0L)
        return lastSync > 0L && (SystemClock.elapsedRealtime() - lastSync) <= 900_000L
    }

    fun normalizeFacebook(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val withProto = if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
        return try {
            val u = URL(withProto)
            val proto = u.protocol.lowercase()
            if (proto != "http" && proto != "https") return null
            val host = u.host.lowercase()
            val isFb = host == "facebook.com" || host.endsWith(".facebook.com") || host == "fb.com" || host.endsWith(".fb.com")
            if (!isFb) return null
            val filePart = (u.file ?: "").ifEmpty { "/" }
            val rebuilt = "$proto://$host$filePart".take(240)
            if (rebuilt.length in 12..240 && FB_REGEX.matches(rebuilt)) rebuilt else null
        } catch (_: Exception) {
            null
        }
    }

    fun logout(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun signIn(ctx: Context, emailInput: String, password: String): LicenseSnapshot {
        val cleanEmail = emailInput.trim()
        if (!EMAIL_REGEX.matches(cleanEmail) || password.length < 6) {
            return errSnapshot(ctx, "E-mail ou mot de passe invalide (6+ car.)")
        }
        val body = JSONObject().apply {
            put("email", cleanEmail)
            put("password", password)
            put("returnSecureToken", true)
        }
        val res = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$FIREBASE_API_KEY", body, null)
            ?: return errSnapshot(ctx, "Erreur réseau Firebase")
        if (res.optInt("_httpCode", 500) !in 200..299) {
            return errSnapshot(ctx, parseAuthError(res))
        }
        val uid = res.optString("localId", "")
        val idToken = res.optString("idToken", "")
        val refreshToken = res.optString("refreshToken", "")
        val email = res.optString("email", cleanEmail)
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit()
            .putString("uid", uid)
            .putString("email", email)
            .putString("idToken", idToken)
            .putString("refreshToken", refreshToken)
            .putBoolean("emailVerified", false)
            .putString("gateState", "")
            .putString("gateMessage", "")
            .putLong("tokenFetchedAtMs", SystemClock.elapsedRealtime())
            .apply()
        return refreshLicense(ctx, forceTokenRefresh = false)
    }

    fun register(ctx: Context, emailInput: String, fbInput: String, password: String): LicenseSnapshot {
        val cleanEmail = emailInput.trim()
        if (!EMAIL_REGEX.matches(cleanEmail) || cleanEmail.length > 160) {
            return errSnapshot(ctx, "Adresse e-mail invalide")
        }
        val cleanFb = if (cleanEmail.equals(ADMIN_EMAIL, ignoreCase = true) && fbInput.trim().isEmpty()) {
            "https://www.facebook.com/fort.afreemax"
        } else {
            normalizeFacebook(fbInput)
                ?: return errSnapshot(ctx, "Lien Facebook invalide (ex: https://facebook.com/mon.profil)")
        }
        if (password.length < 6) {
            return errSnapshot(ctx, "Mot de passe : 6 caractères minimum")
        }
        val body = JSONObject().apply {
            put("email", cleanEmail)
            put("password", password)
            put("returnSecureToken", true)
        }
        val res = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$FIREBASE_API_KEY", body, null)
            ?: return errSnapshot(ctx, "Erreur réseau Firebase")
        if (res.optInt("_httpCode", 500) !in 200..299) {
            return errSnapshot(ctx, parseAuthError(res))
        }
        val uid = res.optString("localId", "")
        val idToken = res.optString("idToken", "")
        val refreshToken = res.optString("refreshToken", "")
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit()
            .putString("uid", uid)
            .putString("email", cleanEmail)
            .putString("facebookDraft", cleanFb)
            .putString("facebookUrl", cleanFb)
            .putString("idToken", idToken)
            .putString("refreshToken", refreshToken)
            .putBoolean("emailVerified", false)
            .putString("gateState", LicenseGateState.EMAIL_NOT_VERIFIED.name)
            .putLong("tokenFetchedAtMs", SystemClock.elapsedRealtime())
            .apply()

        sendVerificationEmail(ctx)
        return currentSnapshot(ctx)
    }

    fun sendVerificationEmail(ctx: Context): Boolean {
        val idToken = ensureFreshIdToken(ctx) ?: return false
        val body = JSONObject().apply {
            put("requestType", "VERIFY_EMAIL")
            put("idToken", idToken)
        }
        val res = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=$FIREBASE_API_KEY", body, null)
        return res != null && res.optInt("_httpCode", 500) in 200..299
    }

    fun sendPasswordReset(ctx: Context, emailInput: String): Pair<Boolean, String> {
        val cleanEmail = emailInput.trim()
        if (!EMAIL_REGEX.matches(cleanEmail)) {
            return Pair(false, "Entrez d'abord votre adresse e-mail valide.")
        }
        val body = JSONObject().apply {
            put("requestType", "PASSWORD_RESET")
            put("email", cleanEmail)
        }
        val res = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:sendOobCode?key=$FIREBASE_API_KEY", body, null)
            ?: return Pair(false, "Erreur réseau Firebase")
        if (res.optInt("_httpCode", 500) in 200..299) {
            return Pair(true, "E-mail envoyé à $cleanEmail ! Ouvrez le lien reçu (vérifiez spams) pour créer votre mot de passe.")
        }
        return Pair(false, parseAuthError(res))
    }

    fun submitFacebookProfileAndBind(ctx: Context, fbInput: String): LicenseSnapshot {
        val cleanFb = normalizeFacebook(fbInput)
            ?: return errSnapshot(ctx, "Lien Facebook invalide")
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("facebookDraft", cleanFb).apply()
        return refreshLicense(ctx)
    }

    fun refreshLicense(ctx: Context, forceTokenRefresh: Boolean = false): LicenseSnapshot {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val uid = p.getString("uid", "") ?: ""
        if (uid.isEmpty()) return currentSnapshot(ctx)

        var idToken = ensureFreshIdToken(ctx, forceRefresh = forceTokenRefresh)
            ?: return errSnapshot(ctx, "Réseau momentanément indisponible")

        val prevVerified = p.getBoolean("emailVerified", false)
        var verifiedNow = prevVerified
        val lookupBody = JSONObject().apply { put("idToken", idToken) }
        val lookupRes = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=$FIREBASE_API_KEY", lookupBody, null)
        if (lookupRes != null && lookupRes.optInt("_httpCode", 500) in 200..299) {
            val users = lookupRes.optJSONArray("users")
            if (users != null && users.length() > 0) {
                val u0 = users.getJSONObject(0)
                verifiedNow = u0.optBoolean("emailVerified", false)
                val email = u0.optString("email", p.getString("email", "") ?: "")
                p.edit().putBoolean("emailVerified", verifiedNow).putString("email", email).apply()
                if (!verifiedNow) {
                    p.edit().putString("gateState", LicenseGateState.EMAIL_NOT_VERIFIED.name).apply()
                    return currentSnapshot(ctx)
                }
                // CRITIQUE : si l'utilisateur vient tout juste de confirmer son e-mail,
                // l'ancien idToken JWT contient encore email_verified=false (sinon Firestore renvoie 403).
                if (!prevVerified && !forceTokenRefresh) {
                    idToken = ensureFreshIdToken(ctx, forceRefresh = true) ?: idToken
                }
            }
        }

        val email = p.getString("email", "") ?: ""
        val isAdminEmail = email.equals(ADMIN_EMAIL, ignoreCase = true)
        val userDocUrl = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$uid"
        val getRes = getJson(ctx, userDocUrl, idToken)
            ?: return errSnapshot(ctx, "Coupure passagère : serveur inaccessible")

        val code = getRes.optInt("_httpCode", 500)
        if ((code == 401 || code == 403) && !forceTokenRefresh) {
            return refreshLicense(ctx, forceTokenRefresh = true)
        }
        if (code >= 500 || code == 429) {
            return errSnapshot(ctx, "Serveur temporairement indisponible (HTTP $code)")
        }
        if (code == 404) {
            if (isAdminEmail) {
                val ok = createAdminDoc(ctx, idToken, uid, email)
                if (!ok.first) return errSnapshot(ctx, ok.second)
                return refreshAfterAdminCreate(ctx, userDocUrl, idToken)
            }
            val draftFb = p.getString("facebookDraft", "") ?: ""
            val cleanFb = normalizeFacebook(draftFb)
            if (cleanFb == null) {
                p.edit().putString("gateState", LicenseGateState.NEEDS_FACEBOOK_LINK.name)
                    .putString("gateMessage", "Indiquez votre lien Facebook pour finaliser")
                    .apply()
                return currentSnapshot(ctx)
            }
            val boundRes = commitCreateUserWithDeviceLock(ctx, idToken, uid, email, cleanFb)
            if (!boundRes.first) {
                if (boundRes.second == "DEVICE_LOCKED") {
                    p.edit().putString("gateState", LicenseGateState.DEVICE_USED_BY_OTHER.name)
                        .putString("gateMessage", "Ce téléphone est déjà lié à un autre compte (1 compte par appareil).")
                        .apply()
                    return currentSnapshot(ctx)
                }
                return errSnapshot(ctx, boundRes.second)
            }
            val reFetch = getJson(ctx, userDocUrl, idToken)
                ?: return errSnapshot(ctx, "Erreur lecture profil")
            return parseAndPersistUserDoc(ctx, reFetch, email, isAdminEmail)
        }

        if (code !in 200..299) {
            val detail = getRes.optJSONObject("error")?.optString("message", "") ?: ""
            if (code == 403 && !verifiedNow) {
                p.edit().putString("gateState", LicenseGateState.EMAIL_NOT_VERIFIED.name).apply()
                return currentSnapshot(ctx)
            }
            return errSnapshot(ctx, if (detail.isNotEmpty()) "Accès refusé ($code) : $detail" else "Accès Firestore refusé (code $code)")
        }

        val fields = getRes.optJSONObject("fields") ?: return errSnapshot(ctx, "Profil invalide")
        val boundDevice = strField(fields, "deviceId")
        val myDevice = getDeviceId(ctx)

        if (!isAdminEmail && boundDevice == "unbound") {
            val boundNow = commitBindDeviceToExistingUser(ctx, idToken, uid, email)
            if (!boundNow.first) {
                if (boundNow.second == "DEVICE_LOCKED") {
                    p.edit().putString("gateState", LicenseGateState.DEVICE_USED_BY_OTHER.name)
                        .putString("gateMessage", "Ce téléphone est déjà lié à un autre compte.")
                        .apply()
                    return currentSnapshot(ctx)
                }
                return errSnapshot(ctx, boundNow.second)
            }
            val reFetch = getJson(ctx, userDocUrl, idToken) ?: getRes
            return parseAndPersistUserDoc(ctx, reFetch, email, false)
        }

        if (!isAdminEmail && boundDevice != myDevice) {
            p.edit()
                .putString("boundDeviceId", boundDevice)
                .putString("gateState", LicenseGateState.WRONG_DEVICE.name)
                .putString("gateMessage", "Ce compte est déjà lié à un autre téléphone. Demandez à l'admin de le délier.")
                .apply()
            return currentSnapshot(ctx)
        }

        return parseAndPersistUserDoc(ctx, getRes, email, isAdminEmail)
    }

    fun adminFetchUsers(ctx: Context, forceTokenRefresh: Boolean = false): Pair<List<AdminUserEntry>, String?> {
        val idToken = ensureFreshIdToken(ctx, forceRefresh = forceTokenRefresh)
            ?: return Pair(emptyList(), "Réseau indisponible")
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users?pageSize=200"
        val res = getJson(ctx, url, idToken) ?: return Pair(emptyList(), "Serveur inaccessible")
        val code = res.optInt("_httpCode", 500)
        if ((code == 401 || code == 403) && !forceTokenRefresh) {
            return adminFetchUsers(ctx, forceTokenRefresh = true)
        }
        if (code !in 200..299) {
            val detail = res.optJSONObject("error")?.optString("message", "") ?: ""
            return Pair(emptyList(), "Erreur Admin ($code)${if (detail.isNotEmpty()) ": $detail" else ""}")
        }
        val docs = res.optJSONArray("documents") ?: return Pair(emptyList(), null)
        val out = mutableListOf<AdminUserEntry>()
        for (i in 0 until docs.length()) {
            val d = docs.optJSONObject(i) ?: continue
            val fields = d.optJSONObject("fields") ?: continue
            val name = d.optString("name", "")
            val fallbackUid = name.substringAfterLast('/', "")
            val uid = strField(fields, "uid").ifEmpty { fallbackUid }
            if (uid.isEmpty()) continue
            out.add(
                AdminUserEntry(
                    uid = uid,
                    email = strField(fields, "email"),
                    facebookUrl = strField(fields, "facebookUrl"),
                    deviceId = strField(fields, "deviceId").ifEmpty { "unbound" },
                    deviceModel = strField(fields, "deviceModel"),
                    role = strField(fields, "role").ifEmpty { "user" },
                    status = strField(fields, "status").ifEmpty { "pending" },
                    validityPreset = strField(fields, "validityPreset").ifEmpty { "none" },
                    accessTier = strField(fields, "accessTier").ifEmpty { "full" },
                    expiresAtMs = timestampFieldMs(fields, "expiresAt"),
                    adminNote = strField(fields, "adminNote")
                )
            )
        }
        val sorted = out.sortedWith(
            compareBy<AdminUserEntry> {
                when {
                    it.role == "admin" -> 3
                    it.status == "pending" -> 0
                    it.status == "approved" -> 1
                    else -> 2
                }
            }.thenBy { it.email.lowercase() }
        )
        return Pair(sorted, null)
    }

    fun adminUpdateUserAccess(
        ctx: Context,
        targetUid: String,
        approveFinal: Boolean,
        nextStatus: String,
        preset: String,
        accessTier: String,
        adminNote: String
    ): Pair<Boolean, String> {
        val idToken = ensureFreshIdToken(ctx) ?: return Pair(false, "Token expiré")
        val nowMs = trustedNowMs(ctx).takeIf { it > 0L } ?: System.currentTimeMillis()
        val durationMs = when (preset) {
            "15m" -> 15L * 60_000L
            "5h" -> 5L * 3600_000L
            "1d" -> 24L * 3600_000L
            "5d" -> 5L * 24L * 3600_000L
            "1m" -> 30L * 24L * 3600_000L
            else -> null
        }

        val docName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$targetUid"
        val fields = JSONObject().apply {
            put("status", sVal(nextStatus))
            put("validityPreset", sVal(if (nextStatus == "rejected" || nextStatus == "revoked") "none" else preset))
            put("accessTier", sVal(accessTier))
            put("adminNote", sVal(adminNote.take(240)))
            if (approveFinal && nextStatus == "approved" && durationMs != null) {
                put("expiresAt", tsVal(nowMs + durationMs))
            } else {
                put("expiresAt", nullVal())
            }
            if (!approveFinal && nextStatus == "pending") {
                put("approvedAt", nullVal())
            }
        }

        val maskPaths = JSONArray().apply {
            put("status")
            put("validityPreset")
            put("accessTier")
            put("expiresAt")
            put("adminNote")
            if (!approveFinal && nextStatus == "pending") {
                put("approvedAt")
            }
        }
        val transforms = JSONArray().apply {
            put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            if (approveFinal && nextStatus == "approved") {
                put(JSONObject().apply { put("fieldPath", "approvedAt"); put("setToServerValue", "REQUEST_TIME") })
            }
        }
        val writeObj = JSONObject().apply {
            put("update", JSONObject().apply { put("name", docName); put("fields", fields) })
            put("updateMask", JSONObject().apply { put("fieldPaths", maskPaths) })
            put("updateTransforms", transforms)
            put("currentDocument", JSONObject().apply { put("exists", true) })
        }
        val commitBody = JSONObject().apply { put("writes", JSONArray().put(writeObj)) }
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents:commit"
        val res = postJson(ctx, url, commitBody, idToken) ?: return Pair(false, "Erreur réseau")
        val code = res.optInt("_httpCode", 500)
        return if (code in 200..299) {
            Pair(true, "Mise à jour enregistrée ✓")
        } else {
            val detail = res.optJSONObject("error")?.optString("message", "") ?: ""
            Pair(false, "Échec ($code)${if (detail.isNotEmpty()) ": $detail" else ""}")
        }
    }

    fun adminUnlinkDevice(ctx: Context, targetUid: String, oldDeviceId: String): Pair<Boolean, String> {
        if (oldDeviceId.isEmpty() || oldDeviceId == "unbound" || oldDeviceId == "multi_device") {
            return Pair(false, "Aucun téléphone lié")
        }
        val idToken = ensureFreshIdToken(ctx) ?: return Pair(false, "Token expiré")
        val userDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$targetUid"
        val lockDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/deviceLocks/$oldDeviceId"

        val userUpdate = JSONObject().apply {
            put("update", JSONObject().apply {
                put("name", userDocName)
                put("fields", JSONObject().apply {
                    put("deviceId", sVal("unbound"))
                    put("deviceModel", sVal("Délié par admin"))
                })
            })
            put("updateMask", JSONObject().apply {
                put("fieldPaths", JSONArray().put("deviceId").put("deviceModel"))
            })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", true) })
        }
        val deleteLock = JSONObject().apply { put("delete", lockDocName) }
        val commitBody = JSONObject().apply {
            put("writes", JSONArray().put(userUpdate).put(deleteLock))
        }
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents:commit"
        val res = postJson(ctx, url, commitBody, idToken) ?: return Pair(false, "Erreur réseau")
        val code = res.optInt("_httpCode", 500)
        return if (code in 200..299) {
            Pair(true, "Téléphone délié ✓")
        } else {
            Pair(false, "Impossible de délier (HTTP $code)")
        }
    }

    private fun refreshAfterAdminCreate(ctx: Context, url: String, idToken: String): LicenseSnapshot {
        val reFetch = getJson(ctx, url, idToken)
            ?: return errSnapshot(ctx, "Admin créé, erreur lecture")
        return parseAndPersistUserDoc(ctx, reFetch, ADMIN_EMAIL, true)
    }

    private fun parseAndPersistUserDoc(
        ctx: Context,
        docJson: JSONObject,
        email: String,
        isAdminEmail: Boolean
    ): LicenseSnapshot {
        val fields = docJson.optJSONObject("fields") ?: JSONObject()
        val role = strField(fields, "role")
        val status = strField(fields, "status")
        val preset = strField(fields, "validityPreset")
        val tier = strField(fields, "accessTier").ifEmpty { "full" }
        val fb = strField(fields, "facebookUrl")
        val boundDevice = strField(fields, "deviceId")
        val adminNote = strField(fields, "adminNote")
        val expiresMs = timestampFieldMs(fields, "expiresAt")
        val isAdmin = isAdminEmail || role == "admin"

        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("email", email)
            .putString("facebookUrl", fb)
            .putString("status", status)
            .putString("validityPreset", preset)
            .putString("accessTier", tier)
            .putLong("expiresAtMs", expiresMs)
            .putBoolean("isAdmin", isAdmin)
            .putString("boundDeviceId", boundDevice)
            .putString("adminNote", adminNote)
            .putString("gateState", "")
            .putString("gateMessage", "")
            .apply()

        return currentSnapshot(ctx)
    }

    private fun createAdminDoc(ctx: Context, idToken: String, uid: String, email: String): Pair<Boolean, String> {
        val docName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$uid"
        val fields = JSONObject().apply {
            put("uid", sVal(uid))
            put("email", sVal(email))
            put("facebookUrl", sVal("https://www.facebook.com/fort.afreemax"))
            put("deviceId", sVal("multi_device"))
            put("deviceModel", sVal(getDeviceModelLabel()))
            put("role", sVal("admin"))
            put("status", sVal("approved"))
            put("validityPreset", sVal("unlimited"))
            put("accessTier", sVal("full"))
            put("approvedAt", nullVal())
            put("expiresAt", nullVal())
            put("adminNote", sVal("Administrateur principal"))
        }
        val writeObj = JSONObject().apply {
            put("update", JSONObject().apply {
                put("name", docName)
                put("fields", fields)
            })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "createdAt"); put("setToServerValue", "REQUEST_TIME") })
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
                put(JSONObject().apply { put("fieldPath", "approvedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", false) })
        }
        val commitBody = JSONObject().apply { put("writes", JSONArray().put(writeObj)) }
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents:commit"
        val res = postJson(ctx, url, commitBody, idToken) ?: return Pair(false, "Réseau inaccessible")
        val code = res.optInt("_httpCode", 500)
        return if (code in 200..299) Pair(true, "") else Pair(false, "Création Admin refusée (HTTP $code)")
    }

    private fun commitCreateUserWithDeviceLock(
        ctx: Context,
        idToken: String,
        uid: String,
        email: String,
        fbUrl: String
    ): Pair<Boolean, String> {
        val devId = getDeviceId(ctx)
        val devModel = getDeviceModelLabel()
        val userDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$uid"
        val lockDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/deviceLocks/$devId"

        val userFields = JSONObject().apply {
            put("uid", sVal(uid))
            put("email", sVal(email))
            put("facebookUrl", sVal(fbUrl))
            put("deviceId", sVal(devId))
            put("deviceModel", sVal(devModel))
            put("role", sVal("user"))
            put("status", sVal("pending"))
            put("validityPreset", sVal("none"))
            put("accessTier", sVal("full"))
            put("approvedAt", nullVal())
            put("expiresAt", nullVal())
            put("adminNote", sVal(""))
        }
        val userWrite = JSONObject().apply {
            put("update", JSONObject().apply { put("name", userDocName); put("fields", userFields) })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "createdAt"); put("setToServerValue", "REQUEST_TIME") })
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", false) })
        }

        val lockFields = JSONObject().apply {
            put("deviceId", sVal(devId))
            put("ownerUid", sVal(uid))
            put("email", sVal(email))
            put("deviceModel", sVal(devModel))
        }
        val lockWrite = JSONObject().apply {
            put("update", JSONObject().apply { put("name", lockDocName); put("fields", lockFields) })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "createdAt"); put("setToServerValue", "REQUEST_TIME") })
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", false) })
        }

        val commitBody = JSONObject().apply {
            put("writes", JSONArray().put(userWrite).put(lockWrite))
        }
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents:commit"
        val res = postJson(ctx, url, commitBody, idToken) ?: return Pair(false, "Coupure passagère réseau")
        val code = res.optInt("_httpCode", 500)
        if (code in 200..299) return Pair(true, "")
        val msg = res.optJSONObject("error")?.optString("message", "") ?: ""
        return if (code == 409 || code == 400 || msg.contains("ALREADY_EXISTS", true) || msg.contains("FAILED_PRECONDITION", true)) {
            Pair(false, "DEVICE_LOCKED")
        } else {
            Pair(false, "Erreur création profil ($code) : $msg")
        }
    }

    private fun commitBindDeviceToExistingUser(
        ctx: Context,
        idToken: String,
        uid: String,
        email: String
    ): Pair<Boolean, String> {
        val devId = getDeviceId(ctx)
        val devModel = getDeviceModelLabel()
        val userDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$uid"
        val lockDocName = "projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/deviceLocks/$devId"

        val userUpdate = JSONObject().apply {
            put("update", JSONObject().apply {
                put("name", userDocName)
                put("fields", JSONObject().apply {
                    put("deviceId", sVal(devId))
                    put("deviceModel", sVal(devModel))
                })
            })
            put("updateMask", JSONObject().apply {
                put("fieldPaths", JSONArray().put("deviceId").put("deviceModel"))
            })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", true) })
        }

        val lockWrite = JSONObject().apply {
            put("update", JSONObject().apply {
                put("name", lockDocName)
                put("fields", JSONObject().apply {
                    put("deviceId", sVal(devId))
                    put("ownerUid", sVal(uid))
                    put("email", sVal(email))
                    put("deviceModel", sVal(devModel))
                })
            })
            put("updateTransforms", JSONArray().apply {
                put(JSONObject().apply { put("fieldPath", "createdAt"); put("setToServerValue", "REQUEST_TIME") })
                put(JSONObject().apply { put("fieldPath", "updatedAt"); put("setToServerValue", "REQUEST_TIME") })
            })
            put("currentDocument", JSONObject().apply { put("exists", false) })
        }

        val commitBody = JSONObject().apply {
            put("writes", JSONArray().put(userUpdate).put(lockWrite))
        }
        val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents:commit"
        val res = postJson(ctx, url, commitBody, idToken) ?: return Pair(false, "Coupure passagère réseau")
        val code = res.optInt("_httpCode", 500)
        if (code in 200..299) return Pair(true, "")
        val msg = res.optJSONObject("error")?.optString("message", "") ?: ""
        return if (code == 409 || code == 400 || msg.contains("ALREADY_EXISTS", true) || msg.contains("FAILED_PRECONDITION", true)) {
            Pair(false, "DEVICE_LOCKED")
        } else {
            Pair(false, "Erreur liaison téléphone ($code) : $msg")
        }
    }

    private fun ensureFreshIdToken(ctx: Context, forceRefresh: Boolean = false): String? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val currentToken = p.getString("idToken", null)
        val refreshToken = p.getString("refreshToken", null)
        val fetchedAt = p.getLong("tokenFetchedAtMs", 0L)
        val ageMs = SystemClock.elapsedRealtime() - fetchedAt
        if (!forceRefresh && !currentToken.isNullOrEmpty() && ageMs in 0L..2_400_000L) {
            return currentToken
        }
        if (refreshToken.isNullOrEmpty()) return currentToken
        val formBody = JSONObject().apply {
            put("grant_type", "refresh_token")
            put("refresh_token", refreshToken)
        }
        val res = postJson(ctx, "https://securetoken.googleapis.com/v1/token?key=$FIREBASE_API_KEY", formBody, null)
        if (res != null && res.optInt("_httpCode", 500) in 200..299) {
            val newToken = res.optString("id_token", "")
            val newRef = res.optString("refresh_token", refreshToken)
            if (newToken.isNotEmpty()) {
                p.edit()
                    .putString("idToken", newToken)
                    .putString("refreshToken", newRef)
                    .putLong("tokenFetchedAtMs", SystemClock.elapsedRealtime())
                    .apply()
                return newToken
            }
        }
        return currentToken
    }

    private fun sVal(v: String) = JSONObject().apply { put("stringValue", v) }
    private fun nullVal() = JSONObject().apply { put("nullValue", JSONObject.NULL) }
    private fun tsVal(ms: Long): JSONObject {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return JSONObject().apply { put("timestampValue", fmt.format(java.util.Date(ms))) }
    }

    private fun strField(fields: JSONObject, key: String): String {
        return fields.optJSONObject(key)?.optString("stringValue", "") ?: ""
    }

    private fun timestampFieldMs(fields: JSONObject, key: String): Long {
        val ts = fields.optJSONObject(key)?.optString("timestampValue", "") ?: ""
        if (ts.isEmpty()) return 0L
        return try {
            val normalized = ts.replace(Regex("\\.[0-9]+Z$"), "Z")
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            fmt.parse(normalized)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun syncServerClockHeader(ctx: Context, conn: HttpURLConnection) {
        val dateHdr = conn.getHeaderField("Date") ?: return
        try {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT")
            }
            val parsed = fmt.parse(dateHdr)?.time ?: return
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong("serverTimeAnchorMs", parsed)
                .putLong("serverElapsedAnchorMs", SystemClock.elapsedRealtime())
                .apply()
        } catch (_: Exception) {
        }
    }

    private fun getJson(ctx: Context, urlStr: String, bearerToken: String?): JSONObject? {
        return execJson(ctx, "GET", urlStr, null, bearerToken)
    }

    private fun postJson(ctx: Context, urlStr: String, body: JSONObject, bearerToken: String?): JSONObject? {
        return execJson(ctx, "POST", urlStr, body, bearerToken)
    }

    private fun execJson(
        ctx: Context,
        method: String,
        urlStr: String,
        body: JSONObject?,
        bearerToken: String?
    ): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 9000
                readTimeout = 9000
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                if (!bearerToken.isNullOrEmpty()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
            }
            if (body != null) {
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                    it.write(body.toString())
                    it.flush()
                }
            }
            val code = conn.responseCode
            syncServerClockHeader(ctx, conn)
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val raw = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            } ?: "{}"
            val parsed = try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
            parsed.put("_httpCode", code)
            parsed
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun parseAuthError(res: JSONObject): String {
        val msg = res.optJSONObject("error")?.optString("message", "") ?: ""
        return when {
            msg.contains("EMAIL_EXISTS") -> "Cet e-mail est déjà enregistré (utilisez Connexion ou Mot de passe oublié)"
            msg.contains("OPERATION_NOT_ALLOWED") -> "Activez E-mail/Mot de passe dans Firebase Console"
            msg.contains("INVALID_LOGIN_CREDENTIALS") || msg.contains("INVALID_PASSWORD") || msg.contains("EMAIL_NOT_FOUND") ->
                "E-mail ou mot de passe incorrect. Si compte Google : définissez votre mot de passe sur le site web (onglet Administration) ou via « Mot de passe oublié »."
            msg.contains("TOO_MANY_ATTEMPTS") -> "Trop d'essais, patientez un instant"
            msg.isNotEmpty() -> msg
            else -> "Erreur d'authentification"
        }
    }

    private fun errSnapshot(ctx: Context, msg: String): LicenseSnapshot {
        val base = currentSnapshot(ctx)
        return base.copy(gate = LicenseGateState.ERROR, message = msg)
    }
}
