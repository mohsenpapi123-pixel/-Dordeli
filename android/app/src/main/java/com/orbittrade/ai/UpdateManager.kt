package com.orbittrade.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class OrbitRelease(val tag: String, val versionName: String, val versionCode: Int, val apkUrl: String, val notes: String)

object UpdateManager {
    // CI publishes prereleases with a run-number version and this exact asset name.
    private const val RELEASES_URL = "https://api.github.com/repos/zahraroumani1370-arch/ORBIT-TRADE-AI/releases?per_page=30"
    private const val APK_ASSET_NAME = "ORBIT-TRADE-AI.apk"

    suspend fun checkForUpdate(context: Context): OrbitRelease? = withContext(Dispatchers.IO) {
        val connection = (URL(RELEASES_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 12000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "ORBIT-TRADE-AI-Android")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("بررسی نسخه از GitHub ناموفق بود (${connection.responseCode})")
            }
            val releases = JSONArray(connection.inputStream.bufferedReader().use { it.readText() })
            val installedCode = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(context.packageName, 0)).toInt()

            // GitHub's /releases/latest excludes prereleases; ORBIT's CI APKs are prereleases.
            for (index in 0 until releases.length()) {
                val release = releases.optJSONObject(index) ?: continue
                if (release.optBoolean("draft", true)) continue
                val tag = release.optString("tag_name")
                if (!tag.startsWith("orbit-apk-") && !tag.startsWith("v")) continue

                // Both CI and manual releases embed the monotonically increasing
                // UTC-minute versionCode in the release title: "... APK 29971600".
                val versionCode = Regex("""APK\s+(\d+)""", RegexOption.IGNORE_CASE)
                    .find(release.optString("name"))?.groupValues?.getOrNull(1)?.toIntOrNull()
                    ?: continue
                if (versionCode <= installedCode) continue

                val assets = release.optJSONArray("assets") ?: continue
                var apkUrl: String? = null
                for (assetIndex in 0 until assets.length()) {
                    val asset = assets.optJSONObject(assetIndex) ?: continue
                    if (asset.optString("name") == APK_ASSET_NAME) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                val url = apkUrl?.takeIf { it.startsWith("https://") } ?: continue
                return@withContext OrbitRelease(
                    tag = tag,
                    versionName = release.optString("name")
                        .substringBefore(" APK ")
                        .removePrefix("ORBIT TRADE AI v")
                        .ifBlank { tag.removePrefix("v") },
                    versionCode = versionCode,
                    apkUrl = url,
                    notes = release.optString("body")
                )
            }
            null
        } finally {
            connection.disconnect()
        }
    }

    suspend fun downloadUpdate(context: Context, release: OrbitRelease): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(directory, "orbit-update.apk")
        val connection = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ORBIT-TRADE-AI-Android")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("دانلود بروزرسانی ناموفق بود (${connection.responseCode})")
            }
            connection.inputStream.use { input -> apk.outputStream().use { output -> input.copyTo(output) } }
        } finally {
            connection.disconnect()
        }
        if (apk.length() < 100_000L) {
            apk.delete()
            throw IllegalStateException("فایل بروزرسانی معتبر نیست.")
        }
        val archiveInfo = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        val archiveVersionCode = archiveInfo?.let { PackageInfoCompat.getLongVersionCode(it).toInt() }
        if (archiveInfo?.packageName != context.packageName || archiveVersionCode != release.versionCode) {
            apk.delete()
            throw IllegalStateException("نسخه یا شناسه بسته APK با اطلاعات انتشار GitHub مطابقت ندارد.")
        }
        apk
    }

    fun installDownloaded(context: Context, apk: File): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }
}
