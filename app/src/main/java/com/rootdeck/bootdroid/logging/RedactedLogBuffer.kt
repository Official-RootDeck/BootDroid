package com.rootdeck.bootdroid.logging

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel(val priority: Int, val label: String) {
    ERROR(4, "Error"),
    WARN(3, "Warn"),
    INFO(2, "Info"),
    DEBUG(1, "Debug")
}

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String
)

/**
 * Thread-safe 64 KB bounded ring buffer that automatically redacts
 * absolute file paths and content URIs before storing log lines.
 */
object RedactedLogBuffer {
    private const val MAX_BYTES = 64 * 1024
    private val entries = ArrayDeque<LogEntry>()
    private var totalBytes = 0

    @Volatile
    var minLevel: LogLevel = LogLevel.DEBUG

    private val pathRegex = Regex(
        pattern = "(/(?:storage|sdcard|mnt|data|proc|sys|config|vendor|cache|tmp)[^\\s\"']+)",
        option = RegexOption.IGNORE_CASE
    )
    private val contentUriRegex = Regex(
        pattern = "((?:content|file)://[^\\s\"']+)",
        option = RegexOption.IGNORE_CASE
    )
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun log(level: LogLevel, tag: String, rawMessage: String) {
        if (level.priority < minLevel.priority) return

        val sanitized = redact(rawMessage)
        val entry = LogEntry(
            timestamp = timeFormat.format(Date()),
            level = level,
            tag = tag,
            message = sanitized
        )
        val approxSize = entrySize(entry)
        entries.addLast(entry)
        totalBytes += approxSize

        while (totalBytes > MAX_BYTES && entries.isNotEmpty()) {
            val removed = entries.removeFirst()
            totalBytes = (totalBytes - entrySize(removed)).coerceAtLeast(0)
        }
    }

    fun d(tag: String, msg: String) = log(LogLevel.DEBUG, tag, msg)
    fun i(tag: String, msg: String) = log(LogLevel.INFO, tag, msg)
    fun w(tag: String, msg: String) = log(LogLevel.WARN, tag, msg)
    fun e(tag: String, msg: String) = log(LogLevel.ERROR, tag, msg)

    @Synchronized
    fun snapshot(): List<LogEntry> = entries.toList()

    @Synchronized
    fun exportText(): String = entries.joinToString("\n") {
        "[${it.timestamp}] [${it.level.label.uppercase()}] ${it.tag}: ${it.message}"
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalBytes = 0
    }

    fun redact(input: String): String {
        val withoutPaths = input.replace(pathRegex) { matchResult ->
            val path = matchResult.value
            when {
                path.startsWith("/config/usb_gadget") ||
                    path.startsWith("/sys/class/android_usb") -> path
                else -> "<redacted-path>"
            }
        }
        return withoutPaths.replace(contentUriRegex, "<redacted-uri>")
    }

    private fun entrySize(entry: LogEntry): Int {
        return entry.timestamp.length + entry.tag.length + entry.message.length + 16
    }
}
