package com.rootdeck.bootdroid.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * Verifies that a downloaded APK matches the signing certificate(s)
 * of the currently installed BootDroid package and optional SHA-256 digest.
 */
object ApkSignatureVerifier {

    fun verifyMatchesInstalledApp(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists() || !apkFile.isFile) {
            RedactedLogBuffer.w("UpdateVerifier", "Candidate APK missing for signature check")
            return false
        }

        val pm = context.packageManager
        val installedDigests = getInstalledSigningDigests(pm, context.packageName)
        if (installedDigests.isEmpty()) {
            RedactedLogBuffer.e("UpdateVerifier", "Unable to read installed app signing certificates")
            return false
        }

        val archiveDigests = getArchiveSigningDigests(pm, apkFile.absolutePath)
        if (archiveDigests.isEmpty()) {
            RedactedLogBuffer.e("UpdateVerifier", "Downloaded APK contains no valid signing certificates")
            return false
        }

        val matched = installedDigests.any { installed ->
            archiveDigests.any { candidate -> MessageDigest.isEqual(installed, candidate) }
        }

        RedactedLogBuffer.i("UpdateVerifier", "APK signing certificate match=$matched")
        return matched
    }

    fun verifySha256(file: File, expectedHex: String): Boolean {
        if (expectedHex.isBlank()) return false
        val normalizedExpected = expectedHex.trim().lowercase()
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(32 * 1024)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                digest.update(buf, 0, read)
            }
        }
        val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
        return actualHex == normalizedExpected
    }

    @Suppress("DEPRECATION")
    private fun getInstalledSigningDigests(pm: PackageManager, packageName: String): List<ByteArray> {
        return try {
            val info: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
            extractDigests(info)
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun getArchiveSigningDigests(pm: PackageManager, apkPath: String): List<ByteArray> {
        return try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            val info = pm.getPackageArchiveInfo(apkPath, flags) ?: return emptyList()
            extractDigests(info)
        } catch (e: Exception) {
            emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractDigests(info: PackageInfo): List<ByteArray> {
        val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptyList()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            info.signatures ?: emptyArray()
        }

        val sha256 = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig -> sha256.digest(sig.toByteArray()) }
    }
}
