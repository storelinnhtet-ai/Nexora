package com.nexora.pos.core.common

import java.io.File
import java.util.ArrayDeque

enum class LogLevel { DEBUG, INFO, WARN, ERROR }

data class DiagnosticEvent(
    val epochMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String
)

interface NexoraLogger {
    fun log(level: LogLevel, tag: String, message: String, errorCode: String? = null)
    fun recentEvents(): List<DiagnosticEvent>
}

/**
 * Offline structured logger with:
 * - Zero-PII redaction in release mode (strips phone numbers & both comma/un-comma'd MMK/Ks amounts)
 * - Bounded 200-event ring buffer
 * - Optional app-private persistence file (zero extra Android permissions required)
 * - Zero external network or crashlytics dependencies
 */
class LocalRingBufferLogger(
    private val isDebug: Boolean,
    private val clock: Clock = SystemClock,
    private val capacity: Int = 200,
    private val persistFile: File? = null
) : NexoraLogger {
    private val buffer = ArrayDeque<DiagnosticEvent>(capacity)

    init {
        val file = persistFile
        if (file != null && file.exists()) {
            runCatching {
                file.readLines().takeLast(capacity).forEach { line ->
                    val parts = line.split('|', limit = 4)
                    if (parts.size == 4) {
                        val ts = parts[0].toLongOrNull() ?: return@forEach
                        val lvl = runCatching { LogLevel.valueOf(parts[1]) }.getOrNull() ?: return@forEach
                        buffer.addLast(DiagnosticEvent(ts, lvl, parts[2], parts[3]))
                    }
                }
            }
        }
    }

    override fun log(level: LogLevel, tag: String, message: String, errorCode: String?) {
        if (!isDebug && (level == LogLevel.DEBUG || level == LogLevel.INFO)) {
            return
        }
        val sanitized = if (isDebug) message else redactPii(message)
        val finalMsg = if (errorCode != null) "[$errorCode] $sanitized" else sanitized
        val event = DiagnosticEvent(clock.nowEpochMs(), level, tag, finalMsg)
        synchronized(buffer) {
            if (buffer.size >= capacity) {
                buffer.removeFirst()
            }
            buffer.addLast(event)
            persistIfConfigured()
        }
    }

    override fun recentEvents(): List<DiagnosticEvent> = synchronized(buffer) {
        buffer.toList()
    }

    fun exportSanitizedText(): String = synchronized(buffer) {
        buffer.joinToString("\n") { e ->
            "${e.epochMs} [${e.level.name}] ${e.tag}: ${redactPii(e.message)}"
        }
    }

    private fun persistIfConfigured() {
        val file = persistFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val content = buffer.joinToString("\n") { e ->
                val safeMsg = e.message.replace('\n', ' ')
                "${e.epochMs}|${e.level.name}|${e.tag}|$safeMsg"
            }
            file.writeText(content)
        }
    }

    companion object {
        private val PHONE_REGEX = Regex("\\+?\\d[\\d\\s-]{6,}\\d")
        private val AMOUNT_REGEX = Regex("\\b(?:\\d{1,3}(?:,\\d{3})+|\\d+)\\s*(?:Ks|MMK)\\b", RegexOption.IGNORE_CASE)

        fun redactPii(input: String): String =
            input
                .replace(AMOUNT_REGEX, "[AMOUNT]")
                .replace(PHONE_REGEX, "[PHONE]")
    }
}
