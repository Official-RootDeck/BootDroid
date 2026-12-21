package com.rootdeck.bootdroid.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.rootdeck.bootdroid.BuildConfig
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

interface BundledAssetSource {
    fun exists(): Boolean
    fun declaredLength(): Long?
    fun openStream(): InputStream
}

class AndroidBundledAssetSource(
    private val context: Context,
    private val assetName: String = BundledImageManager.ASSET_FILE_NAME
) : BundledAssetSource {

    override fun exists(): Boolean {
        val topLevelAssets = runCatching { context.assets.list("").orEmpty() }.getOrDefault(emptyArray())
        if (assetName in topLevelAssets) return true
        return runCatching {
            context.assets.open(assetName).use { true }
        }.getOrDefault(false)
    }

    override fun declaredLength(): Long? {
        return runCatching {
            context.assets.openFd(assetName).use { fd ->
                fd.length.takeIf { it >= 0L }
            }
        }.getOrNull()
    }

    override fun openStream(): InputStream = context.assets.open(assetName)
}

interface BundledMetadataStore {
    fun getVersionCode(): Long
    fun getSizeBytes(): Long
    fun getSha256(): String?
    fun save(versionCode: Long, sizeBytes: Long, sha256: String)
}

class SharedPrefsBundledMetadataStore(
    private val prefs: SharedPreferences
) : BundledMetadataStore {
    override fun getVersionCode(): Long = prefs.getLong(KEY_VERSION_CODE, -1L)
    override fun getSizeBytes(): Long = prefs.getLong(KEY_SIZE_BYTES, -1L)
    override fun getSha256(): String? = prefs.getString(KEY_SHA256, null)

    override fun save(versionCode: Long, sizeBytes: Long, sha256: String) {
        prefs.edit {
            putLong(KEY_VERSION_CODE, versionCode)
            putLong(KEY_SIZE_BYTES, sizeBytes)
            putString(KEY_SHA256, sha256)
        }
    }

    companion object {
        private const val KEY_VERSION_CODE = "bundled_info_version_code"
        private const val KEY_SIZE_BYTES = "bundled_info_size_bytes"
        private const val KEY_SHA256 = "bundled_info_sha256"
    }
}

sealed class BundledImageStatus {
    data object Pending : BundledImageStatus()

    data class Ready(
        val file: File,
        val sizeBytes: Long,
        val sha256: String,
        val newlyExtracted: Boolean
    ) : BundledImageStatus()

    data class AssetMissing(
        val message: String,
        val preservedExistingFile: File? = null,
        val preservedSizeBytes: Long? = null,
        val preservedSha256: String? = null
    ) : BundledImageStatus()

    data class Error(
        val message: String,
        val preservedExistingFile: File? = null
    ) : BundledImageStatus()
}

/**
 * Extracts, verifies, and maintains the default bundled information disk image
 * (`app/src/main/assets/BOOTDROID_INFO.img`) inside private app storage.
 *
 * Designed to avoid redundant copies across launches, protect any valid existing
 * extracted or user-managed image on failure, and degrade gracefully if the binary
 * asset is absent during development builds.
 */
class BundledImageManager(
    private val bundledDir: File,
    private val assetSource: BundledAssetSource,
    private val metadataStore: BundledMetadataStore,
    private val appVersionCode: Long
) {

    constructor(context: Context) : this(
        bundledDir = File(context.filesDir, BUNDLED_DIR_NAME),
        assetSource = AndroidBundledAssetSource(context, ASSET_FILE_NAME),
        metadataStore = SharedPrefsBundledMetadataStore(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ),
        appVersionCode = BuildConfig.VERSION_CODE.toLong()
    )

    suspend fun ensureExtracted(): BundledImageStatus = withContext(Dispatchers.IO) {
        if (!bundledDir.exists() && !bundledDir.mkdirs()) {
            return@withContext BundledImageStatus.Error("Unable to create bundled image storage directory.")
        }

        val targetFile = File(bundledDir, ASSET_FILE_NAME)
        val tempFile = File(bundledDir, "$ASSET_FILE_NAME.tmp")

        val canonicalBase = bundledDir.canonicalPath
        val canonicalTarget = targetFile.canonicalPath
        val canonicalTemp = tempFile.canonicalPath
        if (!canonicalTarget.startsWith(canonicalBase + File.separator) ||
            !canonicalTemp.startsWith(canonicalBase + File.separator)
        ) {
            return@withContext BundledImageStatus.Error("Invalid bundled image path confinement.")
        }

        val existingValidSha = validateExistingFile(targetFile)

        if (!assetSource.exists()) {
            val missingMsg =
                "Bundled image asset '$ASSET_FILE_NAME' is missing from APK assets. " +
                    "Place app/src/main/assets/$ASSET_FILE_NAME before local compilation."
            RedactedLogBuffer.w("BundledImage", missingMsg)
            return@withContext if (existingValidSha != null) {
                BundledImageStatus.AssetMissing(
                    message = missingMsg,
                    preservedExistingFile = targetFile,
                    preservedSizeBytes = targetFile.length(),
                    preservedSha256 = existingValidSha
                )
            } else {
                BundledImageStatus.AssetMissing(message = missingMsg)
            }
        }

        val storedVersion = metadataStore.getVersionCode()
        val storedSize = metadataStore.getSizeBytes()
        val storedSha = metadataStore.getSha256()
        val declaredLen = assetSource.declaredLength()

        // Fast-path: skip re-extracting on launch if existing file & metadata already match this version
        if (existingValidSha != null &&
            storedVersion == appVersionCode &&
            storedSize == targetFile.length() &&
            !storedSha.isNullOrBlank() &&
            storedSha == existingValidSha &&
            (declaredLen == null || declaredLen == targetFile.length())
        ) {
            RedactedLogBuffer.d("BundledImage", "Using cached $ASSET_FILE_NAME (${storedSize} bytes)")
            return@withContext BundledImageStatus.Ready(
                file = targetFile,
                sizeBytes = storedSize,
                sha256 = storedSha,
                newlyExtracted = false
            )
        }

        // Extract to temporary file first so any existing valid image is never overwritten on failure
        return@withContext try {
            if (tempFile.exists()) {
                tempFile.delete()
            }

            val digest = MessageDigest.getInstance("SHA-256")
            var copiedBytes = 0L

            assetSource.openStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copiedBytes += read
                    }
                    output.fd.sync()
                    output.flush()
                }
            }

            if (copiedBytes <= 0L) {
                tempFile.delete()
                return@withContext fallbackOrError(
                    "Bundled asset '$ASSET_FILE_NAME' is empty (0 bytes).",
                    targetFile,
                    existingValidSha
                )
            }

            if (declaredLen != null && copiedBytes != declaredLen) {
                tempFile.delete()
                return@withContext fallbackOrError(
                    "Size mismatch while extracting '$ASSET_FILE_NAME' (copied=$copiedBytes, expected=$declaredLen).",
                    targetFile,
                    existingValidSha
                )
            }

            val actualTempSize = tempFile.length()
            if (actualTempSize != copiedBytes) {
                tempFile.delete()
                return@withContext fallbackOrError(
                    "Disk write size verification failed for '$ASSET_FILE_NAME'.",
                    targetFile,
                    existingValidSha
                )
            }

            val newSha256 = digest.digest().joinToString("") { "%02x".format(it) }

            // If existing extracted image already has identical content, avoid rewriting it
            if (existingValidSha != null && existingValidSha == newSha256 && targetFile.length() == copiedBytes) {
                tempFile.delete()
                applyOwnerOnlyPermissions(targetFile)
                metadataStore.save(appVersionCode, copiedBytes, newSha256)
                RedactedLogBuffer.i("BundledImage", "Verified unchanged $ASSET_FILE_NAME across version update")
                return@withContext BundledImageStatus.Ready(
                    file = targetFile,
                    sizeBytes = copiedBytes,
                    sha256 = newSha256,
                    newlyExtracted = false
                )
            }

            applyOwnerOnlyPermissions(tempFile)
            val backupFile = File(bundledDir, "$ASSET_FILE_NAME.bak")
            if (backupFile.exists()) backupFile.delete()

            val hadExisting = targetFile.exists()
            if (hadExisting && !targetFile.renameTo(backupFile)) {
                tempFile.delete()
                return@withContext fallbackOrError(
                    "Unable to rotate existing bundled image before upgrade.",
                    targetFile,
                    existingValidSha
                )
            }

            if (!tempFile.renameTo(targetFile)) {
                if (hadExisting && backupFile.exists()) {
                    backupFile.renameTo(targetFile)
                }
                tempFile.delete()
                return@withContext fallbackOrError(
                    "Unable to finalize extracted '$ASSET_FILE_NAME' into private storage.",
                    targetFile,
                    existingValidSha
                )
            }
            if (backupFile.exists()) {
                backupFile.delete()
            }

            metadataStore.save(appVersionCode, copiedBytes, newSha256)
            RedactedLogBuffer.i(
                "BundledImage",
                "Extracted $ASSET_FILE_NAME (${copiedBytes} bytes, sha256=${newSha256.take(12)}...)"
            )

            BundledImageStatus.Ready(
                file = targetFile,
                sizeBytes = copiedBytes,
                sha256 = newSha256,
                newlyExtracted = true
            )
        } catch (e: FileNotFoundException) {
            tempFile.delete()
            val msg = "Bundled image asset '$ASSET_FILE_NAME' was not found in APK assets."
            RedactedLogBuffer.w("BundledImage", msg)
            if (existingValidSha != null) {
                BundledImageStatus.AssetMissing(
                    message = msg,
                    preservedExistingFile = targetFile,
                    preservedSizeBytes = targetFile.length(),
                    preservedSha256 = existingValidSha
                )
            } else {
                BundledImageStatus.AssetMissing(message = msg)
            }
        } catch (e: Exception) {
            tempFile.delete()
            val msg = "Failed to extract '$ASSET_FILE_NAME': ${e.message ?: e.javaClass.simpleName}"
            RedactedLogBuffer.e("BundledImage", msg)
            fallbackOrError(msg, targetFile, existingValidSha)
        }
    }

    private fun fallbackOrError(
        errorMessage: String,
        existingFile: File,
        existingSha: String?
    ): BundledImageStatus {
        return if (existingSha != null && existingFile.exists() && existingFile.length() > 0L) {
            RedactedLogBuffer.w("BundledImage", "$errorMessage (preserved existing valid copy)")
            BundledImageStatus.Error(
                message = "$errorMessage Preserved existing valid image.",
                preservedExistingFile = existingFile
            )
        } else {
            RedactedLogBuffer.e("BundledImage", errorMessage)
            BundledImageStatus.Error(message = errorMessage)
        }
    }

    private fun validateExistingFile(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val storedSha = metadataStore.getSha256()
        val storedSize = metadataStore.getSizeBytes()
        if (storedSha.isNullOrBlank() || storedSize != file.length()) {
            return null
        }
        val actualSha = runCatching { computeFileSha256(file) }.getOrNull() ?: return null
        return if (actualSha == storedSha) actualSha else null
    }

    private fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(64 * 1024)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun applyOwnerOnlyPermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
        file.setExecutable(false, false)
    }

    companion object {
        const val ASSET_FILE_NAME = "BOOTDROID_INFO.img"
        const val BUNDLED_DIR_NAME = "bundled_images"
        private const val PREFS_NAME = "bootdroid_prefs"
    }
}
