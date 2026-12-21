package com.rootdeck.bootdroid

import com.rootdeck.bootdroid.logging.LogLevel
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import com.rootdeck.bootdroid.root.RootCommandResult
import com.rootdeck.bootdroid.root.RootShell
import com.rootdeck.bootdroid.update.SemanticVersion
import com.rootdeck.bootdroid.usb.ConfigFsGadgetController
import com.rootdeck.bootdroid.usb.MountStep
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class ExampleUnitTest {

  @Before
  fun resetLogs() {
    RedactedLogBuffer.clear()
    RedactedLogBuffer.minLevel = LogLevel.INFO
  }

  @Test
  fun `semantic version comparison handles numeric segments`() {
    val v14811 = SemanticVersion.parse("v1.4.8.11")!!
    val v14812 = SemanticVersion.parse("v1.4.8.12")!!
    val v19 = SemanticVersion.parse("v1.9.0")!!
    val v110 = SemanticVersion.parse("1.10.0")!!
    assertTrue(v14812 > v14811)
    assertTrue(v110 > v19)
    assertTrue(v110 > v14812)
    assertEquals(0, SemanticVersion.parse("1.4")!!.compareTo(SemanticVersion.parse("1.4.0.0")!!))
    assertNull(SemanticVersion.parse("invalid-tag"))
  }

  @Test
  fun `log buffer redacts user file paths and content or file URIs while keeping sysfs gadget paths`() {
    val redacted = RedactedLogBuffer.redact(
      "Mounted /storage/emulated/0/Download/ubuntu.iso from content://com.android.providers/doc/1 and file:///tmp/test.iso to /config/usb_gadget/g1/functions/mass_storage.0/lun.0/file"
    )
    assertFalse(redacted.contains("/storage/emulated/0"))
    assertFalse(redacted.contains("content://"))
    assertFalse(redacted.contains("file://"))
    assertTrue(redacted.contains("<redacted-path>"))
    assertTrue(redacted.contains("<redacted-uri>"))
    assertTrue(redacted.contains("/config/usb_gadget/g1/functions/mass_storage.0/lun.0/file"))
  }

  @Test
  fun `log buffer respects verbosity filter`() {
    RedactedLogBuffer.minLevel = LogLevel.WARN
    RedactedLogBuffer.d("Test", "debug hidden")
    RedactedLogBuffer.i("Test", "info hidden")
    RedactedLogBuffer.w("Test", "warn shown")
    RedactedLogBuffer.e("Test", "error shown")

    val snapshot = RedactedLogBuffer.snapshot()
    assertEquals(2, snapshot.size)
    assertEquals(LogLevel.WARN, snapshot[0].level)
    assertEquals(LogLevel.ERROR, snapshot[1].level)
  }

  @Test
  fun `gadget controller rejects blank or missing image files before running shell`() = runTest {
    var invoked = false
    val recordingShell = object : RootShell {
      override suspend fun isRootAvailable() = true
      override suspend fun exec(script: String, env: Map<String, String>): RootCommandResult {
        invoked = true
        return RootCommandResult(0, "", "")
      }
    }

    val controller = ConfigFsGadgetController()
    val missingResult = controller.mount(
      shell = recordingShell,
      imagePath = "/nonexistent/path/boot.iso",
      isCdRom = false,
      isReadOnly = true,
      onStep = {}
    )
    assertTrue(missingResult.isFailure)
    assertFalse(invoked)
  }

  @Test
  fun `gadget controller passes image path strictly via environment variables`() = runTest {
    val tempFile = File.createTempFile("bootdroid_test_';id;#", ".iso")
    tempFile.deleteOnExit()
    val capturedScripts = mutableListOf<String>()
    val capturedEnvs = mutableListOf<Map<String, String>>()
    val steps = mutableListOf<MountStep>()

    val recordingShell = object : RootShell {
      override suspend fun isRootAvailable() = true
      override suspend fun exec(script: String, env: Map<String, String>): RootCommandResult {
        capturedScripts += script
        capturedEnvs += env
        return RootCommandResult(0, "", "")
      }
    }

    val controller = ConfigFsGadgetController()
    val result = controller.mount(
      shell = recordingShell,
      imagePath = tempFile.absolutePath,
      isCdRom = true,
      isReadOnly = false, // CD-ROM must enforce ro=1
      onStep = { steps += it }
    )

    assertTrue(result.isSuccess)
    assertEquals(MountStep.entries, steps)
    assertTrue(capturedScripts.none { it.contains(tempFile.name) })
    val linkEnv = capturedEnvs.first { it.containsKey("BOOTDROID_IMG_PATH") }
    assertEquals(tempFile.canonicalPath, linkEnv["BOOTDROID_IMG_PATH"])
    assertEquals("1", linkEnv["BOOTDROID_CDROM"])
    assertEquals("1", linkEnv["BOOTDROID_RO"])
  }
}
