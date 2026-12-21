package com.rootdeck.bootdroid.root

import android.os.Build
import com.rootdeck.bootdroid.logging.RedactedLogBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class RootCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val isSuccess: Boolean get() = exitCode == 0
}

interface RootShell {
    suspend fun isRootAvailable(): Boolean
    suspend fun exec(script: String, env: Map<String, String> = emptyMap()): RootCommandResult
}

/**
 * Hardened root shell executor.
 * Uses ProcessBuilder(listOf("su", "-c", script)) and passes all dynamic values
 * strictly through pb.environment() — never string-interpolating file paths into scripts.
 */
class RealRootShell(
    private val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS
) : RootShell {

    override suspend fun isRootAvailable(): Boolean = withContext(Dispatchers.IO) {
        val result = execInternal("id -u", emptyMap(), ROOT_CHECK_TIMEOUT_SECONDS)
        val granted = result.isSuccess && result.stdout == "0"
        RedactedLogBuffer.i("RootShell", "Root availability check: granted=$granted")
        granted
    }

    override suspend fun exec(
        script: String,
        env: Map<String, String>
    ): RootCommandResult = withContext(Dispatchers.IO) {
        val result = execInternal(script, env, timeoutSeconds)
        RedactedLogBuffer.d(
            "RootShell",
            "Executed root script (exit=${result.exitCode}, envKeys=${env.keys.joinToString(",")})"
        )
        result
    }

    private suspend fun execInternal(
        script: String,
        env: Map<String, String>,
        limitSeconds: Long
    ): RootCommandResult = coroutineScope {
        var process: Process? = null
        try {
            val pb = ProcessBuilder(listOf("su", "-c", script))
            pb.redirectErrorStream(false)
            pb.environment().putAll(env)
            val started = pb.start()
            process = started
            started.outputStream.close()

            val stdoutDeferred = async(Dispatchers.IO) {
                BufferedReader(InputStreamReader(started.inputStream)).use { it.readText().trim() }
            }
            val stderrDeferred = async(Dispatchers.IO) {
                BufferedReader(InputStreamReader(started.errorStream)).use { it.readText().trim() }
            }

            val exitCode: Int? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (started.waitFor(limitSeconds, TimeUnit.SECONDS)) started.exitValue() else null
            } else {
                withTimeoutOrNull(limitSeconds * 1_000L) {
                    async(Dispatchers.IO) { started.waitFor() }.await()
                }
            }

            if (exitCode == null) {
                started.terminateSafely()
                stdoutDeferred.cancel()
                stderrDeferred.cancel()
                RedactedLogBuffer.w("RootShell", "Root command timed out after ${limitSeconds}s")
                return@coroutineScope RootCommandResult(
                    exitCode = -2,
                    stdout = "",
                    stderr = "Root shell command timed out after ${limitSeconds}s"
                )
            }

            RootCommandResult(
                exitCode = exitCode,
                stdout = stdoutDeferred.await(),
                stderr = stderrDeferred.await()
            )
        } catch (e: Exception) {
            process?.terminateSafely()
            RedactedLogBuffer.e("RootShell", "Root execution error: ${e.message ?: e.javaClass.simpleName}")
            RootCommandResult(
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: "Shell execution error"
            )
        }
    }

    private fun Process.terminateSafely() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            destroyForcibly()
        } else {
            destroy()
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_SECONDS = 30L
        private const val ROOT_CHECK_TIMEOUT_SECONDS = 15L
    }
}
