package com.yunmu.app

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 报错日志：纯本地收集，不自动上传、不联网发送。
 * 记录崩溃堆栈与关键错误事件（订阅/EPG 拉取失败、播放错误、自动切线、备份失败等），
 * 环形存储（最近 200 条且不超过 512KB），存应用私有目录。
 * 写入前统一脱敏：URL 只保留协议与域名，密码/PIN/token 等打码。
 */
data class LogEntry(
    val timeMs: Long,
    val type: String,
    val summary: String,
    val detail: String,
    val version: String,
    val device: String
) {
    fun timeLabel(): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timeMs))

    fun fullTimeLabel(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timeMs))
}

/** 脱敏与环形裁剪的纯逻辑，可单元测试 */
object LogSanitizer {
    const val MAX_ENTRIES = 200
    const val MAX_BYTES = 512 * 1024

    private val urlRegex = Regex("""(?i)\b(https?|rtsp|rtmp)://([^\s/'"<>]+)(/[^\s'"<>]*)?""")
    private val secretRegex = Regex(
        """(?i)\b(password|passwd|pwd|pin|token|secret|api[-_]?key|authorization|cookie)\b\s*[:=]\s*[^\s,;'"&]+"""
    )
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._\-+/=]+""")
    // URL 查询串里形似凭证的参数（脱敏 URL 后一般已去掉，这里兜底裸参数串）
    private val querySecretRegex = Regex(
        """(?i)([?&](?:token|key|sign|signature|auth|password|pwd|pin)=)[^&\s'"]+"""
    )

    /** URL 只保留协议://域名[:端口]，路径与查询串打码；凭证类键值打码 */
    fun sanitize(text: String): String {
        var out = urlRegex.replace(text) { m ->
            val scheme = m.groupValues[1].lowercase()
            // 去掉 userinfo（user:pass@host）
            val host = m.groupValues[2].substringAfterLast('@')
            val path = m.groupValues[3]
            if (path.isEmpty() || path == "/") "$scheme://$host"
            else "$scheme://$host/***"
        }
        out = querySecretRegex.replace(out) { it.groupValues[1] + "***" }
        // Bearer 先处理，否则 Authorization: Bearer xxx 只会打码 Bearer 一词、漏掉令牌
        out = bearerRegex.replace(out, "Bearer ***")
        out = secretRegex.replace(out) { m ->
            m.value.substringBefore('=').substringBefore(':').trim() + "=***"
        }
        return out
    }

    /** 环形裁剪：保留最近的条目，总条数与总字节数（UTF-8 估算）任一超限就从最旧丢弃 */
    fun trim(entries: List<LogEntry>): List<LogEntry> {
        var result = entries.takeLast(MAX_ENTRIES)
        var bytes = result.sumOf { encodedSize(it) }
        var drop = 0
        while (bytes > MAX_BYTES && drop < result.size) {
            bytes -= encodedSize(result[drop])
            drop++
        }
        if (drop > 0) result = result.drop(drop)
        return result
    }

    fun encodedSize(entry: LogEntry): Int =
        ErrorLogCodec.encode(entry).toByteArray(Charsets.UTF_8).size + 1
}

/** 单行编码：一行一条，字段制表符分隔并转义，保证堆栈多行也能存一行 */
object ErrorLogCodec {
    private fun esc(s: String): String = s
        .replace("\\", "\\\\").replace("\t", "\\t")
        .replace("\n", "\\n").replace("\r", "\\r")

    private fun unesc(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    '\\' -> sb.append('\\')
                    else -> { sb.append(s[i]); sb.append(s[i + 1]) }
                }
                i += 2
            } else {
                sb.append(s[i]); i++
            }
        }
        return sb.toString()
    }

    fun encode(entry: LogEntry): String = listOf(
        entry.timeMs.toString(), esc(entry.type), esc(entry.summary),
        esc(entry.detail), esc(entry.version), esc(entry.device)
    ).joinToString("\t")

    fun decode(line: String): LogEntry? {
        val parts = line.split("\t")
        if (parts.size < 6) return null
        val time = parts[0].toLongOrNull() ?: return null
        return LogEntry(
            time, unesc(parts[1]), unesc(parts[2]),
            unesc(parts[3]), unesc(parts[4]), unesc(parts[5])
        )
    }
}

object ErrorLog {
    private var logFile: File? = null
    private var crashMarker: File? = null
    private var version: String = ""
    private var device: String = ""
    private var handlerInstalled = false

    /** 应用启动时调用：准备文件、装崩溃捕获（链式调用原处理器，不吞崩溃） */
    @Synchronized
    fun init(context: Context, appVersion: String) {
        version = appVersion
        device = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}" +
            " (API ${Build.VERSION.SDK_INT})"
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        logFile = File(dir, "error-log.txt")
        crashMarker = File(dir, "crash-pending")
        if (!handlerInstalled) {
            handlerInstalled = true
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    record(
                        "崩溃",
                        "${error.javaClass.simpleName}: ${error.message ?: ""}",
                        stackTraceOf(error)
                    )
                    crashMarker?.writeText(System.currentTimeMillis().toString())
                }
                previous?.uncaughtException(thread, error)
            }
        }
    }

    /** 上次运行是否崩溃过；调用后清除标记，只提示一次 */
    @Synchronized
    fun consumeCrashNotice(): Boolean {
        val marker = crashMarker ?: return false
        val pending = marker.exists()
        if (pending) runCatching { marker.delete() }
        return pending
    }

    fun record(type: String, summary: String, detail: String = "") {
        val entry = LogEntry(
            timeMs = System.currentTimeMillis(),
            type = type,
            summary = LogSanitizer.sanitize(summary).take(500),
            detail = LogSanitizer.sanitize(detail).take(8_000),
            version = version,
            device = device
        )
        append(entry)
    }

    fun recordError(type: String, summary: String, error: Throwable) {
        record(type, summary, stackTraceOf(error))
    }

    @Synchronized
    private fun append(entry: LogEntry) {
        val file = logFile ?: return
        runCatching {
            val entries = LogSanitizer.trim(readAllLocked() + entry)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(
                entries.joinToString("\n") { ErrorLogCodec.encode(it) } +
                    if (entries.isEmpty()) "" else "\n",
                Charsets.UTF_8
            )
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    /** 全部日志，最新在前 */
    @Synchronized
    fun entries(): List<LogEntry> = readAllLocked().asReversed()

    private fun readAllLocked(): List<LogEntry> {
        val file = logFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines(Charsets.UTF_8).mapNotNull { ErrorLogCodec.decode(it) }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun clear() {
        runCatching { logFile?.delete() }
        runCatching { crashMarker?.delete() }
    }

    /** 导出文本（已脱敏），供分享/存文件 */
    fun exportText(): String {
        val list = entries()
        return buildString {
            appendLine("云幕直播报错日志（纯本地记录，导出时已脱敏）")
            appendLine("版本 $version · $device")
            appendLine("共 ${list.size} 条，最新在前")
            appendLine()
            for (e in list) {
                appendLine("[${e.fullTimeLabel()}] [${e.type}] ${e.summary}")
                appendLine("版本 ${e.version} · ${e.device}")
                if (e.detail.isNotBlank()) appendLine(e.detail)
                appendLine("----")
            }
        }
    }

    private fun stackTraceOf(error: Throwable): String {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        return sw.toString()
    }
}
