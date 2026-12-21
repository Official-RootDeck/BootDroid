package com.rootdeck.bootdroid.usb

import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import com.rootdeck.bootdroid.root.RootShell
import java.io.File

enum class MountStep(val label: String, val progress: Float) {
    RESOLVING("Resolving image", 0.25f),
    CREATING_LUN("Creating LUN", 0.50f),
    LINKING("Linking ConfigFS", 0.75f),
    BINDING("Binding UDC", 1.0f)
}

/**
 * Manages USB Mass Storage / CD-ROM gadget emulation via ConfigFS or legacy android_usb.
 * Passes all file paths and flags strictly through environment variables to RootShell.
 */
class ConfigFsGadgetController {

    suspend fun mount(
        shell: RootShell,
        imagePath: String,
        isCdRom: Boolean,
        isReadOnly: Boolean,
        onStep: (MountStep) -> Unit
    ): Result<String> {
        onStep(MountStep.RESOLVING)
        if (imagePath.isBlank() || imagePath.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("Invalid disk image path"))
        }
        val imageFile = File(imagePath)
        if (!imageFile.exists() || !imageFile.isFile) {
            RedactedLogBuffer.e("ConfigFS", "Staged image file not found on disk")
            return Result.failure(IllegalStateException("Disk image file no longer exists on device"))
        }

        onStep(MountStep.CREATING_LUN)
        val createLunScript = """
            if [ -d /config/usb_gadget/g1 ]; then
              mkdir -p /config/usb_gadget/g1/functions/mass_storage.0/lun.0
            fi
        """.trimIndent()
        val lunResult = shell.exec(createLunScript)
        if (!lunResult.isSuccess) {
            RedactedLogBuffer.w("ConfigFS", "LUN prep returned exit=${lunResult.exitCode}")
        }

        onStep(MountStep.LINKING)
        val linkScript = """
            LUN_FILE=""
            for candidate in \
              /config/usb_gadget/g1/functions/mass_storage.0/lun.0/file \
              /config/usb_gadget/g1/functions/mass_storage.usb0/lun0/file \
              /config/usb_gadget/g1/functions/mass_storage.0/lun0/file \
              /sys/class/android_usb/android0/f_mass_storage/lun0/file \
              /sys/class/android_usb/android0/f_mass_storage/lun/file; do
              if [ -e "${'$'}candidate" ]; then
                LUN_FILE="${'$'}candidate"
                break
              fi
            done
            if [ -z "${'$'}LUN_FILE" ]; then
              echo "No USB mass_storage LUN node found" >&2
              exit 2
            fi
            LUN_DIR="${'$'}(dirname "${'$'}LUN_FILE")"
            printf "" > "${'$'}LUN_FILE"
            if [ -f "${'$'}LUN_DIR/cdrom" ]; then
              printf "%s" "${'$'}BOOTDROID_CDROM" > "${'$'}LUN_DIR/cdrom"
            fi
            if [ -f "${'$'}LUN_DIR/ro" ]; then
              printf "%s" "${'$'}BOOTDROID_RO" > "${'$'}LUN_DIR/ro"
            fi
            printf "%s" "${'$'}BOOTDROID_IMG_PATH" > "${'$'}LUN_FILE"
        """.trimIndent()

        val env = mapOf(
            "BOOTDROID_IMG_PATH" to imageFile.canonicalPath,
            "BOOTDROID_CDROM" to if (isCdRom) "1" else "0",
            "BOOTDROID_RO" to if (isReadOnly || isCdRom) "1" else "0"
        )

        val linkResult = shell.exec(linkScript, env)
        if (!linkResult.isSuccess) {
            val err = linkResult.stderr.ifBlank { "Failed to link image to USB LUN" }
            RedactedLogBuffer.e("ConfigFS", "Mount link failed: $err")
            return Result.failure(IllegalStateException(err))
        }

        onStep(MountStep.BINDING)
        val bindScript = """
            if [ -d /config/usb_gadget/g1/configs/b.1 ] && [ -d /config/usb_gadget/g1/functions/mass_storage.0 ]; then
              ln -sf /config/usb_gadget/g1/functions/mass_storage.0 /config/usb_gadget/g1/configs/b.1/f_mass_storage 2>/dev/null || true
              UDC_NAME="${'$'}(ls /sys/class/udc 2>/dev/null | head -n 1)"
              if [ -n "${'$'}UDC_NAME" ] && [ -w /config/usb_gadget/g1/UDC ]; then
                printf "%s" "${'$'}UDC_NAME" > /config/usb_gadget/g1/UDC
              fi
            fi
        """.trimIndent()
        val bindResult = shell.exec(bindScript)
        if (!bindResult.isSuccess) {
            RedactedLogBuffer.w("ConfigFS", "UDC bind returned exit=${bindResult.exitCode}: ${bindResult.stderr}")
        }

        RedactedLogBuffer.i(
            "ConfigFS",
            "Mounted image (cdrom=${env["BOOTDROID_CDROM"]}, ro=${env["BOOTDROID_RO"]})"
        )
        return Result.success("Mounted successfully")
    }

    suspend fun eject(shell: RootShell): Result<String> {
        val ejectScript = """
            # BOOTDROID_EJECT
            for candidate in \
              /config/usb_gadget/g1/functions/mass_storage.0/lun.0/file \
              /config/usb_gadget/g1/functions/mass_storage.usb0/lun0/file \
              /config/usb_gadget/g1/functions/mass_storage.0/lun0/file \
              /sys/class/android_usb/android0/f_mass_storage/lun0/file \
              /sys/class/android_usb/android0/f_mass_storage/lun/file; do
              if [ -w "${'$'}candidate" ]; then
                printf "" > "${'$'}candidate" 2>/dev/null || true
              fi
            done
            rm -f /config/usb_gadget/g1/configs/b.1/f_mass_storage 2>/dev/null || true
            setprop sys.usb.config mtp,adb 2>/dev/null || true
        """.trimIndent()

        val result = shell.exec(ejectScript, mapOf("BOOTDROID_ACTION" to "EJECT"))
        return if (result.isSuccess) {
            RedactedLogBuffer.i("ConfigFS", "Ejected LUN and restored ADB/MTP")
            Result.success("Ejected and restored ADB/MTP")
        } else {
            RedactedLogBuffer.e("ConfigFS", "Eject failed: ${result.stderr}")
            Result.failure(IllegalStateException(result.stderr.ifBlank { "Eject failed" }))
        }
    }
}
