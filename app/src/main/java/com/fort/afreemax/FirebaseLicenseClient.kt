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
    val expiresAtMs: Long,
    val isAdmin: Boolean,
    val deviceId: String,
    val adminNote: String,
    val message: String,
    val trustedNowMs: Long
) {
    fun isBotAllowed(): Boolean = gate == LicenseGateState.APPROVED_ACTIVE

    fun remainingLabel(): String {
        if (isAdmin) return "Admin Multi-Appareils (Illimité)"
        if (gate != LicenseGateState.APPROVED_ACTIVE) return message
        if (validityPreset == "unlimited" || expiresAtMs <= 0L) return "Accès Illimité ✓"
        val now = if (trustedNowMs > 0L) trustedNowMs else return "Synchronisation..."
        val diff = (expiresAtMs - now).coerceAtLeast(0L)
        val totalSec = diff / 1000L
        val d = totalSec / 86400L
        val hr = (totalSec % 86400L) / 3600L
        val min = (totalSec % 3600L) / 60L
        val sec = totalSec % 60L
        return when {
            d > 0 -> "Actif · reste ${d}j ${hr}h ${min}m"
            hr > 0 -> "Actif · reste ${hr}h ${min}m"
            min > 0 -> "Actif · reste ${min}m ${sec}s"
            else -> "Actif · reste ${sec}s"
        }
    }
}

object FirebaseLicenseClient {
    private const val PREFS = "afreemax_license_prefs"
    private const val ADMIN_EMAIL = "stiveolivierflorian501@gmail.com"
    private const val FIREBASE_API_KEY = "AIzaSyAWAaahO-VdZTXDJYgz6Jvu65wKM6MfBQk"
    private const val FIREBASE_PROJECT_ID = "alien-hash-8g33w"
    private const val FIRESTORE_DB_ID = "ai-studio-instaflowautomat-e8fdd44b-b766-423f-a8e6-0d4cc7b26b6c"

    private val EMAIL_REGEX = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    private val FB_REGEX = Regex("^https?://([a-zA-Z0-9-]+\\.)?(facebook\\.com|fb\\.com)/.+$", RegexOption.IGNORE_CASE)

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
            return LicenseSnapshot(LicenseGateState.LOGGED_OUT, "", "", "", "none", 0L, false, myDev, "", "Non connecté", now)
        }
        if (!verified) {
            return LicenseSnapshot(LicenseGateState.EMAIL_NOT_VERIFIED, email, fb, status, preset, expiresAtMs, isAdmin, myDev, adminNote, "Vérifiez votre e-mail puis appuyez sur Actualiser", now)
        }
        if (isAdmin && email.equals(ADMIN_EMAIL, ignoreCase = true)) {
            return LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", "unlimited", 0L, true, "multi_device", adminNote, "Admin Multi-Appareils", now)
        }
        if (gateStr == LicenseGateState.DEVICE_USED_BY_OTHER.name || gateStr == LicenseGateState.WRONG_DEVICE.name || gateStr == LicenseGateState.NEEDS_FACEBOOK_LINK.name) {
            return LicenseSnapshot(LicenseGateState.valueOf(gateStr), email, fb, status, preset, expiresAtMs, false, myDev, adminNote, savedMsg, now)
        }
        if (boundDevice.isNotEmpty() && boundDevice != "unbound" && boundDevice != myDev) {
            return LicenseSnapshot(LicenseGateState.WRONG_DEVICE, email, fb, status, preset, expiresAtMs, false, myDev, adminNote, "Compte déjà lié à un autre téléphone", now)
        }
        return when (status) {
            "approved" -> {
                if (preset != "unlimited") {
                    if (now <= 0L || expiresAtMs <= 0L || now >= expiresAtMs) {
                        LicenseSnapshot(LicenseGateState.EXPIRED, email, fb, "approved", preset, expiresAtMs, false, myDev, adminNote, "Abonnement expiré", now)
                    } else {
                        LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", preset, expiresAtMs, false, myDev, adminNote, "Accès actif", now)
                    }
                } else {
                    LicenseSnapshot(LicenseGateState.APPROVED_ACTIVE, email, fb, "approved", "unlimited", 0L, false, myDev, adminNote, "Accès illimité", now)
                }
            }
            "rejected", "revoked" -> LicenseSnapshot(LicenseGateState.REJECTED_OR_REVOKED, email, fb, status, preset, expiresAtMs, false, myDev, adminNote, "Accès refusé ou coupé par l'administrateur", now)
            else -> LicenseSnapshot(LicenseGateState.PENDING_APPROVAL, email, fb, "pending", "none", 0L, false, myDev, adminNote, "En attente d'approbation Admin", now)
        }
    }

    fun isAccessAllowedLocally(ctx: Context): Boolean {
        val snap = currentSnapshot(ctx)
        if (!snap.isBotAllowed()) return false
        if (snap.isAdmin) return true
        // Tolérer jusqu'à 15 min de coupure réseau passagère tout en bloquant la triche hors ligne prolongée
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastSync = p.getLong("serverElapsedAnchorMs", 0L)
        return lastSync > 0L && (SystemClock.elapsedRealtime() - lastSync) <= 900_000L
    }

    fun normalizeFacebook(raw: String): String? {
        val t = raw.trim()
        if (t.isEmpty()) return null
        val full = if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
        return if (full.length in 12..240 && FB_REGEX.matches(full)) full else null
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
            .putLong("tokenFetchedAtMs", SystemClock.elapsedRealtime())
            .apply()
        return refreshLicense(ctx)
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

        val idToken = ensureFreshIdToken(ctx, forceRefresh = forceTokenRefresh)
            ?: return errSnapshot(ctx, "Réseau momentanément indisponible")

        // Vérifier emailVerified via accounts:lookup
        val lookupBody = JSONObject().apply { put("idToken", idToken) }
        val lookupRes = postJson(ctx, "https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=$FIREBASE_API_KEY", lookupBody, null)
        if (lookupRes != null && lookupRes.optInt("_httpCode", 500) in 200..299) {
            val users = lookupRes.optJSONArray("users")
            if (users != null && users.length() > 0) {
                val u0 = users.getJSONObject(0)
                val verified = u0.optBoolean("emailVerified", false)
                val email = u0.optString("email", p.getString("email", "") ?: "")
                p.edit().putBoolean("emailVerified", verified).putString("email", email).apply()
                if (!verified) {
                    p.edit().putString("gateState", LicenseGateState.EMAIL_NOT_VERIFIED.name).apply()
                    return currentSnapshot(ctx)
                }
            }
        }

        val email = p.getString("email", "") ?: ""
        val isAdminEmail = email.equals(ADMIN_EMAIL, ignoreCase = true)
        val userDocUrl = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT_ID/databases/$FIRESTORE_DB_ID/documents/users/$uid"
        val getRes = getJson(ctx, userDocUrl, idToken)
            ?: return errSnapshot(ctx, "Coupure passagère : serveur inaccessible")

        val code = getRes.optInt("_httpCode", 500)
        if (code == 401 && !forceTokenRefresh) {
            return refreshLicense(ctx, forceTokenRefresh = true)
        }
        if (code >= 500 || code == 429) {
            return errSnapshot(ctx, "Serveur temporairement indisponible (HTTP $code)")
        }
        if (code == 404) {
            if (isAdminEmail) {
                createAdminDoc(ctx, idToken, uid, email)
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
            val boundOk = commitCreateUserWithDeviceLock(ctx, idToken, uid, email, cleanFb)
            if (!boundOk) {
                p.edit().putString("gateState", LicenseGateState.DEVICE_USED_BY_OTHER.name)
                    .putString("gateMessage", "Ce téléphone est déjà lié à un autre compte (1 compte par appareil).")
                    .apply()
                return currentSnapshot(ctx)
            }
            val reFetch = getJson(ctx, userDocUrl, idToken)
                ?: return errSnapshot(ctx, "Erreur lecture profil")
            return parseAndPersistUserDoc(ctx, reFetch, email, isAdminEmail)
        }

        if (code !in 200..299) {
            return errSnapshot(ctx, "Accès Firestore refusé (code $code)")
        }

        val fields = getRes.optJSONObject("fields") ?: return errSnapshot(ctx, "Profil invalide")
        val boundDevice = strField(fields, "deviceId")
        val myDevice = getDeviceId(ctx)

        if (!isAdminEmail && boundDevice == "unbound") {
            val boundNow = commitBindDeviceToExistingUser(ctx, idToken, uid, email)
            if (!boundNow) {
                p.edit().putString("gateState", LicenseGateState.DEVICE_USED_BY_OTHER.name)
                    .putString("gateMessage", "Ce téléphone est déjà lié à un autre compte.")
                    .apply()
                return currentSnapshot(ctx)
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
            .putLong("expiresAtMs", expiresMs)
            .putBoolean("isAdmin", isAdmin)
            .putString("boundDeviceId", boundDevice)
            .putString("adminNote", adminNote)
            .putString("gateState", "")
            .putString("gateMessage", "")
            .apply()

        return currentSnapshot(ctx)
    }

    private fun createAdminDoc(ctx: Context, idToken: String, uid: String, email: String): Boolean {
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
        val res = postJson(ctx, url, commitBody, idToken)
        return res != null && res.optInt("_httpCode", 500) in 200..299
    }

    private fun commitCreateUserWithDeviceLock(
        ctx: Context,
        idToken: String,
        uid: String,
        email: String,
        fbUrl: String
    ): Boolean {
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
        val res = postJson(ctx, url, commitBody, idToken)
        return res != null && res.optInt("_httpCode", 500) in 200..299
    }

    private fun commitBindDeviceToExistingUser(
        ctx: Context,
        idToken: String,
        uid: String,
        email: String
    ): Boolean {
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
        val res = postJson(ctx, url, commitBody, idToken)
        return res != null && res.optInt("_httpCode", 500) in 200..299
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
                "E-mail ou mot de passe incorrect. Si compte Google : définissez votre mot de passe sur le site web (onglet Utilisateurs) ou via « Mot de passe oublié »."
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
