package com.truckercb.radio

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lightweight zero-SDK Firebase Auth + Cloud Firestore REST telemetry & Admin Dashboard client.
 * Works on all Android devices (including phones without Google Play Services) with ~0 KB APK overhead.
 */
class FirebaseStatsClient(context: Context) {

    data class ActiveMember(
        val uid: String,
        val name: String,
        val deviceModel: String,
        val appVersion: String,
        val lastSeenAt: Long
    )

    data class ActiveRoomSummary(
        val room: String,
        val members: List<ActiveMember>
    )

    data class AdminSnapshot(
        val totalInstalls: Int,
        val activeToday: Int,
        val activeUsersNow: Int,
        val activeRooms: List<ActiveRoomSummary>
    )

    companion object {
        private const val PROJECT_ID = "mic-game-stats-2026"
        private const val API_KEY = "AIzaSyBN29nsd-yv9DWAiCbJighbTXb650gf7VQ"
        private const val FIRESTORE_BASE =
            "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents"
        private const val PREFS_STATS = "mic_game_fb_stats"
        private const val PREFS_ADMIN = "mic_game_fb_admin"
        private const val ACTIVE_TTL_MS = 150_000L // 2.5 minutes
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val appContext = context.applicationContext
    private val statsPrefs = appContext.getSharedPreferences(PREFS_STATS, Context.MODE_PRIVATE)
    private val adminPrefs = appContext.getSharedPreferences(PREFS_ADMIN, Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var currentJoinedAtMs: Long = 0L

    fun registerDeviceInstall(nickname: String) {
        executor.execute {
            try {
                val (uid, idToken) = ensureDeviceAuth() ?: return@execute
                val now = System.currentTimeMillis()
                var firstSeen = statsPrefs.getLong("fb_first_seen_at", 0L)
                if (firstSeen <= 0L) {
                    firstSeen = now
                    statsPrefs.edit().putLong("fb_first_seen_at", firstSeen).apply()
                }
                val (verName, verCode) = resolveAppVersion()
                val fields = JSONObject().apply {
                    put("uid", strVal(uid))
                    put("deviceModel", strVal(deviceModelName()))
                    put("androidSdk", intVal(Build.VERSION.SDK_INT.toLong()))
                    put("appVersion", strVal(verName.take(24)))
                    put("versionCode", intVal(verCode.coerceAtLeast(1L)))
                    put("lastNickname", strVal(nickname.trim().take(32)))
                    put("firstSeenAt", intVal(firstSeen))
                    put("lastSeenAt", intVal(now))
                }
                val doc = JSONObject().put("fields", fields)
                val req = Request.Builder()
                    .url("$FIRESTORE_BASE/installs/$uid")
                    .header("Authorization", "Bearer $idToken")
                    .patch(doc.toString().toRequestBody(JSON_MEDIA))
                    .build()
                httpClient.newCall(req).execute().close()
            } catch (_: Throwable) {
            }
        }
    }

    fun reportRoomJoined(room: String, nickname: String) {
        val cleanRoom = room.trim().filter { it.isDigit() }.take(4)
        if (cleanRoom.length != 4) return
        currentJoinedAtMs = System.currentTimeMillis()
        upsertActiveSession(cleanRoom, nickname, currentJoinedAtMs, currentJoinedAtMs)
    }

    fun reportRoomHeartbeat(room: String, nickname: String) {
        val cleanRoom = room.trim().filter { it.isDigit() }.take(4)
        if (cleanRoom.length != 4) return
        val now = System.currentTimeMillis()
        if (currentJoinedAtMs <= 0L) currentJoinedAtMs = now
        upsertActiveSession(cleanRoom, nickname, currentJoinedAtMs, now)
    }

    fun reportRoomLeft() {
        currentJoinedAtMs = 0L
        executor.execute {
            try {
                val (uid, idToken) = ensureDeviceAuth() ?: return@execute
                val req = Request.Builder()
                    .url("$FIRESTORE_BASE/active_sessions/$uid")
                    .header("Authorization", "Bearer $idToken")
                    .delete()
                    .build()
                httpClient.newCall(req).execute().close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun upsertActiveSession(room: String, nickname: String, joinedAt: Long, lastSeenAt: Long) {
        executor.execute {
            try {
                val (uid, idToken) = ensureDeviceAuth() ?: return@execute
                val (verName, _) = resolveAppVersion()
                val fields = JSONObject().apply {
                    put("uid", strVal(uid))
                    put("room", strVal(room))
                    put("name", strVal(nickname.trim().ifEmpty { "لاعب" }.take(32)))
                    put("deviceModel", strVal(deviceModelName()))
                    put("appVersion", strVal(verName.take(24)))
                    put("joinedAt", intVal(joinedAt))
                    put("lastSeenAt", intVal(lastSeenAt))
                }
                val doc = JSONObject().put("fields", fields)
                val req = Request.Builder()
                    .url("$FIRESTORE_BASE/active_sessions/$uid")
                    .header("Authorization", "Bearer $idToken")
                    .patch(doc.toString().toRequestBody(JSON_MEDIA))
                    .build()
                httpClient.newCall(req).execute().close()
            } catch (_: Throwable) {
            }
        }
    }

    fun hasSavedAdminSession(): Boolean {
        return !adminPrefs.getString("admin_refresh_token", "").isNullOrBlank()
    }

    fun getSavedAdminEmail(): String = adminPrefs.getString("admin_email", "abdelwahab115012@gmail.com") ?: "abdelwahab115012@gmail.com"

    fun clearAdminSession() {
        adminPrefs.edit().clear().apply()
    }

    fun signInAdmin(email: String, password: String, onDone: (Boolean, String?) -> Unit) {
        executor.execute {
            try {
                val body = JSONObject().apply {
                    put("email", email.trim())
                    put("password", password)
                    put("returnSecureToken", true)
                }
                val req = Request.Builder()
                    .url("https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=$API_KEY")
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                    .build()
                httpClient.newCall(req).execute().use { res ->
                    val raw = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        val errMsg = try {
                            JSONObject(raw).optJSONObject("error")?.optString("message") ?: "فشل تسجيل الدخول"
                        } catch (_: Throwable) {
                            "فشل تسجيل الدخول (${res.code})"
                        }
                        onDone(false, errMsg)
                        return@execute
                    }
                    val obj = JSONObject(raw)
                    val idToken = obj.optString("idToken", "")
                    val refreshToken = obj.optString("refreshToken", "")
                    val expiresIn = obj.optString("expiresIn", "3600").toLongOrNull() ?: 3600L
                    adminPrefs.edit()
                        .putString("admin_email", email.trim())
                        .putString("admin_id_token", idToken)
                        .putString("admin_refresh_token", refreshToken)
                        .putLong("admin_exp_ms", System.currentTimeMillis() + (expiresIn - 120L) * 1000L)
                        .apply()
                    onDone(true, null)
                }
            } catch (t: Throwable) {
                onDone(false, t.message ?: "تعذر الاتصال")
            }
        }
    }

    fun fetchAdminSnapshot(onDone: (AdminSnapshot?, String?) -> Unit) {
        executor.execute {
            try {
                val token = ensureAdminToken()
                if (token == null) {
                    onDone(null, "AUTH_REQUIRED")
                    return@execute
                }

                val now = System.currentTimeMillis()
                val dayAgo = now - 86_400_000L
                val activeCutoff = now - ACTIVE_TTL_MS

                val installDocs = listAllCollectionDocs("installs", token)
                if (installDocs == null) {
                    onDone(null, "صلاحية المدير غير متاحة لهذا الحساب")
                    return@execute
                }

                var activeToday = 0
                for (doc in installDocs) {
                    val f = doc.optJSONObject("fields") ?: continue
                    val lastSeen = readIntField(f, "lastSeenAt")
                    if (lastSeen >= dayAgo) activeToday++
                }

                val sessionDocs = listAllCollectionDocs("active_sessions", token) ?: emptyList()
                val roomsMap = linkedMapOf<String, MutableList<ActiveMember>>()
                var activeUsersNow = 0

                for (doc in sessionDocs) {
                    val f = doc.optJSONObject("fields") ?: continue
                    val lastSeen = readIntField(f, "lastSeenAt")
                    if (lastSeen < activeCutoff) continue
                    val room = readStrField(f, "room").ifBlank { "----" }
                    val member = ActiveMember(
                        uid = readStrField(f, "uid"),
                        name = readStrField(f, "name").ifBlank { "لاعب" },
                        deviceModel = readStrField(f, "deviceModel"),
                        appVersion = readStrField(f, "appVersion"),
                        lastSeenAt = lastSeen
                    )
                    roomsMap.getOrPut(room) { mutableListOf() }.add(member)
                    activeUsersNow++
                }

                val roomList = roomsMap.entries
                    .map { (r, members) -> ActiveRoomSummary(r, members.sortedBy { it.name }) }
                    .sortedByDescending { it.members.size }

                onDone(
                    AdminSnapshot(
                        totalInstalls = installDocs.size,
                        activeToday = activeToday,
                        activeUsersNow = activeUsersNow,
                        activeRooms = roomList
                    ),
                    null
                )
            } catch (t: Throwable) {
                onDone(null, t.message ?: "تعذر جلب البيانات")
            }
        }
    }

    private fun listAllCollectionDocs(collection: String, idToken: String): List<JSONObject>? {
        val result = mutableListOf<JSONObject>()
        var pageToken = ""
        while (true) {
            val url = buildString {
                append("$FIRESTORE_BASE/$collection?pageSize=300")
                if (pageToken.isNotEmpty()) append("&pageToken=$pageToken")
            }
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $idToken")
                .get()
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return null
                val raw = res.body?.string().orEmpty()
                if (raw.isBlank()) return result
                val obj = JSONObject(raw)
                val docs = obj.optJSONArray("documents") ?: JSONArray()
                for (i in 0 until docs.length()) {
                    docs.optJSONObject(i)?.let { result.add(it) }
                }
                pageToken = obj.optString("nextPageToken", "")
                if (pageToken.isEmpty()) return result
            }
        }
    }

    private fun ensureDeviceAuth(): Pair<String, String>? {
        val now = System.currentTimeMillis()
        val cachedUid = statsPrefs.getString("fb_uid", "").orEmpty()
        val cachedToken = statsPrefs.getString("fb_id_token", "").orEmpty()
        val exp = statsPrefs.getLong("fb_token_exp", 0L)
        if (cachedUid.isNotEmpty() && cachedToken.isNotEmpty() && now < exp) {
            return cachedUid to cachedToken
        }

        val refreshToken = statsPrefs.getString("fb_refresh_token", "").orEmpty()
        if (refreshToken.isNotEmpty()) {
            val refreshed = refreshIdToken(refreshToken)
            if (refreshed != null) {
                statsPrefs.edit()
                    .putString("fb_uid", refreshed.first)
                    .putString("fb_id_token", refreshed.second)
                    .putString("fb_refresh_token", refreshed.third)
                    .putLong("fb_token_exp", now + 3300_000L)
                    .apply()
                return refreshed.first to refreshed.second
            }
        }

        val body = JSONObject().put("returnSecureToken", true)
        val req = Request.Builder()
            .url("https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$API_KEY")
            .post(body.toString().toRequestBody(JSON_MEDIA))
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val obj = JSONObject(res.body?.string().orEmpty())
            val uid = obj.optString("localId", "")
            val idToken = obj.optString("idToken", "")
            val newRefresh = obj.optString("refreshToken", "")
            if (uid.isEmpty() || idToken.isEmpty()) return null
            statsPrefs.edit()
                .putString("fb_uid", uid)
                .putString("fb_id_token", idToken)
                .putString("fb_refresh_token", newRefresh)
                .putLong("fb_token_exp", now + 3300_000L)
                .apply()
            return uid to idToken
        }
    }

    private fun ensureAdminToken(): String? {
        val now = System.currentTimeMillis()
        val cached = adminPrefs.getString("admin_id_token", "").orEmpty()
        val exp = adminPrefs.getLong("admin_exp_ms", 0L)
        if (cached.isNotEmpty() && now < exp) return cached

        val refresh = adminPrefs.getString("admin_refresh_token", "").orEmpty()
        if (refresh.isEmpty()) return null
        val refreshed = refreshIdToken(refresh) ?: return null
        adminPrefs.edit()
            .putString("admin_id_token", refreshed.second)
            .putString("admin_refresh_token", refreshed.third)
            .putLong("admin_exp_ms", now + 3300_000L)
            .apply()
        return refreshed.second
    }

    private fun refreshIdToken(refreshToken: String): Triple<String, String, String>? {
        val body = "grant_type=refresh_token&refresh_token=$refreshToken"
            .toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val req = Request.Builder()
            .url("https://securetoken.googleapis.com/v1/token?key=$API_KEY")
            .post(body)
            .build()
        httpClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val obj = JSONObject(res.body?.string().orEmpty())
            val uid = obj.optString("user_id", "")
            val idToken = obj.optString("id_token", "")
            val newRefresh = obj.optString("refresh_token", refreshToken)
            if (uid.isEmpty() || idToken.isEmpty()) return null
            return Triple(uid, idToken, newRefresh)
        }
    }

    private fun resolveAppVersion(): Pair<String, Long> {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.getPackageInfo(
                    appContext.packageName,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            (info.versionName ?: "1.6.0") to code
        } catch (_: Throwable) {
            "1.6.0" to 19L
        }
    }

    private fun deviceModelName(): String {
        val manu = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        val full = if (model.startsWith(manu, ignoreCase = true)) model else "$manu $model"
        return full.trim().ifEmpty { "Android" }.take(80)
    }

    private fun strVal(v: String): JSONObject = JSONObject().put("stringValue", v)
    private fun intVal(v: Long): JSONObject = JSONObject().put("integerValue", v.toString())

    private fun readStrField(fields: JSONObject, key: String): String {
        return fields.optJSONObject(key)?.optString("stringValue", "") ?: ""
    }

    private fun readIntField(fields: JSONObject, key: String): Long {
        val raw = fields.optJSONObject(key)?.optString("integerValue", "0") ?: "0"
        return raw.toLongOrNull() ?: 0L
    }

    fun release() {
        executor.shutdown()
    }
}
