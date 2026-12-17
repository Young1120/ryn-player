package com.yunmu.app

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 纯逻辑为主：回看（Catchup）、PIN 锁、节目搜索、版本更新检查。
 * 除 UpdateCheck.checkParallel（并行拉端点，须 IO 线程调用）外不做网络请求、不写日志。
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
            .replace("{start}", startSec.toString())
            .replace("\${end}", endSec.toString())
            .replace("{end}", endSec.toString())
            .replace("\${stop}", endSec.toString())
            .replace("{stop}", endSec.toString())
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

/**
 * 4 位 PIN 锁：只存加盐慢哈希，不存明文 PIN。
 * 慢哈希为多轮迭代 SHA-256（minSdk 23 无 PBKDF2WithHmacSHA256，故手写迭代；
 * 4 位 PIN 空间只有 1 万，慢哈希主要抬高离线穷举成本，配合失败锁定）。
 * 新哈希带 v2: 前缀与轮数；旧版单轮哈希仍可验证（verify 自动兼容），
 * 用户下次改 PIN 时自动升级为新格式。
 */
object PinLock {

    /** 迭代轮数：电视 CPU 上单次验证约几十毫秒量级，离线穷举成本放大同倍数 */
    const val HASH_ROUNDS = 60_000
    private const val HASH_PREFIX = "v2:"

    fun isValidPin(pin: String): Boolean =
        pin.length == 4 && pin.all { it in '0'..'9' }

    /** 16 字节随机盐，hex 编码（32 个字符） */
    fun newSalt(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.toHex()
    }

    fun hash(pin: String, salt: String): String =
        HASH_PREFIX + HASH_ROUNDS + ":" + iteratedHash(pin, salt, HASH_ROUNDS)

    private fun iteratedHash(pin: String, salt: String, rounds: Int): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var current = digest.digest("$salt:$pin".toByteArray(Charsets.UTF_8))
        val saltBytes = salt.toByteArray(Charsets.UTF_8)
        repeat((rounds - 1).coerceAtLeast(0)) {
            digest.reset()
            digest.update(current)
            digest.update(saltBytes)
            current = digest.digest()
        }
        return current.toHex()
    }

    /** 旧版单轮哈希（仅 verify 兼容旧存量，不再新写） */
    private fun legacyHash(pin: String, salt: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$salt:$pin".toByteArray(Charsets.UTF_8))
            .toHex()

    /** 恒定时间比较，避免逐字符比较泄露匹配长度；兼容 v2 多轮与旧版单轮 */
    fun verify(pin: String, salt: String, expectedHash: String): Boolean {
        if (expectedHash.isBlank()) return false
        val expected = expectedHash.trim()
        val actual = if (expected.startsWith(HASH_PREFIX)) {
            // 格式 v2:<轮数>:<hex>，轮数以存储值为准（将来调轮数不影响旧哈希验证）
            val rounds = expected.removePrefix(HASH_PREFIX)
                .substringBefore(':').toIntOrNull()
                ?.takeIf { it in 1..1_000_000 } ?: return false
            HASH_PREFIX + rounds + ":" + iteratedHash(pin, salt, rounds)
        } else {
            legacyHash(pin, salt)
        }
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.UTF_8),
            expected.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)
        )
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

    /** repo 只允许 owner/repo 形式，防拼出指向其他路径的地址 */
    private fun safeRepo(repo: String): String {
        val r = repo.trim().trim('/')
        return if (Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(r)) r else REPO
    }

    fun latestReleaseUrl(repo: String = REPO): String =
        "https://api.github.com/repos/${safeRepo(repo)}/releases/latest"

    /**
     * 更新检查端点兜底链（v0.5.8）：api.github.com 国内常连不上，
     * 先试仓库 version.json 的 jsDelivr 镜像（国内可达），最后试 GitHub API。
     */
    fun endpoints(repo: String = REPO): List<String> {
        val r = safeRepo(repo)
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
            // 下载/发布页地址只允许 github 域 https，防 version.json 被篡改指向钓鱼页
            htmlUrl = listOf(
                root.optString("url").trim(),
                root.optString("downloadUrl").trim()
            ).firstOrNull { isAllowedReleaseUrl(it) }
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
                .takeIf { isAllowedReleaseUrl(it) }
                ?: "https://github.com/$REPO/releases",
            isNewer = isNewerVersion(tag, currentVersion)
        )
    }

    /**
     * 发布页/下载地址域名白名单：只允许 github.com 及其子域的 https 地址。
     * version.json 在镜像 CDN 上，内容被篡改时也不能把用户引到第三方下载页。
     * 注意：githubusercontent.com 不再放行——它只是文件托管域，不是发布页，
     * 之前放行会让篡改的 version.json 把用户引到任意托管文件当“下载地址”。
     */
    fun isAllowedReleaseUrl(url: String): Boolean {
        val parsed = runCatching { java.net.URL(url.trim()) }.getOrNull() ?: return false
        if (parsed.protocol != "https") return false
        val host = parsed.host.lowercase(Locale.ROOT)
        return host == "github.com" || host.endsWith(".github.com")
    }

    /** 是否为降级（目标版本低于当前）：更新检查永不提示/接受降级 */
    fun isDowngrade(target: String, current: String): Boolean =
        isNewerVersion(current, target)

    /**
     * 从多端点结果里挑可接受的最高版本：只接受严格高于当前版本的，
     * 镜像返回旧版/降级一律忽略；无可接受返回 null。
     */
    fun pickAcceptable(releases: List<Release>, currentVersion: String): Release? =
        releases.filter { isNewerVersion(it.tag, currentVersion) }
            .maxWithOrNull { a, b ->
                when {
                    isNewerVersion(a.tag, b.tag) -> 1
                    isNewerVersion(b.tag, a.tag) -> -1
                    else -> 0
                }
            }

    /** 并行检查结果：可接受的新版（无则 null）+ 各端点错误文案 */
    data class CheckResult(val release: Release?, val errors: List<String>)

    /**
     * 并行查全部端点（镜像 + GitHub API 同时发），取可接受的最高版本。
     * 串行逐个试时被墙端点要等满超时才轮到镜像；并行总时长≈最慢一个端点。
     * 本函数做网络请求，调用方须在 IO 线程调用。降级结果不返回。
     */
    fun checkParallel(
        currentVersion: String,
        userAgent: String,
        repo: String = REPO,
        timeoutMs: Long = 35_000L
    ): CheckResult {
        val urls = endpoints(repo)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(urls.size) { r ->
            Thread(r, "update-check").apply { isDaemon = true }
        }
        try {
            val futures = urls.map { url ->
                executor.submit<Release?> {
                    val json = Fetcher.fetchTextWithHeaders(
                        url, userAgent,
                        mapOf("Accept" to "application/vnd.github+json")
                    )
                    parseEndpoint(url, json, currentVersion)
                        ?: throw IllegalStateException("HTTP 404（无版本信息）")
                }
            }
            val releases = mutableListOf<Release>()
            val errors = mutableListOf<String>()
            val deadline = System.currentTimeMillis() + timeoutMs
            for (future in futures) {
                val remaining = deadline - System.currentTimeMillis()
                try {
                    if (remaining <= 0) throw java.util.concurrent.TimeoutException()
                    future.get(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
                        ?.let { releases += it }
                } catch (e: Exception) {
                    future.cancel(true)
                    val cause = (e as? java.util.concurrent.ExecutionException)?.cause ?: e
                    errors += FetchErrors.describe(cause)
                }
            }
            return CheckResult(pickAcceptable(releases, currentVersion), errors)
        } finally {
            executor.shutdownNow()
        }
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
