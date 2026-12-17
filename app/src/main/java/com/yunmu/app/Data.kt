package com.yunmu.app

import android.content.Context
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream

/** 一条播放线路 */
data class StreamLine(
    val url: String,
    val userAgent: String? = null,
    val referer: String? = null,
    val sourceName: String = "",
    /** 回看（catchup）可回看天数，0 = 未声明 */
    val catchupDays: Int = 0,
    /** 回看 URL 模板（catchup-source），含 {utc}/{lutc} 等占位符 */
    val catchupSource: String? = null,
    /** 回看类型（catchup 属性值，如 default/flussonic/append 等） */
    val catchupType: String? = null
)

/** 一个频道（同名频道的多条线路合并） */
data class Channel(
    val name: String,
    val group: String,
    val logo: String? = null,
    val tvgId: String? = null,
    val lines: MutableList<StreamLine> = mutableListOf()
) {
    val key: String get() = normalizeName(name)
}

data class ParseResult(
    val channels: List<Channel>,
    val skippedScript: Int,
    val skippedOther: Int,
    val epgUrl: String? = null
)

// 规范化正则预编译：normalizeName 在频道/EPG 匹配中高频调用，不再每次编译
private val normalizeRegex = Regex("[\\s\\-_/()（）\\[\\]]")

fun normalizeName(name: String): String {
    val normalized = name.trim().lowercase(Locale.ROOT)
        .replace(normalizeRegex, "")
        .replace("频道", "")
        .replace("hd", "")
        .replace("高清", "")
    // 规范化后为空（如频道名就叫「高清频道」）时用原名，避免多频道共用空 key 被误合并
    return normalized.ifBlank { name.trim().lowercase(Locale.ROOT) }
}

object PlaylistParser {

    private val attrRegex = Regex("""([\w-]+)="([^"]*)"""")
    // udp/rtp 组播播放器不支持，解析时直接跳过（计入 skippedOther），不浪费切线次数
    private val allowedSchemes = setOf("http", "https", "rtsp", "rtmp")

    /**
     * 解析 m3u pipe 头：url|User-Agent=xxx&Referer=yyy（部分源把请求头拼在地址后）。
     * 返回 (纯地址, UA, Referer)；无 pipe 或 pipe 后不是已知头时原样返回。
     * 值可含 = 号，按首个 = 切分；% 编码尝试解码，失败保留原值。
     */
    fun splitPipeHeaders(raw: String): Triple<String, String?, String?> {
        val pipe = raw.indexOf('|')
        if (pipe <= 0) return Triple(raw, null, null)
        val tail = raw.substring(pipe + 1)
        if (!tail.contains('=')) return Triple(raw, null, null)
        var ua: String? = null
        var referer: String? = null
        var recognized = false
        tail.split('&').forEach { part ->
            val kv = part.split('=', limit = 2)
            if (kv.size != 2) return@forEach
            val value = runCatching {
                java.net.URLDecoder.decode(kv[1], "UTF-8")
            }.getOrDefault(kv[1]).takeIf { it.isNotBlank() }
            when (kv[0].trim().lowercase(Locale.ROOT)) {
                "user-agent" -> { ua = value; recognized = true }
                "referer", "referrer" -> { referer = value; recognized = true }
            }
        }
        // pipe 后全是未知参数时不当请求头，避免截断合法地址
        return if (recognized) Triple(raw.substring(0, pipe), ua, referer)
        else Triple(raw, null, null)
    }

    fun parse(text: String, sourceName: String = ""): ParseResult {
        val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return if (trimmed.startsWith("#EXTM3U") || trimmed.contains("#EXTINF")) {
            parseM3u(text, sourceName)
        } else {
            parseTxt(text, sourceName)
        }
    }

    fun parseM3u(text: String, sourceName: String = ""): ParseResult {
        val raw = mutableListOf<Channel>()
        var skippedScript = 0
        var skippedOther = 0
        var epgUrl: String? = null

        var pendingName: String? = null
        var pendingGroup = "未分组"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null
        var pendingUa: String? = null
        var pendingReferer: String? = null
        // 回看属性：#EXTM3U 头可声明全局值，频道级优先、全局兜底
        var globalCatchupType: String? = null
        var globalCatchupSource: String? = null
        var globalCatchupDays: Int? = null
        var pendingCatchupType: String? = null
        var pendingCatchupSource: String? = null
        var pendingCatchupDays: Int? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U") -> {
                    val attrs = parseAttrs(line)
                    epgUrl = attrs["x-tvg-url"] ?: attrs["url-tvg"] ?: epgUrl
                    globalCatchupType = catchupTypeOf(attrs) ?: globalCatchupType
                    globalCatchupSource = attrs["catchup-source"]?.takeIf { it.isNotBlank() }
                        ?: globalCatchupSource
                    globalCatchupDays = catchupDaysOf(attrs) ?: globalCatchupDays
                }
                line.startsWith("#EXTINF") -> {
                    val attrs = parseAttrs(line)
                    // 频道名在属性区之后：属性值可含逗号，取最后一个 '",' 后的逗号；
                    // 无属性时取第一个逗号后（频道名本身可含逗号）
                    val attrEnd = line.lastIndexOf("\",")
                    val comma = if (attrEnd >= 0) attrEnd + 1 else line.indexOf(',')
                    pendingName = if (comma >= 0) line.substring(comma + 1).trim() else null
                    if (pendingName.isNullOrEmpty()) {
                        pendingName = attrs["tvg-name"] ?: "未知频道"
                    }
                    pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: "未分组"
                    pendingLogo = attrs["tvg-logo"]
                    pendingTvgId = attrs["tvg-id"] ?: attrs["tvg-name"]
                    pendingUa = attrs["http-user-agent"]
                    pendingReferer = attrs["http-referrer"] ?: attrs["http-referer"]
                    pendingCatchupType = catchupTypeOf(attrs)
                    pendingCatchupSource = attrs["catchup-source"]?.takeIf { it.isNotBlank() }
                    pendingCatchupDays = catchupDaysOf(attrs)
                }
                line.startsWith("#EXTVLCOPT:") -> {
                    val opt = line.removePrefix("#EXTVLCOPT:")
                    when {
                        opt.startsWith("http-user-agent=") ->
                            pendingUa = opt.removePrefix("http-user-agent=").trim()
                        opt.startsWith("http-referrer=") ->
                            pendingReferer = opt.removePrefix("http-referrer=").trim()
                        opt.startsWith("http-referer=") ->
                            pendingReferer = opt.removePrefix("http-referer=").trim()
                    }
                }
                line.startsWith("#EXTHTTP:") -> {
                    // 形如 #EXTHTTP:{"User-Agent":"...","Referer":"..."}
                    runCatching {
                        val json = JSONObject(line.removePrefix("#EXTHTTP:"))
                        if (pendingUa == null) pendingUa = json.optString("User-Agent").ifBlank { null }
                        if (pendingReferer == null) pendingReferer =
                            json.optString("Referer").ifBlank { null }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    // pipe 头先剥离：纯地址播放，UA/Referer 存频道级头（EXTINF 声明优先）
                    val (url, pipeUa, pipeReferer) = splitPipeHeaders(line)
                    val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT)
                    when {
                        scheme == "javascript" -> skippedScript++
                        scheme !in allowedSchemes -> skippedOther++
                        pendingName == null -> skippedOther++
                        else -> {
                            val ch = Channel(
                                name = pendingName!!,
                                group = pendingGroup,
                                logo = pendingLogo,
                                tvgId = pendingTvgId
                            )
                            ch.lines += StreamLine(
                                url, pendingUa ?: pipeUa, pendingReferer ?: pipeReferer, sourceName,
                                catchupDays = pendingCatchupDays ?: globalCatchupDays ?: 0,
                                catchupSource = pendingCatchupSource ?: globalCatchupSource,
                                catchupType = pendingCatchupType ?: globalCatchupType
                            )
                            raw += ch
                        }
                    }
                    pendingName = null
                    pendingUa = null
                    pendingReferer = null
                    pendingLogo = null
                    pendingTvgId = null
                    pendingGroup = "未分组"
                    pendingCatchupType = null
                    pendingCatchupSource = null
                    pendingCatchupDays = null
                }
            }
        }
        return ParseResult(merge(raw), skippedScript, skippedOther, epgUrl)
    }

    /** catchup 类型值：catchup 属性（个别源写 catchup-type）；纯数字值视为天数而非类型 */
    private fun catchupTypeOf(attrs: Map<String, String>): String? {
        val value = (attrs["catchup"] ?: attrs["catchup-type"])?.trim()
            ?.takeIf { it.isNotBlank() } ?: return null
        return value.takeUnless { it.all { c -> c.isDigit() } }
    }

    /**
     * 回看天数：catchup-days / tvg-rec / timeshift 任一声明，取其中的数字天数；
     * catchup 属性为纯数字时同样按天数处理。未声明返回 null（与显式 0 区分，便于全局兜底）。
     */
    private fun catchupDaysOf(attrs: Map<String, String>): Int? {
        for (key in listOf("catchup-days", "tvg-rec", "timeshift", "catchup")) {
            val value = attrs[key]?.trim()?.takeIf { it.isNotBlank() } ?: continue
            if (key == "catchup" && !value.all { it.isDigit() }) continue
            Regex("""\d+""").find(value)?.value?.toIntOrNull()?.let { return it }
        }
        return null
    }

    fun parseTxt(text: String, sourceName: String = ""): ParseResult {
        val raw = mutableListOf<Channel>()
        var skippedScript = 0
        var skippedOther = 0
        var group = "未分组"
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.contains(",#genre#")) {
                group = line.substringBefore(",#genre#").trim().ifBlank { "未分组" }
                continue
            }
            val idx = line.indexOf(',')
            if (idx <= 0) {
                skippedOther++
                continue
            }
            val name = line.substring(0, idx).trim()
            // txt 格式里同一频道可能用 # 分隔多条线路
            val urls = line.substring(idx + 1).split('#').map { it.trim() }.filter { it.isNotEmpty() }
            if (name.isEmpty() || urls.isEmpty()) {
                skippedOther++
                continue
            }
            val ch = Channel(name = name, group = group)
            for (rawUrl in urls) {
                val (url, pipeUa, pipeReferer) = splitPipeHeaders(rawUrl)
                val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT)
                when {
                    scheme == "javascript" -> skippedScript++
                    scheme !in allowedSchemes -> skippedOther++
                    else -> ch.lines += StreamLine(
                        url, pipeUa, pipeReferer, sourceName = sourceName
                    )
                }
            }
            if (ch.lines.isNotEmpty()) raw += ch
        }
        return ParseResult(merge(raw), skippedScript, skippedOther)
    }

    private fun parseAttrs(line: String): Map<String, String> =
        attrRegex.findAll(line).associate { it.groupValues[1].lowercase(Locale.ROOT) to it.groupValues[2] }

    /** 同名频道合并线路；保留先出现的分组/台标 */
    fun merge(channels: List<Channel>): List<Channel> {
        val map = LinkedHashMap<String, Channel>()
        for (ch in channels) {
            val existing = map[ch.key]
            if (existing == null) {
                map[ch.key] = ch
            } else {
                val known = existing.lines.map { it.url }.toSet()
                existing.lines += ch.lines.filter { it.url !in known }
            }
        }
        return map.values.toList()
    }
}

/** EPG 节目 */
data class Programme(val title: String, val startMs: Long, val stopMs: Long)

class EpgData(
    private val byChannelId: Map<String, List<Programme>>,
    private val idToNames: Map<String, List<String>>
) {
    // 预建 normalizedName -> 节目单索引：findList 不再每次全遍历+逐个 normalize（大 EPG 卡顿）
    private val byNormalizedName: Map<String, List<Programme>> = run {
        val map = LinkedHashMap<String, List<Programme>>()
        for ((id, names) in idToNames) {
            val list = byChannelId[id] ?: continue
            // 先到者优先，与旧全遍历顺序一致（不用 putIfAbsent，minSdk 23 无此 API）
            val idKey = normalizeName(id)
            if (idKey !in map) map[idKey] = list
            names.forEach {
                val key = normalizeName(it)
                if (key !in map) map[key] = list
            }
        }
        map
    }

    fun nowNext(channel: Channel, nowMs: Long = System.currentTimeMillis()): Pair<Programme?, Programme?> {
        val list = findList(channel) ?: return null to null
        var current: Programme? = null
        var next: Programme? = null
        for (p in list) {
            if (nowMs in p.startMs until p.stopMs) current = p
            if (p.startMs > nowMs && (next == null || p.startMs < next.startMs)) next = p
        }
        return current to next
    }

    /** 该频道全部节目（按开始时间排序），无数据返回空表 */
    fun programmesFor(channel: Channel): List<Programme> =
        findList(channel)?.sortedBy { it.startMs } ?: emptyList()

    /** 当天节目单（从今天 00:00 到明天 00:00），无数据返回空表 */
    fun daySchedule(channel: Channel, nowMs: Long = System.currentTimeMillis()): List<Programme> =
        schedule(channel, 0, nowMs)

    /** 指定日期节目单：dayOffset 0=今天、-1=昨天、1=明天，以此类推 */
    fun schedule(
        channel: Channel,
        dayOffset: Int,
        nowMs: Long = System.currentTimeMillis()
    ): List<Programme> {
        val list = findList(channel) ?: return emptyList()
        val (dayStart, dayEnd) = dayRange(dayOffset, nowMs)
        return list.filter { it.stopMs > dayStart && it.startMs < dayEnd }
            .sortedBy { it.startMs }
    }

    /** 该日（dayOffset 相对今天）是否有任一频道的节目数据 */
    fun hasDataOn(dayOffset: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        val (dayStart, dayEnd) = dayRange(dayOffset, nowMs)
        return byChannelId.values.any { list ->
            list.any { it.stopMs > dayStart && it.startMs < dayEnd }
        }
    }

    /**
     * -1..7 内有节目数据的日期偏移（升序）；始终包含 0（今天），
     * 完全无数据时返回 listOf(0)，UI 可直接据此生成日期标签。
     */
    fun availableDayOffsets(nowMs: Long = System.currentTimeMillis()): List<Int> {
        val offsets = (-1..7).filter { hasDataOn(it, nowMs) }
        return (listOf(0) + offsets).distinct().sorted()
    }

    private fun dayRange(dayOffset: Int, nowMs: Long): Pair<Long, Long> {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = nowMs
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        cal.add(java.util.Calendar.DAY_OF_YEAR, dayOffset)
        val dayStart = cal.timeInMillis
        // 用日历推进一天，夏令时切换日也不会错位
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        return dayStart to cal.timeInMillis
    }

    private fun findList(channel: Channel): List<Programme>? {
        channel.tvgId?.let { id ->
            byChannelId[id]?.let { return it }
            // tvg-id 本身已入 normalized 索引：大小写/符号差异也能直查
            byNormalizedName[normalizeName(id)]?.let { return it }
        }
        byChannelId[channel.name]?.let { return it }
        return byNormalizedName[normalizeName(channel.name)]
    }
}

object EpgParser {
    private val formats = listOf(
        "yyyyMMddHHmmss Z", "yyyyMMddHHmmss", "yyyyMMddHHmm Z", "yyyyMMddHHmm"
    )

    private fun parseTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        for (f in formats) {
            runCatching {
                val sdf = SimpleDateFormat(f, Locale.ROOT)
                sdf.isLenient = false
                return sdf.parse(value.trim())?.time
            }
        }
        return null
    }

    fun parse(input: InputStream): EpgData {
        val byId = mutableMapOf<String, MutableList<Programme>>()
        val idToNames = mutableMapOf<String, MutableList<String>>()
        val parser = Xml.newPullParser()
        // CDATA 段按普通文本交付（标题常包 CDATA）；不支持该特性的解析器忽略即可
        runCatching {
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        }
        parser.setInput(input, null)
        var event = parser.eventType
        var currentChannelId: String? = null
        var progChannel: String? = null
        var progStart: Long? = null
        var progStop: Long? = null
        var progTitle: String? = null
        var inTitle = false
        var inDisplayName = false
        while (event != XmlPullParser.END_DOCUMENT) {
          // 单条节目/频道异常只跳过该条，不让整份 EPG 解析失败
          try {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "channel" -> currentChannelId = parser.getAttributeValue(null, "id")
                    "display-name" -> inDisplayName = true
                    "programme" -> {
                        progChannel = parser.getAttributeValue(null, "channel")
                        progStart = parseTime(parser.getAttributeValue(null, "start"))
                        progStop = parseTime(parser.getAttributeValue(null, "stop"))
                        progTitle = null
                    }
                    "title" -> inTitle = true
                }
                // CDATA 与普通文本同等处理（部分解析器单独报 CDSECT 事件）
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        // 标题可能被拆成文本+CDATA 多段，拼接而非覆盖
                        if (inTitle) progTitle = (progTitle ?: "") + text
                        if (inDisplayName && currentChannelId != null) {
                            idToNames.getOrPut(currentChannelId!!) { mutableListOf() } += text
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (parser.name) {
                    "display-name" -> inDisplayName = false
                    "title" -> inTitle = false
                    "channel" -> currentChannelId = null
                    "programme" -> {
                        val ch = progChannel
                        val start = progStart
                        if (ch != null && start != null && !progTitle.isNullOrBlank()) {
                            val stop = progStop ?: (start + 2 * 3600_000L)
                            byId.getOrPut(ch) { mutableListOf() } +=
                                Programme(progTitle!!, start, stop)
                        }
                        progChannel = null; progStart = null; progStop = null; progTitle = null
                    }
                }
            }
          } catch (_: Exception) {
            // 跳过异常条目，继续解析后续节目
            inTitle = false; inDisplayName = false
          }
            event = try { parser.next() } catch (_: Exception) {
                // 解析器本身损坏则停在已解析部分，不整份丢弃
                XmlPullParser.END_DOCUMENT
            }
        }
        byId.values.forEach { it.sortBy { p -> p.startMs } }
        return EpgData(byId, idToNames)
    }
}

/**
 * 订阅源配置：url 为 M3U/TXT 地址或 local: 本地文件。
 * 旧版本地数据里非 m3u 类型的账号登录订阅已不支持，读取时过滤跳过。
 */
data class SourceConfig(
    val name: String,
    val url: String,
    val enabled: Boolean = true
)


/** 节目预约记录（Store JSON 存储与备份共用） */
data class ReminderRecord(
    val channelKey: String,
    val channelName: String,
    val title: String,
    val startMs: Long
)

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("yunmu", Context.MODE_PRIVATE)
    private val cacheDir = File(context.filesDir, "cache").apply { mkdirs() }

    /** 本次读取时过滤掉的旧版账号登录订阅数量（供 UI 提示改用 m3u 地址） */
    var droppedLegacySources = 0
        private set

    companion object {
        // 公开版不内置任何订阅源与 EPG 地址：首次打开为空，
        // 由用户在设置「订阅源」里自行添加自己的 M3U/TXT 地址。
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        const val LOCAL_PREFIX = "local:"
    }

    fun loadSources(): MutableList<SourceConfig> {
        val raw = prefs.getString("sources", null)
        // 新装默认无订阅源；已保存过的订阅（含旧版本地数据）原样保留
        if (raw == null) return mutableListOf()
        val list = mutableListOf<SourceConfig>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                // 非 m3u 类型为旧版账号登录订阅，已不支持：跳过不加载
                val legacyType = o.optString("type")
                if (legacyType.isBlank() || legacyType == "m3u") {
                    list += SourceConfig(
                        o.optString("name", "订阅源"),
                        o.optString("url"),
                        o.optBoolean("enabled", true)
                    )
                } else {
                    droppedLegacySources++
                }
            }
        }
        return list
    }

    fun saveSources(sources: List<SourceConfig>) {
        val arr = JSONArray()
        sources.forEach {
            arr.put(
                JSONObject().put("name", it.name).put("url", it.url).put("enabled", it.enabled)
            )
        }
        prefs.edit().putString("sources", arr.toString()).apply()
    }

    /** 用户手动填写的 EPG 地址（优先于自动采用；清空则回到自动） */
    var epgUrl: String
        get() = prefs.getString("epg_url", "") ?: ""
        set(v) = prefs.edit().putString("epg_url", v).apply()

    /** 是否自动采用订阅 m3u 头 x-tvg-url/url-tvg 的 EPG 地址（默认开） */
    var epgAutoEnabled: Boolean
        get() = prefs.getBoolean("epg_auto_enabled", true)
        set(v) = prefs.edit().putBoolean("epg_auto_enabled", v).apply()

    /** 最近一次从订阅自动采用的 EPG 地址及其来源订阅名（设置里可见） */
    var epgAutoUrl: String
        get() = prefs.getString("epg_auto_url", "") ?: ""
        set(v) = prefs.edit().putString("epg_auto_url", v).apply()

    var epgAutoSource: String
        get() = prefs.getString("epg_auto_source", "") ?: ""
        set(v) = prefs.edit().putString("epg_auto_source", v).apply()

    /** EPG 原文缓存（按地址分文件）：打开先用缓存，后台更新，断网也能看节目单 */
    fun readEpgCache(url: String): String? = readCache("epg:$url")

    fun writeEpgCache(url: String, text: String) = writeCache("epg:$url", text)

    var globalUserAgent: String
        get() = prefs.getString("global_ua", DEFAULT_UA) ?: DEFAULT_UA
        set(v) = prefs.edit().putString("global_ua", v).apply()

    var globalReferer: String
        get() = prefs.getString("global_referer", "") ?: ""
        set(v) = prefs.edit().putString("global_referer", v).apply()

    var lastChannelKey: String?
        get() = prefs.getString("last_channel", null)
        set(v) = prefs.edit().putString("last_channel", v).apply()

    /** TV：启动直达上次频道（默认开；手机版无此设置项，行为不变） */
    var startLastChannel: Boolean
        get() = prefs.getBoolean("start_last_channel", true)
        set(v) = prefs.edit().putBoolean("start_last_channel", v).apply()

    /** TV：画面比例（AspectRatioFrameLayout resizeMode 值，默认适应） */
    var tvAspectMode: Int
        get() = prefs.getInt("tv_aspect_mode", 0)
        set(v) = prefs.edit().putInt("tv_aspect_mode", v).apply()

    /** TV：频道面板自动关闭秒数（0 = 不自动关闭，默认 15） */
    var tvPanelTimeoutSec: Int
        get() = prefs.getInt("tv_panel_timeout_sec", 15)
        set(v) = prefs.edit().putInt("tv_panel_timeout_sec", v).apply()

    /** 自动切换线路（卡顿/超时自动换线，默认开） */
    var autoSwitchLine: Boolean
        get() = prefs.getBoolean("auto_switch_line", true)
        set(v) = prefs.edit().putBoolean("auto_switch_line", v).apply()

    /** 解码方式：false=硬件优先（默认），true=兼容优先（优先系统软件解码器） */
    var preferSoftwareDecoder: Boolean
        get() = prefs.getBoolean("prefer_software_decoder", false)
        set(v) = prefs.edit().putBoolean("prefer_software_decoder", v).apply()

    /**
     * 节目预约：JSON 数组存 programme_reminders_json（标题/频道名含 tab 也不错位）；
     * 读取兼容旧版 programme_reminders 的 tab 分隔 StringSet，下次保存自动迁移并清旧键。
     */
    fun loadReminders(): List<ReminderRecord> {
        prefs.getString("programme_reminders_json", null)?.let { json ->
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    ReminderRecord(
                        channelKey = o.optString("channelKey"),
                        channelName = o.optString("channelName"),
                        title = o.optString("title"),
                        startMs = o.optLong("startMs")
                    ).takeIf { it.channelKey.isNotBlank() && it.startMs > 0 }
                }
            }.getOrDefault(emptyList())
        }
        // 旧格式：channelKey\tchannelName\ttitle\tstartMs（标题含 tab 时中间段拼回）
        return prefs.getStringSet("programme_reminders", emptySet())
            ?.mapNotNull { line ->
                val parts = line.split("\t")
                if (parts.size < 4) null else ReminderRecord(
                    channelKey = parts[0],
                    channelName = parts[1],
                    title = parts.subList(2, parts.lastIndex).joinToString("\t"),
                    startMs = parts.last().toLongOrNull() ?: return@mapNotNull null
                )
            } ?: emptyList()
    }

    fun saveReminders(records: List<ReminderRecord>) {
        val arr = JSONArray()
        records.forEach { r ->
            arr.put(
                JSONObject()
                    .put("channelKey", r.channelKey)
                    .put("channelName", r.channelName)
                    .put("title", r.title)
                    .put("startMs", r.startMs)
            )
        }
        prefs.edit()
            .putString("programme_reminders_json", arr.toString())
            .remove("programme_reminders")
            .apply()
    }

    /** 每频道记住的好线路：频道 key -> 线路 URL（存 URL 不存序号，订阅更新后顺序变化也不错位） */
    fun preferredLineUrl(channelKey: String): String? {
        val raw = prefs.getString("preferred_lines", null) ?: return null
        return runCatching { JSONObject(raw).optString(channelKey).takeIf { it.isNotBlank() } }
            .getOrNull()
    }

    fun savePreferredLine(channelKey: String, url: String) {
        val obj = runCatching {
            JSONObject(prefs.getString("preferred_lines", null) ?: "{}")
        }.getOrDefault(JSONObject())
        obj.put(channelKey, url)
        prefs.edit().putString("preferred_lines", obj.toString()).apply()
    }

    fun loadPreferredLines(): Map<String, String> {
        val raw = prefs.getString("preferred_lines", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optString(it) }
                .filterValues { it.isNotBlank() }
        }.getOrDefault(emptyMap())
    }

    fun savePreferredLines(map: Map<String, String>) {
        prefs.edit().putString("preferred_lines", JSONObject(map).toString()).apply()
    }

    /** 每频道记住的音轨/字幕选择：频道 key -> "音轨标识\t字幕标识"（标识为语言+标签） */
    fun trackPref(channelKey: String): Pair<String?, String?> {
        val raw = prefs.getString("track_prefs", null) ?: return null to null
        val value = runCatching { JSONObject(raw).optString(channelKey) }.getOrDefault("")
        if (value.isBlank()) return null to null
        val parts = value.split("\t", limit = 2)
        return parts.getOrNull(0)?.takeIf { it.isNotBlank() } to
            parts.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    fun saveTrackPref(channelKey: String, audioId: String?, subtitleId: String?) {
        val obj = runCatching {
            JSONObject(prefs.getString("track_prefs", null) ?: "{}")
        }.getOrDefault(JSONObject())
        obj.put(channelKey, "${audioId.orEmpty()}\t${subtitleId.orEmpty()}")
        prefs.edit().putString("track_prefs", obj.toString()).apply()
    }

    fun loadTrackPrefs(): Map<String, String> {
        val raw = prefs.getString("track_prefs", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optString(it) }
        }.getOrDefault(emptyMap())
    }

    fun saveTrackPrefs(map: Map<String, String>) {
        prefs.edit().putString("track_prefs", JSONObject(map).toString()).apply()
    }

    // ---- 本地文件导入的订阅：内容存 filesDir/imports，url 形如 local:<文件名> ----
    private val importsDir = File(context.filesDir, "imports").apply { mkdirs() }

    fun isLocalSource(url: String): Boolean = url.startsWith(LOCAL_PREFIX)

    fun importLocalSource(name: String, content: String): SourceConfig {
        val fileName = "import_${System.currentTimeMillis()}_${java.util.UUID.randomUUID()}.m3u"
        File(importsDir, fileName).writeText(content, Charsets.UTF_8)
        return SourceConfig(name.ifBlank { "本地文件" }, LOCAL_PREFIX + fileName)
    }

    fun readLocalSource(url: String): String? {
        if (!isLocalSource(url)) return null
        val file = File(importsDir, url.removePrefix(LOCAL_PREFIX))
        // 防目录穿越：只允许 imports 目录内的普通文件
        if (file.canonicalFile.parentFile != importsDir.canonicalFile) return null
        return file.takeIf { it.exists() && it.length() > 0 }?.readText(Charsets.UTF_8)
    }

    fun deleteLocalSourceFile(url: String) {
        if (!isLocalSource(url)) return
        val file = File(importsDir, url.removePrefix(LOCAL_PREFIX))
        if (file.canonicalFile.parentFile == importsDir.canonicalFile) {
            runCatching { file.delete() }
        }
    }

    /** 隐藏频道（频道 key 集合） */
    fun loadHiddenChannels(): MutableSet<String> = loadStringSet("hidden_channels")

    fun saveHiddenChannels(value: Set<String>) = saveStringSet("hidden_channels", value)

    /** 收藏顺序（频道 key 数组，靠前者排在收藏列表前面） */
    fun loadFavoriteOrder(): MutableList<String> {
        val raw = prefs.getString("favorite_order", null) ?: return mutableListOf()
        val list = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { list += it }
            }
        }
        return list
    }

    fun saveFavoriteOrder(order: List<String>) {
        prefs.edit().putString("favorite_order", JSONArray(order).toString()).apply()
    }

    /** 频道排序模式：0 默认（订阅顺序）/ 1 名称 / 2 收藏优先 */
    var channelSortMode: Int
        get() = prefs.getInt("channel_sort_mode", 0)
        set(v) = prefs.edit().putInt("channel_sort_mode", v).apply()

    // ---- 家长锁：PIN 只存加盐哈希（pin_salt/pin_hash），不存明文；hash 为空 = 未设置 ----
    var pinSalt: String
        get() = prefs.getString("pin_salt", "") ?: ""
        set(v) = prefs.edit().putString("pin_salt", v).apply()

    var pinHash: String
        get() = prefs.getString("pin_hash", "") ?: ""
        set(v) = prefs.edit().putString("pin_hash", v).apply()

    /** salt+hash 同一次 apply 原子写入，避免进程被杀时只落一半导致 PIN 永远验不过 */
    fun savePin(salt: String, hash: String) {
        prefs.edit().putString("pin_salt", salt).putString("pin_hash", hash).apply()
    }

    /** 清除 PIN 同样原子写入 */
    fun clearPin() {
        prefs.edit().putString("pin_salt", "").putString("pin_hash", "").apply()
    }

    /** PIN 连续输错次数与锁定截止时间（错 5 次锁 60 秒，防暴力尝试） */
    var pinFailCount: Int
        get() = prefs.getInt("pin_fail_count", 0)
        set(v) = prefs.edit().putInt("pin_fail_count", v).apply()

    var pinLockUntilMs: Long
        get() = prefs.getLong("pin_lock_until_ms", 0L)
        set(v) = prefs.edit().putLong("pin_lock_until_ms", v).apply()

    /** 进入设置页是否需要 PIN（默认关；仅在已设置 PIN 时生效） */
    var lockSettings: Boolean
        get() = prefs.getBoolean("lock_settings", false)
        set(v) = prefs.edit().putBoolean("lock_settings", v).apply()

    /** 被锁定的分组名集合 */
    fun loadLockedGroups(): MutableSet<String> = loadStringSet("locked_groups")

    fun saveLockedGroups(value: Set<String>) = saveStringSet("locked_groups", value)

    /** 被锁定的频道（频道 key 集合） */
    fun loadLockedChannels(): MutableSet<String> = loadStringSet("locked_channels")

    fun saveLockedChannels(value: Set<String>) = saveStringSet("locked_channels", value)

    /** 启动时自动检查更新（默认关） */
    var autoCheckUpdate: Boolean
        get() = prefs.getBoolean("auto_check_update", false)
        set(v) = prefs.edit().putBoolean("auto_check_update", v).apply()

    fun loadStringSet(key: String): MutableSet<String> =
        (prefs.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()

    fun saveStringSet(key: String, value: Set<String>) {
        prefs.edit().putStringSet(key, value).apply()
    }

    fun loadRecent(): MutableList<String> {
        val raw = prefs.getString("recent", null) ?: return mutableListOf()
        val list = mutableListOf<String>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) list += arr.getString(i)
        }
        return list
    }

    fun saveRecent(recent: List<String>) {
        prefs.edit().putString("recent", JSONArray(recent).toString()).apply()
    }

    fun cacheFile(url: String): File =
        File(cacheDir, url.hashCode().toUInt().toString(16) + ".cache")

    fun readCache(url: String): String? =
        cacheFile(url).takeIf { it.exists() && it.length() > 0 }?.readText(Charsets.UTF_8)

    fun writeCache(url: String, text: String) {
        // 原子写：先写临时文件再 rename，进程被杀/断电不留半截缓存
        runCatching {
            val target = cacheFile(url)
            val tmp = File(cacheDir, target.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                // 个别文件系统 rename 覆盖失败时退回直写
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

/**
 * GitHub raw 地址镜像兜底（v0.5.4 真机反馈：best-fan / akiralereal 两源在电视上失败，
 * 共同点是都托管在 raw.githubusercontent.com，国内家庭网络常被墙或极慢；
 * 主力 vbskycn 在自有域名则正常）。把 raw 地址等价换成 jsDelivr CDN 地址：
 * raw.githubusercontent.com/{owner}/{repo}/{ref}/{path}
 *   -> cdn.jsdelivr.net/gh/{owner}/{repo}@{ref}/{path}（另备 fastly 节点）
 * github.com/{owner}/{repo}/raw|blob/{ref}/{path} 同样转换。
 * 纯函数，可单测；非 GitHub 地址原样返回单候选。
 */
object MirrorUrls {
    fun candidates(url: String): List<String> {
        val trimmed = url.trim()
        val parsed = runCatching { URL(trimmed) }.getOrNull() ?: return listOf(trimmed)
        // 地址带 query（可能含 token/签名）时不走 jsDelivr 镜像，
        // 避免把凭证泄露给第三方 CDN，只直连原地址
        if (!parsed.query.isNullOrBlank()) return listOf(trimmed)
        val host = parsed.host.lowercase(Locale.ROOT)
        val segments = parsed.path.split('/').filter { it.isNotEmpty() }
        val query = parsed.query?.let { "?$it" } ?: ""
        val owner: String
        val repo: String
        val ref: String
        val path: String
        when (host) {
            "raw.githubusercontent.com" -> {
                if (segments.size < 4) return listOf(trimmed)
                owner = segments[0]; repo = segments[1]; ref = segments[2]
                path = segments.drop(3).joinToString("/")
            }
            "github.com", "www.github.com" -> {
                if (segments.size < 5 || segments[2] !in setOf("raw", "blob")) {
                    return listOf(trimmed)
                }
                owner = segments[0]; repo = segments[1]; ref = segments[3]
                path = segments.drop(4).joinToString("/")
            }
            else -> return listOf(trimmed)
        }
        if (path.isBlank()) return listOf(trimmed)
        return listOf(
            trimmed,
            "https://cdn.jsdelivr.net/gh/$owner/$repo@$ref/$path$query",
            "https://fastly.jsdelivr.net/gh/$owner/$repo@$ref/$path$query"
        ).distinct()
    }
}

/** 拉取失败的具体原因文案（界面状态与报错日志共用，不再只报「失败」） */
object FetchErrors {
    fun describe(e: Throwable): String = when (e) {
        is SocketTimeoutException -> "连接超时（网络太慢或地址被墙）"
        is UnknownHostException -> "DNS 解析失败（域名无法解析，检查网络/DNS）"
        is ConnectException -> "连接被拒绝（服务器不可达）"
        is SSLException -> "SSL 证书/加密连接错误"
        else -> e.message?.takeIf { it.isNotBlank() }
            ?: e.javaClass.simpleName
    }
}

object Fetcher {
    // 单次尝试超时：有镜像时原地址不必久等，失败尽快切镜像；
    // 无镜像时对超时/IO 错误重试一次。总时长有界，不会无限挂起。
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000
    // 整体总时限：镜像逐个试+重定向+慢读也不能无限拖（单次超时只是分段上限）
    private const val TOTAL_DEADLINE_MS = 30_000L

    fun fetchText(
        url: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap()
    ): String = fetchWithFallback(url, userAgent, headers)

    /** 带自定义请求头的拉取（如更新检查的 Accept: application/vnd.github+json） */
    fun fetchTextWithHeaders(
        url: String,
        userAgent: String,
        headers: Map<String, String>
    ): String = fetchText(url, userAgent, headers)

    /** 拉取 EPG 原文（解压后文本），供解析与本地缓存共用；同样走镜像兜底 */
    fun fetchEpgText(url: String, userAgent: String): String =
        fetchWithFallback(url, userAgent, emptyMap())

    private fun fetchWithFallback(
        url: String,
        userAgent: String,
        headers: Map<String, String>
    ): String {
        val candidates = MirrorUrls.candidates(url)
        val attempts = if (candidates.size > 1) candidates else listOf(url, url)
        var lastError: Exception? = null
        val triedHosts = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + TOTAL_DEADLINE_MS
        for ((index, candidate) in attempts.withIndex()) {
            if (System.currentTimeMillis() >= deadline) {
                lastError = SocketTimeoutException("拉取超过总时限")
                break
            }
            val host = runCatching { URL(candidate).host }.getOrDefault(candidate)
            if (host !in triedHosts) triedHosts += host
            try {
                return fetchOnce(candidate, userAgent, headers, deadline)
            } catch (e: HttpStatusException) {
                // HTTP 状态错误：镜像可能仍有缓存，继续试下一个；无镜像不重试 4xx/5xx
                lastError = e
                if (candidates.size == 1) break
            } catch (e: Exception) {
                lastError = e
                // 无镜像且是确定性错误（地址格式等）不重试
                if (candidates.size == 1 && e !is java.io.IOException) break
                if (index == attempts.lastIndex) break
            }
        }
        val reason = lastError?.let { FetchErrors.describe(it) } ?: "未知错误"
        val via = if (triedHosts.size > 1 || attempts.size > 1) {
            "（已尝试 ${triedHosts.joinToString("、")}）"
        } else ""
        throw IllegalStateException("$reason$via", lastError)
    }

    private class HttpStatusException(code: Int) :
        IllegalStateException("HTTP $code（服务器返回错误状态）")

    private fun fetchOnce(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        deadline: Long = Long.MAX_VALUE
    ): String {
        fun checkDeadline() {
            if (System.currentTimeMillis() >= deadline) {
                throw SocketTimeoutException("拉取超过总时限")
            }
        }
        // 手动跟随重定向（最多 5 次）：HttpURLConnection 不跟 http↔https 跨协议跳转
        var current = url
        var currentHeaders = headers
        var conn = open(current, userAgent, currentHeaders)
        var redirects = 0
        while (true) {
            checkDeadline()
            val code = conn.responseCode
            if (code in 301..308 && code != 304) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || ++redirects > 5) {
                    throw HttpStatusException(code)
                }
                val next = URL(URL(current), location)
                // 跨 host 跳转只保留 UA，不把 Referer 等自定义头带给第三方
                if (!next.host.equals(URL(current).host, ignoreCase = true)) {
                    currentHeaders = emptyMap()
                }
                current = next.toString()
                conn = open(current, userAgent, currentHeaders)
                continue
            }
            break
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpStatusException(code)
            val stream = maybeGzip(conn.inputStream, conn.contentEncoding, current)
            // 限长读取：误填大文件/直播流地址时不 OOM（订阅/EPG 上限 30MB）
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                checkDeadline()
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > 30 * 1024 * 1024) {
                    throw IllegalStateException("内容过大（超过 30MB），请检查地址是否正确")
                }
                out.write(buf, 0, n)
            }
            return out.toString("UTF-8")
        } finally {
            conn.disconnect()
        }
    }

    fun parseEpgText(text: String): EpgData =
        EpgParser.parse(text.byteInputStream(Charsets.UTF_8))

    private fun open(
        url: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = false // 重定向在 fetchOnce 手动跟随（支持跨协议）
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept-Encoding", "gzip")
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        return conn
    }

    private fun maybeGzip(stream: InputStream, encoding: String?, url: String): InputStream {
        val buffered = stream.buffered()
        buffered.mark(2)
        val b1 = buffered.read()
        val b2 = buffered.read()
        buffered.reset()
        val isGzip = (b1 == 0x1f && b2 == 0x8b) ||
            encoding?.contains("gzip", true) == true ||
            url.endsWith(".gz", true)
        return if (isGzip) GZIPInputStream(buffered) else buffered
    }
}
