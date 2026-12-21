package com.rootdeck.bootdroid.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.rootdeck.bootdroid.BuildConfig
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class UpdateChannel(val label: String) {
    STABLE("Stable"),
    PRE_RELEASE("Pre-release")
}

data class ReleaseInfo(
    val tagName: String,
    val version: SemanticVersion,
    val isPreRelease: Boolean,
    val apkDownloadUrl: String?,
    val expectedSha256: String?
)

sealed class UpdateCheckResult {
    data object Idle : UpdateCheckResult()
    data object Checking : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Available(val release: ReleaseInfo) : UpdateCheckResult()
    data class Downloading(val tagName: String, val progressPercent: Int) : UpdateCheckResult()
    data class ReadyToInstall(val apkFile: File) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Checks GitHub releases for Official-RootDeck/BootDroid over HTTPS,
 * downloads APKs to 0600 staging storage, verifies SHA-256 and signing certificates
 * via ApkSignatureVerifier before launching the Android installer.
 */
class UpdateDownloadManager(private val context: Context) {

    companion object {
        val CURRENT_VERSION: String = BuildConfig.VERSION_NAME
        private const val RELEASES_API =
            "https://api.github.com/repos/Official-RootDeck/BootDroid/releases"
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    suspend fun checkForUpdates(channel: UpdateChannel): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val current = SemanticVersion.parse(CURRENT_VERSION)
                ?: return@withContext UpdateCheckResult.Error("Invalid current version")

            val request = Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "BootDroid/$CURRENT_VERSION")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    RedactedLogBuffer.w("Updater", "GitHub release check returned HTTP ${response.code}")
                    return@withContext UpdateCheckResult.Error("Update check failed (HTTP ${response.code})")
                }

                val body = response.body?.string().orEmpty()
                val jsonArray = JSONArray(body)
                var latestMatch: ReleaseInfo? = null

                for (i in 0 until jsonArray.length()) {
                    val obj = jsonArray.getJSONObject(i)
                    val isDraft = obj.optBoolean("draft", false)
                    val isPre = obj.optBoolean("prerelease", false)
                    if (isDraft) continue
                    if (channel == UpdateChannel.STABLE && isPre) continue

                    val tag = obj.optString("tag_name", "")
                    val parsed = SemanticVersion.parse(tag) ?: continue
                    if (parsed <= current) continue

                    var apkUrl: String? = null
                    var sha256: String? = null
                    val assets = obj.optJSONArray("assets")
                    if (assets != null) {
                        for (j in 0 until assets.length()) {
                            val asset = assets.getJSONObject(j)
                            val name = asset.optString("name", "")
                            val url = asset.optString("browser_download_url", "")
                            if (name.endsWith(".apk", ignoreCase = true) && isSecureUrl(url)) {
                                apkUrl = url
                            }
                            if (name.endsWith(".sha256", ignoreCase = true) && isSecureUrl(url)) {
                                sha256 = fetchSha256Text(url)
                            }
                        }
                    }

                    val candidate = ReleaseInfo(
                        tagName = tag,
                        version = parsed,
                        isPreRelease = isPre,
                        apkDownloadUrl = apkUrl,
                        expectedSha256 = sha256
                    )

                    if (latestMatch == null || candidate.version > latestMatch.version) {
                        latestMatch = candidate
                    }
                }

                if (latestMatch != null) {
                    RedactedLogBuffer.i("Updater", "Found newer release: ${latestMatch.tagName}")
                    UpdateCheckResult.Available(latestMatch)
                } else {
                    RedactedLogBuffer.i("Updater", "Already on latest version ($CURRENT_VERSION)")
                    UpdateCheckResult.UpToDate(CURRENT_VERSION)
                }
            }
        } catch (e: Exception) {
            RedactedLogBuffer.w("Updater", "Update check failed: ${e.javaClass.simpleName}")
            UpdateCheckResult.Error("Unable to reach update server: ${e.localizedMessage ?: "Network error"}")
        }
    }

    suspend fun downloadAndVerify(
        release: ReleaseInfo,
        onProgress: (Int) -> Unit
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val url = release.apkDownloadUrl
            ?: return@withContext UpdateCheckResult.Error("Release contains no HTTPS APK asset")

        if (!isSecureUrl(url)) {
            return@withContext UpdateCheckResult.Error("Blocked non-HTTPS update download")
        }

        val updatesDir = File(context.filesDir, "updates").apply {
            if (!exists()) mkdirs()
        }
        val apkFile = File(updatesDir, "BootDroid-${release.version}.apk")
        if (!apkFile.canonicalPath.startsWith(updatesDir.canonicalPath + File.separator)) {
            return@withContext UpdateCheckResult.Error("Invalid update destination path")
        }
        if (apkFile.exists()) apkFile.delete()

        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "BootDroid/$CURRENT_VERSION")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("Download failed (HTTP ${response.code})")
                }
                if (!response.request.url.isHttps) {
                    return@withContext UpdateCheckResult.Error("Blocked redirect to non-HTTPS URL")
                }
                val body = response.body
                    ?: return@withContext UpdateCheckResult.Error("Empty APK download response")
                val totalBytes = body.contentLength()

                body.byteStream().use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var read: Int
                        var downloaded = 0L
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                onProgress(((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100))
                            }
                        }
                        output.flush()
                    }
                }
            }

            // Restrict downloaded APK permissions to owner-only 0600
            apkFile.setReadable(false, false)
            apkFile.setReadable(true, true)
            apkFile.setWritable(false, false)
            apkFile.setWritable(true, true)
            apkFile.setExecutable(false, false)

            // 1. Verify SHA-256 digest if release provides valid .sha256 metadata
            val expectedHash = release.expectedSha256
            if (!expectedHash.isNullOrBlank() && !ApkSignatureVerifier.verifySha256(apkFile, expectedHash)) {
                apkFile.delete()
                RedactedLogBuffer.e("Updater", "SHA-256 verification failed; deleted staged APK")
                return@withContext UpdateCheckResult.Error("Update SHA-256 checksum verification failed")
            }

            // 2. Mandatory APK signing certificate verification against installed app
            if (!ApkSignatureVerifier.verifyMatchesInstalledApp(context, apkFile)) {
                apkFile.delete()
                RedactedLogBuffer.e("Updater", "APK signature mismatch; deleted staged APK")
                return@withContext UpdateCheckResult.Error("APK signature does not match installed BootDroid signature")
            }

            RedactedLogBuffer.i("Updater", "Update APK verified successfully")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                openUnknownSourcesSettings()
                return@withContext UpdateCheckResult.Error(
                    "Allow 'Install unknown apps' for BootDroid, then retry installation."
                )
            }

            launchInstaller(apkFile)
            UpdateCheckResult.ReadyToInstall(apkFile)
        } catch (e: ActivityNotFoundException) {
            RedactedLogBuffer.e("Updater", "No package installer activity found")
            UpdateCheckResult.Error("No Android package installer available on this device.")
        } catch (e: Exception) {
            apkFile.delete()
            RedactedLogBuffer.e("Updater", "Update download/verify failed: ${e.javaClass.simpleName}")
            UpdateCheckResult.Error("Update failed: ${e.localizedMessage ?: "Unknown error"}")
        }
    }

    private fun isSecureUrl(url: String): Boolean = url.startsWith("https://")

    private fun fetchSha256Text(url: String): String? {
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful && resp.request.url.isHttps) {
                    val token = resp.body?.string()?.trim()?.split(Regex("\\s+"))?.firstOrNull()
                    token?.takeIf { SHA256_REGEX.matches(it) }
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun openUnknownSourcesSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri()
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    private fun launchInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
