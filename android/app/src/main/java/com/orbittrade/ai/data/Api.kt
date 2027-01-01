package com.orbittrade.ai.data

import android.content.Context
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.TimeUnit
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object Api {
    private const val CLOUD_DEFAULT_BASE_URL = "https://orbit-trade-ai.onrender.com"
    private const val LEGACY_EMULATOR_BASE_URL = "http://10.0.2.2:8000"
    private const val LEGACY_PHONE_BASE_URL = "http://192.168.1.134:8000"
    private const val PREFS_NAME = "orbit_connection_settings"
    private const val BASE_URL_KEY = "base_url"
    private const val TOKEN_KEY = "encrypted_api_token"
    private const val KEY_ALIAS = "orbit_api_token_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    @Volatile
    private var baseUrl: String = CLOUD_DEFAULT_BASE_URL

    @Volatile
    private var apiToken: String = ""

    @Volatile
    private var tokenLoadError: String? = null

    private val client = OkHttpClient.Builder()
        // Render's free instance may need 50+ seconds to wake from sleep.
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(75, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun defaultBaseUrl(): String = CLOUD_DEFAULT_BASE_URL

    fun initialize(context: Context) {
        // Public market-data and signal endpoints use the cloud service without a
        // client-side credential. Keep the endpoint fixed so a fresh install,
        // reinstall, or old local-server preference never requires user setup.
        baseUrl = CLOUD_DEFAULT_BASE_URL
        apiToken = ""
        tokenLoadError = null
    }

    fun currentBaseUrl(): String = baseUrl

    data class ConnectionSnapshot internal constructor(
        val baseUrl: String,
        internal val apiToken: String,
        internal val tokenLoadError: String?
    )

    fun connectionSnapshot(): ConnectionSnapshot = ConnectionSnapshot(baseUrl, apiToken, tokenLoadError)

    // Stage connection settings in memory; persist them only after the protected API check succeeds.
    fun configureBaseUrl(value: String) { baseUrl = validateBaseUrl(value) }
    private fun normalizeToken(value: String): String =
        value.trim().replace(Regex("(?i)^Bearer\\s+"), "").trim()

    fun configureApiToken(value: String) {
        apiToken = normalizeToken(value)
        if (apiToken.isNotBlank()) tokenLoadError = null
    }

    fun tokenLoadError(): String? = tokenLoadError
    fun restoreConnectionSnapshot(snapshot: ConnectionSnapshot) {
        baseUrl = snapshot.baseUrl
        apiToken = snapshot.apiToken
        tokenLoadError = snapshot.tokenLoadError
    }
    fun persistConnectionSettings(context: Context) {
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = preferences.edit().putString(BASE_URL_KEY, baseUrl)
        if (apiToken.isBlank()) editor.remove(TOKEN_KEY)
        else editor.putString(TOKEN_KEY, encryptToken(apiToken))
        editor.apply()
    }

    // Persist the token only as AES-GCM ciphertext protected by the Android Keystore.
    fun setApiToken(context: Context, value: String) {
        val normalized = normalizeToken(value)
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (normalized.isEmpty()) {
            preferences.edit().remove(TOKEN_KEY).apply()
            apiToken = ""
            return
        }
        val encrypted = encryptToken(normalized)
        preferences.edit().putString(TOKEN_KEY, encrypted).apply()
        apiToken = normalized
        tokenLoadError = null
    }

    fun hasSavedApiToken(): Boolean = apiToken.isNotBlank()

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encryptToken(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val ciphertext = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + ciphertext, Base64.NO_WRAP)
    }

    private fun getExistingSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: error("Android Keystore key is missing; re-enter the API token.")
    }

    private fun decryptToken(encoded: String): String {
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        require(combined.size > 12) { "Invalid encrypted token" }
        val iv = combined.copyOfRange(0, 12)
        val ciphertext = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getExistingSecretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    fun setBaseUrl(context: Context, value: String) {
        val normalized = validateBaseUrl(value)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(BASE_URL_KEY, normalized)
            .apply()
        baseUrl = normalized
    }

    private fun isPrivateNetworkHost(hostValue: String): Boolean {
        val host = hostValue.lowercase().trim('[', ']').trimEnd('.')
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true

        if (host.contains(':')) {
            return host == "::1" || host.startsWith("fc") || host.startsWith("fd") ||
                host.startsWith("fe80:")
        }

        val octets = host.split('.').map { it.toIntOrNull() }
        if (octets.size != 4 || octets.any { it == null || it !in 0..255 }) return false
        val (a, b) = octets[0]!! to octets[1]!!
        return a == 10 || a == 127 || (a == 192 && b == 168) ||
            (a == 172 && b in 16..31) || (a == 169 && b == 254)
    }

    private fun validateBaseUrl(value: String): String {
        val candidate = value.trim().trimEnd('/')
        require(candidate.isNotBlank()) { "نشانی سرور خالی است." }
        val uri = Uri.parse(candidate)
        val scheme = uri.scheme?.lowercase()
        require(scheme == "https") {
            "برای اتصال به سرور ابری فقط نشانی HTTPS مجاز است."
        }
        val host = uri.host
        require(!host.isNullOrBlank() && uri.userInfo == null &&
            uri.query == null && uri.fragment == null &&
            (uri.encodedPath.isNullOrEmpty() || uri.encodedPath == "/")) {
            "فقط نشانی پایهٔ سرور را وارد کنید؛ مسیر، نام کاربری یا پارامتر اضافه مجاز نیست."
        }
        return "$scheme://${uri.encodedAuthority}"
    }

    private fun get(path: String): JSONObject = get(path, null)

    private fun get(path: String, timeoutSeconds: Long?): JSONObject {
        val requestBuilder = Request.Builder().url("$baseUrl$path").get()
        if (apiToken.isNotBlank()) requestBuilder.header("Authorization", "Bearer $apiToken")
        val call = client.newCall(requestBuilder.build())
        if (timeoutSeconds != null) call.timeout().timeout(timeoutSeconds, TimeUnit.SECONDS)
        call.execute().use { response ->
            val body = response.body?.string() ?: error("Empty response")
            if (!response.isSuccessful) error("HTTP ${response.code}: $body")
            return JSONObject(body)
        }
    }

    private fun getArray(path: String): JSONArray {
        val requestBuilder = Request.Builder().url("$baseUrl$path").get()
        if (apiToken.isNotBlank()) requestBuilder.header("Authorization", "Bearer $apiToken")
        val request = requestBuilder.build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string() ?: error("Empty response")
            if (!response.isSuccessful) error("HTTP ${response.code}: $body")
            return JSONArray(body)
        }
    }

    fun health(): JSONObject = get("/health")
    fun markets(refresh: Boolean = false): JSONObject =
        get("/api/v1/markets?refresh=$refresh")
    fun forexNews(limit: Int = 30, refresh: Boolean = false, topic: String = "all"): JSONObject =
        get("/api/v1/news/forex?limit=$limit&refresh=$refresh&topic=$topic")
    fun economicCalendar(
        dateFrom: String = "", dateTo: String = "",
        countries: String = "", importance: String = ""
    ): JSONObject {
        val query = listOf(
            dateFrom.takeIf { it.isNotBlank() }?.let { "from=${Uri.encode(it)}" },
            dateTo.takeIf { it.isNotBlank() }?.let { "to=${Uri.encode(it)}" },
            countries.takeIf { it.isNotBlank() }?.let { "countries=${Uri.encode(it)}" },
            importance.takeIf { it.isNotBlank() }?.let { "importance=${Uri.encode(it)}" }
        ).filterNotNull().joinToString("&")
        return get("/api/v1/calendar/events" + if (query.isBlank()) "" else "?$query")
    }
    fun marketStatus(symbol: String, timeframe: String = "1h"): JSONObject =
        get("/api/v1/market-status/$symbol?timeframe=$timeframe")
    fun goldSpotReference(): JSONObject =
        get("/api/v1/reference-price/XAUUSD")
    fun mt5Account(): JSONObject =
        get("/api/v1/mt5/account")
    fun trends(symbol: String): JSONObject = get("/api/v1/trends/$symbol")
    fun signal(symbol: String, timeframe: String = "1h"): JSONObject =
        get("/api/v1/signals/$symbol?timeframe=$timeframe")
    // Background scans must fail fast when the cloud service is asleep or unreachable.
    fun signalForMonitoring(symbol: String, timeframe: String): JSONObject =
        get("/api/v1/signals/$symbol?timeframe=$timeframe", 70)
    fun signalExplanation(symbol: String, timeframe: String = "1h"): JSONObject =
        get("/api/v1/signals/$symbol/explanation?timeframe=$timeframe")
    fun candles(symbol: String, timeframe: String = "1h", limit: Int = 100): JSONArray =
        getArray("/api/v1/candles/$symbol?timeframe=$timeframe&limit=$limit")
    fun calibration(symbol: String, timeframe: String = "1h"): JSONObject =
        get("/api/v1/calibration/$symbol?timeframe=$timeframe&limit=500&horizon_bars=1")
    fun backtest(symbol: String, timeframe: String = "1h"): JSONObject =
        get("/api/v1/backtest/$symbol?timeframe=$timeframe&limit=500&spread_bps=2&slippage_bps=1&commission_bps=1&risk_pct=0.5")
}
