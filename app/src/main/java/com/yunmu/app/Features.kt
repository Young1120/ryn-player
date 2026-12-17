package com.yunmu.app

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 纯逻辑：回看（Catchup）、PIN 锁、节目搜索、版本更新检查。
 * 本文件不做网络请求、不写日志。
 */

/** 回看地址构造：按 m3u 的 catchup / catchup-source / catchup-type 约定生成回看 URL */
object Catchup {

    /** 线路是否支持回看：声明了回看天数，或给了回看地址模板 */
    fun isSupported(line: StreamLine): Boolean =
        line.catchupDays > 0 || !line.catchupSource.isNullOrBlank()

    /**
     * 生成某档已播节目的回看地址，不可回看时返回 null：
     * - 线路不支持回看；
     * - 节目尚未结束（回看只能看已播完的）；
     * - 节目开始时间早于 catchupDays 天前（超出服务端保留期）。
     */
    fun buildUrl(
        line: StreamLine,
        programmeStartMs: Long,
        programmeStopMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (!isSupported(line)) return null
        if (programmeStopMs <= programmeStartMs) return null
        if (programmeStopMs > nowMs) return null
        if (line.catchupDays > 0) {
            val earliestMs = nowMs - line.catchupDays.toLong() * 24L * 3600_000L
            if (programmeStartMs < earliestMs) return null
        }

        val startSec = programmeStartMs / 1000
        val nowSec = nowMs / 1000
        val durationSec = (programmeStopMs - programmeStartMs) / 1000
        val durationMin = durationSec / 60

        val template = line.catchupSource?.takeIf { it.isNotBlank() }
        if (template != null) {
            return fillTemplate(
                template, programmeStartMs, programmeStopMs,
                startSec, nowSec, durationSec, durationMin
            )
        }

        return when (line.catchupType?.trim()?.lowercase(Locale.ROOT)) {
            "flussonic", "flussonic-hls", "flussonic-ts" ->
                // Flussonic 风格：在直播地址后拼 from/duration 查询参数
                appendQuery(line.url, "from=$startSec&duration=$durationSec")
            // "append" 与 "shift" 及 "default"/未声明（但声明了天数）统一按 append 处理：
            // 在直播地址后拼 utc（节目开始）与 lutc（当前时间）。
            // 注：标准 shift 模式本应由服务端按时间偏移取流，这里简化为同 append 拼接，
            // 对多数兼容 utc/lutc 参数的服务端可直接工作。
            else -> appendQuery(line.url, "utc=$startSec&lutc=$nowSec")
        }
    }

    /** 模板占位符替换；{start:PATTERN} 必须先于其他占位符处理，避免被误替换 */
    private fun fillTemplate(
        template: String,
        startMs: Long,
        stopMs: Long,
        startSec: Long,
        nowSec: Long,
        durationSec: Long,
        durationMin: Long
    ): String {
        var result = Regex("""\{start:([^}]+)\}""").replace(template) { match ->
            // PATTERN 为 SimpleDateFormat 模式，按本地时区格式化节目开始时间；
            // 模式非法时原样保留占位符，避免崩溃
            runCatching {
                SimpleDateFormat(match.groupValues[1], Locale.ROOT).format(Date(startMs))
            }.getOrElse { match.value }
        }
        val endSec = stopMs / 1000
        result = result
            .replace("\${start}", startSec.toString())
            .replace("\${end}", endSec.toString())
            .replace("{end}", endSec.toString())
            .replace("\${stop}", endSec.toString())
            .replace("{utc}", startSec.toString())
            .replace("{timestamp}", startSec.toString())
            .replace("{durationMin}", durationMin.toString())
            .replace("{duration}", durationSec.toString())
            .replace("{lutc}", nowSec.toString())

        // {Y}{m}{d}{H}{M}{S}：节目开始时间的本地时区分量
        val cal = Calendar.getInstance().apply { timeInMillis = startMs }
        result = result
            .replace("{Y}", "%04d".format(Locale.ROOT, cal.get(Calendar.YEAR)))
            .replace("{m}", "%02d".format(Locale.ROOT, cal.get(Calendar.MONTH) + 1))
            .replace("{d}", "%02d".format(Locale.ROOT, cal.get(Calendar.DAY_OF_MONTH)))
            .replace("{H}", "%02d".format(Locale.ROOT, cal.get(Calendar.HOUR_OF_DAY)))
            .replace("{M}", "%02d".format(Locale.ROOT, cal.get(Calendar.MINUTE)))
            .replace("{S}", "%02d".format(Locale.ROOT, cal.get(Calendar.SECOND)))
        return result
    }

    /** 给 URL 拼查询串：拼在 #fragment 之前，已有 ? 用 &，已以 ? 或 & 结尾则直接拼 */
    private fun appendQuery(url: String, query: String): String {
        val hash = url.indexOf('#')
        val base = if (hash >= 0) url.substring(0, hash) else url
        val fragment = if (hash >= 0) url.substring(hash) else ""
        val joined = when {
            base.endsWith("?") || base.endsWith("&") -> base + query
            base.contains("?") -> "$base&$query"
            else -> "$base?$query"
        }
        return joined + fragment
    }
}

/** 4 位 PIN 锁：只存加盐 SHA-256 哈希，不存明文 PIN */
object PinLock {

    fun isValidPin(pin: String): Boolean =
        pin.length == 4 && pin.all { it in '0'..'9' }

    /** 16 字节随机盐，hex 编码（32 个字符） */
    fun newSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.toHex()
    }

    fun hash(pin: String, salt: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$salt:$pin".toByteArray(Charsets.UTF_8))
            .toHex()

    /** 恒定时间比较，避免逐字符比较泄露匹配长度 */
    fun verify(pin: String, salt: String, expectedHash: String): Boolean {
        if (expectedHash.isBlank()) return false
        val actual = hash(pin, salt).toByteArray(Charsets.UTF_8)
        val expected = expectedHash.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(actual, expected)
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }
}

/** 节目搜索命中：频道 + 节目（已播的可走回看，未播的是预告） */
data class ProgrammeHit(val channel: Channel, val programme: Programme)

object ProgrammeSearch {

    private const val WINDOW_MS = 7L * 24 * 3600_000L

    /**
     * 按节目名搜索（包含匹配，忽略大小写），范围为 now 前后 7 天内
     * 与窗口有重叠的节目。正在播出的排最前，其余按开始时间升序；
     * 同频道同节目去重；结果截断到 limit 条。
     */
    fun search(
        channels: List<Channel>,
        epg: EpgData?,
        query: String,
        nowMs: Long = System.currentTimeMillis(),
        limit: Int = 100
    ): List<ProgrammeHit> {
        val keyword = query.trim()
        if (epg == null || keyword.isEmpty() || limit <= 0) return emptyList()
        val fromMs = nowMs - WINDOW_MS
        val toMs = nowMs + WINDOW_MS

        val seen = mutableSetOf<String>()
        val hits = mutableListOf<ProgrammeHit>()
        for (channel in channels) {
            for (programme in epg.programmesFor(channel)) {
                if (programme.stopMs <= fromMs || programme.startMs > toMs) continue
                if (!programme.title.contains(keyword, ignoreCase = true)) continue
                val dedupeKey = "${channel.key}|${programme.title.lowercase(Locale.ROOT)}" +
                    "|${programme.startMs}|${programme.stopMs}"
                if (!seen.add(dedupeKey)) continue
                hits += ProgrammeHit(channel, programme)
            }
        }
        return hits
            .sortedWith(
                compareByDescending<ProgrammeHit> {
                    nowMs in it.programme.startMs until it.programme.stopMs
                }.thenBy { it.programme.startMs }
            )
            .take(limit)
    }
}

/** GitHub Releases 更新检查：只拼地址与解析返回，网络请求由调用方完成 */
object UpdateCheck {

    // 真实 GitHub 仓库（owner/repo），更新检查读其 Releases
    const val REPO = "Young1120/yunmu-live"

    data class Release(
        val tag: String,
        val name: String,
        val notes: String,
        val htmlUrl: String,
        val isNewer: Boolean
    )

    fun latestReleaseUrl(repo: String = REPO): String =
        "https://api.github.com/repos/${repo.trim().trim('/')}/releases/latest"

    /**
     * 更新检查端点兜底链（v0.5.8）：api.github.com 国内常连不上，
     * 先试仓库 version.json 的 jsDelivr 镜像（国内可达），最后试 GitHub API。
     */
    fun endpoints(repo: String = REPO): List<String> {
        val r = repo.trim().trim('/')
        return listOf(
            "https://cdn.jsdelivr.net/gh/$r@main/version.json",
            "https://fastly.jsdelivr.net/gh/$r@main/version.json",
            latestReleaseUrl(r)
        )
    }

    /** 解析仓库 version.json：{version, name, notes, url}，缺 version 返回 null */
    fun parseVersionJson(json: String, currentVersion: String): Release? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val version = root.optString("version").trim()
            .ifBlank { root.optString("tag").trim() }
            .takeIf { it.isNotEmpty() } ?: return null
        val tag = if (version.startsWith("v") || version.startsWith("V")) version else "v$version"
        return Release(
            tag = tag,
            name = root.optString("name").trim().ifBlank { "云幕直播 $tag" },
            notes = root.optString("notes"),
            // 下载/发布页地址只允许 https，防 version.json 被篡改指向 http 钓鱼页
            htmlUrl = listOf(
                root.optString("url").trim(),
                root.optString("downloadUrl").trim()
            ).firstOrNull { it.startsWith("https://") }
                ?: "https://github.com/$REPO/releases",
            isNewer = isNewerVersion(tag, currentVersion)
        )
    }

    /** 按端点类型解析返回；version.json 与 GitHub Releases 两种格式 */
    fun parseEndpoint(url: String, json: String, currentVersion: String): Release? =
        if (url.endsWith("version.json")) parseVersionJson(json, currentVersion)
        else parseRelease(json, currentVersion)

    /**
     * 全部端点失败时的归类：都返回 HTTP 404 说明仓库暂无发布/version.json，
     * 其余（超时/DNS/连接失败等）为网络连不上。返回给用户看的文案。
     */
    fun failureMessage(errors: List<String>): String =
        if (errors.isNotEmpty() && errors.all { it.contains("HTTP 404") }) {
            "仓库暂无发布版本，暂时查不到更新"
        } else {
            "网络连不上更新服务器（已试国内镜像与 GitHub），请检查网络后重试"
        }

    /**
     * 版本号比较：去 v 前缀后按 . 分段逐段比数字，缺段补 0，
     * 非数字段按 0（如 "0.5" > "0.4.9"，"v0.4.9" > "0.4.8"）。
     */
    fun isNewerVersion(latest: String, current: String): Boolean {
        val a = segments(latest)
        val b = segments(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    /** 解析 releases/latest 返回；缺 tag_name 返回 null */
    fun parseRelease(json: String, currentVersion: String): Release? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val tag = root.optString("tag_name").trim().takeIf { it.isNotEmpty() } ?: return null
        return Release(
            tag = tag,
            name = root.optString("name").trim().ifBlank { tag },
            notes = root.optString("body"),
            htmlUrl = root.optString("html_url").trim()
                .takeIf { it.startsWith("https://") }
                ?: "https://github.com/$REPO/releases",
            isNewer = isNewerVersion(tag, currentVersion)
        )
    }

    private fun segments(version: String): List<Int> =
        version.trim().removePrefix("v").removePrefix("V")
            .split(".")
            .map { part ->
                // 取段首数字部分（如 "8-beta" 按 8），纯非数字段按 0
                part.trim().takeWhile { it.isDigit() }.toIntOrNull() ?: 0
            }
}

/** 订阅刷新后当前播放频道的处置决策（纯逻辑，可单测） */
object RefreshPolicy {
    data class Decision(
        /** 刷新后 currentIndex 应指向的下标；-1 表示当前播放频道已不在新列表 */
        val index: Int,
        /** 是否需要自动起播 index 频道 */
        val autoplay: Boolean,
        /** 正在播放的频道已被新订阅移除（不中断播放，仅提示） */
        val playingRemoved: Boolean
    )

    fun decide(playingKey: String?, freshKeys: List<String>, hasMedia: Boolean): Decision {
        if (freshKeys.isEmpty()) return Decision(-1, false, playingKey != null && hasMedia)
        val idx = if (playingKey == null) -1 else freshKeys.indexOf(playingKey)
        return when {
            idx >= 0 -> Decision(idx, !hasMedia, false)
            playingKey != null && hasMedia -> Decision(-1, false, true)
            else -> Decision(0, true, false)
        }
    }
}
