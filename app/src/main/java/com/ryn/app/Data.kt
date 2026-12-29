package com.ryn.app

import android.content.Context
import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.IDN
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 一条播放线路 */
data class StreamLine(
    val url: String,
    val userAgent: String? = null,
    val referer: String? = null,
    val sourceName: String = "",
    /** 分辨率（0 = 未知，其余为垂直像素如 720/1080/2160）：取自 tvg-name/频道名里的
     * [1080]、(720p)、4K 等标记；同名频道合并后靠它区分线路、优选高分辨率 */
    val resolution: Int = 0,
    /** 回看（catchup）可回看天数，0 = 未声明 */
    val catchupDays: Int = 0,
    /** 回看 URL 模板（catchup-source），含 {utc}/{lutc} 等占位符 */
    val catchupSource: String? = null,
    /** 回看类型（catchup 属性值，如 default/flussonic/append 等） */
    val catchupType: String? = null,
    /** 通用请求头（pipe 头 / #EXTHTTP / http-* 属性里的 Cookie、Origin 等），键为规范化头名 */
    val headers: Map<String, String> = emptyMap()
) {
    /**
     * 组装实际请求头：线路自带头优先；全局 Referer 只在与播放地址同站时才带，
     * 避免把用户填的全局 Referer 泄露给无关的第三方流服务器（跨域限制）。
     * 线路自带 Referer 是订阅作者为该线路显式声明的，跨域也保留（但只留 origin，见 UrlSafety）。
     */
    fun requestHeaders(globalReferer: String? = null): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        headers.forEach { (k, v) -> if (v.isNotBlank()) out[k] = v }
        userAgent?.takeIf { it.isNotBlank() }?.let { out["User-Agent"] = it }
        val ownReferer = referer?.takeIf { it.isNotBlank() }
            ?: out.entries.firstOrNull { it.key.equals("Referer", true) }?.value
        if (ownReferer != null) {
            out["Referer"] = UrlSafety.sanitizeRefererForTarget(ownReferer, url)
        } else {
            globalReferer?.takeIf { it.isNotBlank() }
                ?.takeIf { UrlSafety.isSameSite(it, url) }
                ?.let { out["Referer"] = it }
        }
        return out
    }
}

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
    val epgUrl: String? = null,
    /** 自动 EPG 全部候选地址（x-tvg-url 可逗号/分号分隔多个，已过滤私有地址）；epgUrl 为首个 */
    val epgUrls: List<String> = emptyList(),
    /** 跳过的 rtmps:// 线路数：播放器无 rtmps 支持，解析层直接跳过并计数明示，
     * 不静默降级成 rtmp（rtmps 降级会把加密流当明文发，既连不上也泄漏意图） */
    val skippedRtmps: Int = 0
)

/**
 * URL 安全校验：自动采用的 EPG 地址与台标来自订阅文件（不可信输入），
 * 拒绝指向私有/保留地址的 http(s) 地址，防订阅把电视当跳板扫内网（SSRF）。
 * 只校验字面主机名/IP，不做 DNS 解析（解析有 TOCTOU 且会拖慢解析）；
 * 域名解析到内网的 rebinding 无法在此层完全防住，属已知限制。
 * 用户手动填写的地址不走此校验（家里 NAS 上的 EPG/源是合法用法）。
 */
object UrlSafety {

    /** 是否为可自动采用的公网 http(s) 地址 */
    fun isPublicHttpUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty()
        if (!u.startsWith("http://", true) && !u.startsWith("https://", true)) return false
        val host = runCatching { URL(u).host }.getOrNull()?.lowercase(Locale.ROOT)
            ?.trim('[', ']')?.trimEnd('.') ?: return false
        return host.isNotEmpty() && !isPrivateHost(host)
    }

    /** 主机是否为私有/保留/本地地址（字面判断，不查 DNS） */
    fun isPrivateHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).trim('[', ']').trimEnd('.')
        if (host.isEmpty()) return true
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".lan") ||
            host.endsWith(".internal") || host.endsWith(".home") ||
            host.endsWith(".intranet") || host.endsWith(".corp")
        ) return true
        // 无点主机名（如 nas、router）只可能是内网名
        if (!host.contains('.') && !host.contains(':')) return true
        // IPv6 字面量：先按字面解析判定——展开形写法的映射地址
        // （0:0:0:0:0:ffff:7f00:1）与回环（0:0:0:0:0:0:0:1）不走
        // "::ffff:" 前缀分支，旧代码只认压缩形，会把它们当公网放行；
        // 解析出的地址按字节判定，映射地址按内嵌 IPv4 判定。
        // 含冒号的一定是 IP 字面量，getByName 不查 DNS；解析失败
        // （如带 zone id）再回落前缀判断。
        if (host.contains(':')) {
            runCatching { InetAddress.getByName(host) }.getOrNull()?.let {
                return isPrivateAddress(it)
            }
            return host == "::1" || host == "::" ||
                host.startsWith("fe8") || host.startsWith("fe9") ||
                host.startsWith("fea") || host.startsWith("feb") || // fe80::/10 链路本地
                host.startsWith("fc") || host.startsWith("fd") ||   // fc00::/7 唯一本地
                host.startsWith("ff") ||                            // 组播
                host.startsWith("::ffff:") && isPrivateHost(host.removePrefix("::ffff:"))
        }
        val ip = parseIpv4Loose(host) ?: return false // 普通域名放行
        val (a, b) = ip[0] to ip[1]
        return a == 0 || a == 10 || a == 127 ||                      // 本网/私有/回环
            (a == 172 && b in 16..31) ||                              // 172.16/12 私有
            (a == 192 && b == 168) ||                                 // 192.168/16 私有
            (a == 169 && b == 254) ||                                 // 链路本地
            (a == 100 && b in 64..127) ||                             // CGNAT 共享地址
            (a == 192 && b == 0) || (a == 198 && b == 18) ||          // 保留/基准测试
            a >= 224                                                  // 组播/保留
    }

    /** 主机是否为 IP 字面量（v4 宽松写法或含冒号的 v6），域名返回 false */
    fun isLiteralIp(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).trim('[', ']').trimEnd('.')
        if (host.isEmpty()) return false
        if (host.contains(':')) return true
        return parseIpv4Loose(host) != null
    }

    /**
     * 解析出的地址是否为私有/保留地址（DNS 重绑定校验用）：
     * 回环、链路本地、站点本地、组播、通配地址一律视为私有；
     * IPv4 映射的 IPv6 地址（::ffff:a.b.c.d）按内嵌的 IPv4 判定，
     * 否则映射形式的 127.0.0.1 会漏网。
     */
    fun isPrivateAddress(address: InetAddress): Boolean {
        val bytes = address.address
        // ::ffff:a.b.c.d 映射：取末 4 字节按 IPv4 判定
        if (bytes.size == 16 && bytes.slice(0..9).all { it == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
        ) {
            val v4 = bytes.slice(12..15).map { it.toInt() and 0xFF }
            return isPrivateHost("${v4[0]}.${v4[1]}.${v4[2]}.${v4[3]}")
        }
        // ::a.b.c.d 兼容形（已废弃但解析器仍认）：前 12 字节全零时
        // 末 4 字节就是内嵌 IPv4，同样按 IPv4 判定，否则 ::127.0.0.1 漏网
        if (bytes.size == 16 && bytes.slice(0..11).all { it == 0.toByte() }) {
            val v4 = bytes.slice(12..15).map { it.toInt() and 0xFF }
            return isPrivateHost("${v4[0]}.${v4[1]}.${v4[2]}.${v4[3]}")
        }
        return address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress ||
            address.isAnyLocalAddress
    }

    /**
     * 域名解析结果是否全部为公网地址：任一解析地址私有即返回 false；
     * DNS 解析失败也返回 false（调用方按失败处理，不放行）。
     * 字面 IP 不走 DNS，直接按 isPrivateHost 判定。
     */
    fun resolvedAddressesArePublic(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).trim('[', ']').trimEnd('.')
        if (host.isEmpty()) return false
        if (isLiteralIp(host)) return !isPrivateHost(host)
        val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: return false
        if (addresses.isEmpty()) return false
        return addresses.none { isPrivateAddress(it) }
    }

    /**
     * 宽松解析 IPv4 字面量：点分十进制外，也认单整数、十六进制、八进制写法
     * （2130706433 / 0x7f000001 / 0177.0.0.1 都是 127.0.0.1，浏览器与系统解析器会认）。
     * 不是 IP 字面量返回 null。
     */
    private fun parseIpv4Loose(host: String): IntArray? {
        fun partValue(s: String): Long? = when {
            s.startsWith("0x") -> s.removePrefix("0x").toLongOrNull(16)
            s.length > 1 && s.startsWith("0") && s.all { it in '0'..'7' } -> s.toLongOrNull(8)
            s.isNotEmpty() && s.all { it.isDigit() } -> s.toLongOrNull()
            else -> null
        }
        val parts = host.split('.')
        if (parts.size == 1) {
            val v = partValue(parts[0]) ?: return null
            if (v !in 0..0xFFFFFFFFL) return null
            return intArrayOf(
                (v shr 24).toInt() and 0xFF, (v shr 16).toInt() and 0xFF,
                (v shr 8).toInt() and 0xFF, v.toInt() and 0xFF
            )
        }
        if (parts.size != 4) return null
        val values = parts.map { partValue(it) ?: return null }
        if (values.any { it !in 0..255 }) return null
        return IntArray(4) { values[it].toInt() }
    }

    /**
     * 两地址是否同站（同主机或互为子域，按注册域判断）。
     * 末两段近似法会把 github.io / co.uk 这类公共后缀下的不同站
     * （a.github.io 与 b.github.io）误判为同站，Referer 路径与查询串
     * （可能带 token）就会被带给第三方；此处用公共后缀表精确算注册域。
     */
    private val publicSuffixes = setOf(
        "github.io", "gitlab.io", "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
        "com.au", "net.au", "org.au", "co.jp", "ne.jp", "or.jp",
        "co.kr", "or.kr", "com.br", "com.mx", "com.tr", "co.in",
        "pages.dev", "web.app", "firebaseapp.com", "herokuapp.com",
        "netlify.app", "vercel.app", "onrender.com", "workers.dev"
    )

    fun isSameSite(a: String, b: String): Boolean {
        val ha = runCatching { URL(a.trim()).host }.getOrNull()?.lowercase(Locale.ROOT)
        val hb = runCatching { URL(b.trim()).host }.getOrNull()?.lowercase(Locale.ROOT)
        if (ha.isNullOrBlank() || hb.isNullOrBlank()) return false
        if (ha == hb) return true
        return registrableDomain(ha) == registrableDomain(hb)
    }

    /** 注册域：公共后缀（如 github.io/co.uk）再往上取一段，普通域取末两段 */
    fun registrableDomain(host: String): String {
        val parts = host.lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        val lastTwo = parts.takeLast(2).joinToString(".")
        return if (lastTwo in publicSuffixes) parts.takeLast(3).joinToString(".")
        else lastTwo
    }

    /**
     * Referer 跨域限制（strict-origin-when-cross-origin）：
     * 同站原样保留；跨站只留 scheme://host[:port]/，不把路径与查询串（可能带 token）带给第三方。
     */
    fun sanitizeRefererForTarget(referer: String, targetUrl: String): String {
        val ref = referer.trim()
        if (isSameSite(ref, targetUrl)) return ref
        val parsed = runCatching { URL(ref) }.getOrNull() ?: return ref
        val port = if (parsed.port > 0) ":${parsed.port}" else ""
        return "${parsed.protocol}://${parsed.host}$port/"
    }
}

// 规范化正则预编译：normalizeName 在频道/EPG 匹配中高频调用，不再每次编译
private val normalizeRegex = Regex("[\\s\\-_/()（）\\[\\]]")

/** 从频道名/tvg-name 里提取分辨率：4K 按 2160 计，取最高的数值标记；
 * 无标记返回 0（未知）。只认数字标记，不猜 URL 里的分辨率。 */
fun resolutionOf(vararg texts: String?): Int {
    var best = 0
    for (text in texts) {
        val t = text ?: continue
        if (Regex("4\\s*k", RegexOption.IGNORE_CASE).containsMatchIn(t)) best = maxOf(best, 2160)
        Regex("(2160|1080|720|576|480)\\s*p?", RegexOption.IGNORE_CASE)
            .findAll(t).forEach { best = maxOf(best, it.groupValues[1].toInt()) }
    }
    return best
}

/** 分辨率显示标签：2160 显示 4K，其余显示 720p/1080p，未知为空串 */
fun resolutionLabel(resolution: Int): String = when {
    resolution >= 2160 -> "4K"
    resolution > 0 -> "${resolution}p"
    else -> ""
}

// 分辨率标记只在作为独立标记时才从归一化名里剥离（如 "CCTV-1 (720p)"、"CCTV1[1080]"、
// "湖南卫视 1080p"），让同名不同分辨率归到同一频道；紧贴在名尾的 4K（如 CCTV4K、
// 湖南卫视4K）是频道名本身的一部分，不剥离，避免 CCTV4K 被误并进 CCTV。
private val resolutionTokenRegex =
    Regex("""[\s_\-(\[（【]+(2160|1080|720|576|480)\s*p?[)\]）】]?""", RegexOption.IGNORE_CASE)
private val resolution4kTokenRegex =
    Regex("""[\s_\-(\[（【]+4\s*k[)\]）】]?""", RegexOption.IGNORE_CASE)

fun normalizeName(name: String): String {
    val withoutResolution = name.trim()
        .replace(resolutionTokenRegex, "")
        .replace(resolution4kTokenRegex, "")
    val normalized = withoutResolution.lowercase(Locale.ROOT)
        .replace(normalizeRegex, "")
        .replace("频道", "")
        .replace("hd", "")
        .replace("高清", "")
    // 规范化后为空（如频道名就叫「高清频道」）时用原名，避免多频道共用空 key 被误合并
    return normalized.ifBlank { name.trim().lowercase(Locale.ROOT) }
}

object PlaylistParser {

    // 属性值兼容双引号、单引号与无引号三种写法（部分源用单引号）
    private val attrRegex = Regex("""([\w-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")
    // udp/rtp 组播播放器不支持，解析时直接跳过（计入 skippedOther），不浪费切线次数；
    // rtmps 不在其中：播放器无 rtmps 支持，解析时单独计数 skippedRtmps（见 parseM3u/parseTxt），
    // 不静默降级成 rtmp
    private val allowedSchemes = setOf("http", "https", "rtsp", "rtsps", "rtmp")

    /** pipe 头完整解析结果：纯地址 + 通用请求头表 */
    data class PipeHeaders(val url: String, val headers: Map<String, String>)

    // pipe 头里认的通用请求头（另加任意 X-* 自定义头）
    private val knownPipeHeaders = mapOf(
        "user-agent" to "User-Agent", "referer" to "Referer", "referrer" to "Referer",
        "cookie" to "Cookie", "origin" to "Origin", "authorization" to "Authorization",
        "accept" to "Accept", "accept-language" to "Accept-Language",
        "accept-encoding" to "Accept-Encoding", "host" to "Host",
        "connection" to "Connection", "cache-control" to "Cache-Control",
        "pragma" to "Pragma", "range" to "Range", "if-modified-since" to "If-Modified-Since",
        "if-none-match" to "If-None-Match", "dnt" to "DNT"
    )

    private fun canonicalHeaderName(raw: String): String? {
        // 头名里的下划线按连字符处理（user_agent 与 user-agent 同义，部分源用下划线写法）
        val key = raw.trim().lowercase(Locale.ROOT).replace('_', '-')
        knownPipeHeaders[key]?.let { return it }
        if (key.startsWith("x-") && key.all { it.isLetterOrDigit() || it == '-' }) {
            return key.split('-').joinToString("-") { seg ->
                seg.replaceFirstChar { it.uppercase(Locale.ROOT) }
            }
        }
        return null
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /**
     * 只解 %XX 百分号编码（按 UTF-8 字节），不走 URLDecoder：
     * URLDecoder 会把 '+' 解成空格，Cookie/token 里合法的 '+' 会被破坏。
     * 非法 % 序列原样保留。
     */
    private fun percentDecode(value: String): String {
        if ('%' !in value) return value
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length &&
                value[i + 1].isHexDigit() && value[i + 2].isHexDigit()
            ) {
                bytes.write(value.substring(i + 1, i + 3).toInt(16))
                i += 3
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8))
                i++
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    /**
     * 解析 pipe 头全部请求头：url|User-Agent=..&Referer=..&Cookie=..&Origin=..&X-Foo=..
     * 切分只认已知头名：Referer 等 URL 型头值里可含 '&'（如 ?token=a&b=2），
     * 跟在已知头名之前的 '&' 片段是上一个头值的续段，整段拼回，不中途截断；
     * 头名里的 '_' 按 '-' 处理；全部是未知参数时剥离 pipe 尾部、不进 URL。
     * 值只做 %XX 解码，'+' 保持原样（见 percentDecode）。
     */
    fun splitPipeHeadersFull(raw: String): PipeHeaders {
        val pipe = raw.indexOf('|')
        if (pipe <= 0) return PipeHeaders(raw, emptyMap())
        val tail = raw.substring(pipe + 1)
        if (!tail.contains('=')) return PipeHeaders(raw, emptyMap())
        // 先按已知头名切分、原始值累积，最后统一 % 解码（续段与首段同一编码规则）
        val rawValues = LinkedHashMap<String, StringBuilder>()
        var currentName: String? = null
        for (part in tail.split('&')) {
            val eq = part.indexOf('=')
            val name = if (eq > 0) canonicalHeaderName(part.substring(0, eq)) else null
            if (name != null) {
                currentName = name
                // 同名头重复出现时后者覆盖前者（不与前值拼接）
                rawValues[name] = StringBuilder(part.substring(eq + 1))
            } else if (currentName != null && part.isNotBlank()) {
                // 未知片段：上一个头值的续段（含 & 的 URL/查询串），原样拼回
                rawValues.getValue(currentName).append('&').append(part)
            }
            // 首个片段就是未知参数：剥离丢弃，不进 URL
        }
        val headers = LinkedHashMap<String, String>()
        rawValues.forEach { (name, rawValue) ->
            val value = percentDecode(rawValue.toString()).trim()
            if (value.isNotBlank()) headers[name] = value
        }
        // 全是未知参数：剥离 pipe 尾部，只留纯地址（不把未知参数带进播放 URL）
        return if (headers.isEmpty()) PipeHeaders(raw.substring(0, pipe), emptyMap())
        else PipeHeaders(raw.substring(0, pipe), headers)
    }

    /**
     * 剥离地址尾部的 $备注 后缀（国内源常见：http://.../live.m3u8$央视高清）。
     * 只截 $ 后不含 '/' 的备注：$ 后带 '/' 的是路径的一部分（如 $token/abc），
     * 截掉会改写地址本身；查询串里 legit 的 $（如 token=a$b&x=1）同样保留。
     */
    fun stripDollarRemark(url: String): String {
        val dollar = url.indexOf('$')
        if (dollar <= 0) return url
        val tail = url.substring(dollar + 1)
        if (tail.isBlank()) return url.substring(0, dollar)
        val looksRemark = !tail.contains('/') &&
            (tail.any { it.code > 127 || it == ' ' } ||
                (!tail.contains('=') && !tail.contains('&') && !tail.contains('?') &&
                    !tail.contains('{')))
        return if (looksRemark) url.substring(0, dollar).trimEnd() else url
    }

    /**
     * 地址规范化：协议相对 //host/path 补 https:，缺斜杠 http:host 补 //，
     * 无 scheme 的域名式地址（www.x.com/live、a.b.com:8080/live）补 http://。
     * 认不出的原样返回（后续 scheme 校验会跳过）。
     */
    fun normalizeStreamUrl(raw: String): String {
        var url = stripDollarRemark(raw.trim().trim('"', '\''))
        if (url.startsWith("//")) return "https:$url"
        val schemeSep = url.indexOf("://")
        if (schemeSep > 0) {
            val scheme = url.substring(0, schemeSep).lowercase(Locale.ROOT)
            return scheme + url.substring(schemeSep)
        }
        // http:host/path、https:/host/path 等缺斜杠写法
        val colon = url.indexOf(':')
        if (colon > 0) {
            val scheme = url.substring(0, colon).lowercase(Locale.ROOT)
            if (scheme in allowedSchemes || scheme == "javascript") {
                return "$scheme://" + url.substring(colon + 1).trimStart('/')
            }
            // host:port/path 形式（冒号前是域名、后是端口数字）按无 scheme 处理
            val afterColon = url.substring(colon + 1)
            if (!afterColon.takeWhile { it.isDigit() }.let { it.isNotEmpty() } ||
                !url.substring(0, colon).contains('.')
            ) return url
        }
        // 无 scheme：首段像域名（含点、无空格）才补 http://
        val firstSeg = url.substringBefore('/').substringBefore('?')
        val hostPart = firstSeg.substringBefore(':')
        return if (hostPart.contains('.') && hostPart.none { it.isWhitespace() } &&
            hostPart.substringAfterLast('.').let { tld ->
                tld.length >= 2 && tld.all { it.isLetter() }
            }
        ) "http://$url" else url
    }

    /** 一行里多条地址：以 # 分隔且后续段像地址时拆开（地址自身 fragment 不拆） */
    fun splitMultiUrls(line: String): List<String> {
        val parts = line.split('#')
        if (parts.size == 1) return listOf(line.trim())
        val urls = mutableListOf<String>()
        var current = parts[0].trim()
        for (part in parts.drop(1)) {
            val seg = part.trim()
            val looksUrl = seg.startsWith("//") ||
                // rtmps 不在 allowedSchemes（解析层跳过），但多地址分段仍要认出来，
                // 否则 #rtmps://… 会被当成上一地址的 fragment 粘住、无法单独计数跳过
                seg.startsWith("rtmps://", true) || seg.startsWith("rtmps:", true) ||
                allowedSchemes.any { seg.startsWith("$it://", true) || seg.startsWith("$it:", true) }
            if (looksUrl) {
                if (current.isNotEmpty()) urls += current
                current = seg
            } else {
                current = if (current.isEmpty()) seg else "$current#$seg"
            }
        }
        if (current.isNotEmpty()) urls += current
        return urls
    }

    /**
     * 解析 m3u pipe 头：url|User-Agent=xxx&Referer=yyy（部分源把请求头拼在地址后）。
     * 返回 (纯地址, UA, Referer)；无 pipe 或 pipe 后不是已知头时原样返回。
     * 值可含 = 号，按首个 = 切分；% 编码尝试解码，失败保留原值。
     */
    fun splitPipeHeaders(raw: String): Triple<String, String?, String?> {
        val full = splitPipeHeadersFull(raw)
        return Triple(full.url, full.headers["User-Agent"], full.headers["Referer"])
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
        var skippedRtmps = 0
        var epgUrl: String? = null
        var epgUrls: List<String> = emptyList()

        var pendingName: String? = null
        var pendingGroup = "未分组"
        var pendingLogo: String? = null
        var pendingTvgId: String? = null
        // 分辨率原始标记：tvg-name 里的 [1080] 等（显示名常是光秃秃的 CCTV1，
// 分辨率只写在 tvg-name 里，不存下来合并后就分不清哪条是高清）
        var pendingTvgName: String? = null
        var pendingUa: String? = null
        var pendingReferer: String? = null
        var pendingHeaders: MutableMap<String, String> = mutableMapOf()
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
                    // 自动 EPG 可声明多个地址（逗号/分号/空白分隔），逐个校验：
                    // 只收公网 http(s)，私有地址拒绝自动采用（防订阅 SSRF 内网）
                    val declared = listOfNotNull(
                        attrs["x-tvg-url"], attrs["url-tvg"], attrs["tvg-url"]
                    ).flatMap { it.split(',', ';', ' ', '\t') }
                        .map { normalizeStreamUrl(it) }
                        .filter { UrlSafety.isPublicHttpUrl(it) }
                        .distinct()
                    if (declared.isNotEmpty()) {
                        epgUrls = declared
                        epgUrl = declared.first()
                    }
                    globalCatchupType = catchupTypeOf(attrs) ?: globalCatchupType
                    globalCatchupSource = attrs["catchup-source"]?.takeIf { it.isNotBlank() }
                        ?: globalCatchupSource
                    globalCatchupDays = catchupDaysOf(attrs) ?: globalCatchupDays
                }
                line.startsWith("#EXTINF") -> {
                    val attrs = parseAttrs(line)
                    // 频道名在属性区之后：找引号（单/双）外的第一个逗号，
                    // 属性值内的逗号不误切；无逗号时退回 tvg-name
                    var comma = -1
                    var quote: Char? = null
                    for (i in line.indices) {
                        val c = line[i]
                        when {
                            quote != null -> if (c == quote) quote = null
                            c == '"' || c == '\'' -> quote = c
                            c == ',' -> { comma = i; break }
                        }
                    }
                    pendingName = if (comma >= 0) line.substring(comma + 1).trim() else null
                    if (pendingName.isNullOrEmpty()) {
                        pendingName = attrs["tvg-name"] ?: "未知频道"
                    }
                    pendingGroup = attrs["group-title"]?.takeIf { it.isNotBlank() } ?: "未分组"
                    // 台标来自订阅（不可信）：私有地址台标直接丢弃，不让图片加载器打内网
                    pendingLogo = attrs["tvg-logo"]?.trim()?.takeIf { it.isNotBlank() }
                        ?.let { normalizeStreamUrl(it) }
                        ?.takeIf { UrlSafety.isPublicHttpUrl(it) }
                    pendingTvgId = attrs["tvg-id"] ?: attrs["tvg-name"]
                    pendingTvgName = attrs["tvg-name"]
                    pendingUa = attrs["http-user-agent"]
                    pendingReferer = attrs["http-referrer"] ?: attrs["http-referer"]
                    // http-* 属性通用收集：http-cookie / http-origin 等一并带上
                    pendingHeaders = mutableMapOf()
                    attrs.forEach { (key, value) ->
                        if (key.startsWith("http-") && value.isNotBlank()) {
                            canonicalHeaderName(key.removePrefix("http-"))
                                ?.let { pendingHeaders[it] = value }
                        }
                    }
                    pendingCatchupType = catchupTypeOf(attrs)
                    pendingCatchupSource = attrs["catchup-source"]?.takeIf { it.isNotBlank() }
                    pendingCatchupDays = catchupDaysOf(attrs)
                }
                line.startsWith("#EXTVLCOPT:") -> {
                    // http-user-agent= / http-referrer= / http-cookie= 等通用收集
                    val opt = line.removePrefix("#EXTVLCOPT:")
                    val eq = opt.indexOf('=')
                    if (eq > 0) {
                        val key = opt.substring(0, eq).trim().lowercase(Locale.ROOT)
                        val value = opt.substring(eq + 1).trim()
                        if (key.startsWith("http-") && value.isNotBlank()) {
                            canonicalHeaderName(key.removePrefix("http-"))?.let { name ->
                                pendingHeaders[name] = value
                                if (name == "User-Agent") pendingUa = value
                                if (name == "Referer") pendingReferer = value
                            }
                        }
                    }
                }
                line.startsWith("#EXTHTTP:") -> {
                    // 形如 #EXTHTTP:{"User-Agent":"...","Referer":"...","Cookie":"..."}
                    runCatching {
                        val json = JSONObject(line.removePrefix("#EXTHTTP:"))
                        json.keys().forEach { rawKey ->
                            val value = json.optString(rawKey).trim()
                            if (value.isBlank()) return@forEach
                            canonicalHeaderName(rawKey)?.let { name ->
                                if (name !in pendingHeaders) pendingHeaders[name] = value
                                if (name == "User-Agent" && pendingUa == null) pendingUa = value
                                if (name == "Referer" && pendingReferer == null) {
                                    pendingReferer = value
                                }
                            }
                        }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    // 一行可含多条地址（# 分隔）；EXTINF 后连续多行地址同属一频道多线路，
                    // 故消费后不清空 pending，下一个 #EXTINF 才覆盖
                    for (segment in splitMultiUrls(line)) {
                        // pipe 头先剥离：纯地址播放，通用头合并（EXTINF 声明优先）
                        val pipe = splitPipeHeadersFull(segment)
                        val url = normalizeStreamUrl(pipe.url)
                        val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT)
                        when {
                            scheme == "javascript" -> skippedScript++
                            // rtmps 播放器不支持：单独计数明示，不降级成 rtmp、不计入 Other
                            scheme == "rtmps" -> skippedRtmps++
                            scheme !in allowedSchemes -> skippedOther++
                            pendingName == null -> skippedOther++
                            else -> {
                                val headers = LinkedHashMap(pipe.headers)
                                pendingHeaders.forEach { (k, v) -> headers[k] = v }
                                val ch = Channel(
                                    name = pendingName!!,
                                    group = pendingGroup,
                                    logo = pendingLogo,
                                    tvgId = pendingTvgId
                                )
                                ch.lines += StreamLine(
                                    url,
                                    pendingUa ?: pipe.headers["User-Agent"],
                                    pendingReferer ?: pipe.headers["Referer"],
                                    sourceName,
                                    resolution = resolutionOf(pendingTvgName, pendingName),
                                    catchupDays = pendingCatchupDays ?: globalCatchupDays ?: 0,
                                    catchupSource = pendingCatchupSource ?: globalCatchupSource,
                                    catchupType = pendingCatchupType ?: globalCatchupType,
                                    headers = headers
                                )
                                raw += ch
                            }
                        }
                    }
                }
            }
        }
        return ParseResult(merge(raw), skippedScript, skippedOther, epgUrl, epgUrls, skippedRtmps)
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
        var skippedRtmps = 0
        var group = "未分组"
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            // # 开头：分组声明（分组名,#genre# 或 #genre#分组名）或注释行，不当频道
            if (line.contains("#genre#")) {
                group = line.substringBefore(",#genre#").substringBefore("#genre#")
                    .trim().trim(',').ifBlank {
                        line.substringAfter("#genre#").trim().trim(',')
                    }.ifBlank { "未分组" }
                continue
            }
            if (line.startsWith("#") || line.startsWith("//")) continue
            val idx = line.indexOf(',')
            if (idx <= 0) {
                skippedOther++
                continue
            }
            val name = line.substring(0, idx).trim()
            // txt 同频道多线路以 # 分隔；地址自身 fragment（#后不像地址）不拆，
            // $备注后缀在 normalizeStreamUrl 里剥离
            val urls = splitMultiUrls(line.substring(idx + 1))
                .map { it.trim() }.filter { it.isNotEmpty() }
            if (name.isEmpty() || urls.isEmpty()) {
                skippedOther++
                continue
            }
            val ch = Channel(name = name, group = group)
            for (rawUrl in urls) {
                val pipe = splitPipeHeadersFull(rawUrl)
                val url = normalizeStreamUrl(pipe.url)
                val scheme = url.substringBefore("://", "").lowercase(Locale.ROOT)
                when {
                    scheme == "javascript" -> skippedScript++
                    // rtmps 播放器不支持：单独计数明示，不降级成 rtmp
                    scheme == "rtmps" -> skippedRtmps++
                    scheme !in allowedSchemes -> skippedOther++
                    else -> ch.lines += StreamLine(
                        url,
                        pipe.headers["User-Agent"],
                        pipe.headers["Referer"],
                        sourceName = sourceName,
                        resolution = resolutionOf(name),
                        headers = pipe.headers
                    )
                }
            }
            if (ch.lines.isNotEmpty()) raw += ch
        }
        return ParseResult(merge(raw), skippedScript, skippedOther, skippedRtmps = skippedRtmps)
    }

    private fun parseAttrs(line: String): Map<String, String> =
        attrRegex.findAll(line).associate { m ->
            // 双引号/单引号/无引号三组捕获取非空者
            m.groupValues[1].lowercase(Locale.ROOT) to
                m.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
        }

    /**
     * 同名频道合并线路：分组/台标/tvg-id 取先出现的非空值（后到频道补齐缺失项，
     * 不再因首个频道缺 tvg-id/台标就丢掉后续的）；同 URL 线路合并请求头与回看信息，
     * 不简单丢弃带头的那条。
     */
    fun merge(channels: List<Channel>): List<Channel> {
        val map = LinkedHashMap<String, Channel>()
        for (ch in channels) {
            val existing = map[ch.key]
            if (existing == null) {
                map[ch.key] = ch
                continue
            }
            var mergedChannel = existing
            if (mergedChannel.group.isBlank() || mergedChannel.group == "未分组") {
                if (ch.group.isNotBlank() && ch.group != "未分组") {
                    mergedChannel = mergedChannel.copy(group = ch.group)
                }
            }
            if (mergedChannel.logo.isNullOrBlank() && !ch.logo.isNullOrBlank()) {
                mergedChannel = mergedChannel.copy(logo = ch.logo)
            }
            if (mergedChannel.tvgId.isNullOrBlank() && !ch.tvgId.isNullOrBlank()) {
                mergedChannel = mergedChannel.copy(tvgId = ch.tvgId)
            }
            if (mergedChannel !== existing) {
                // copy 后 lines 是新列表引用需带上原线路（copy 默认共享同一 MutableList，
                // 这里显式复制避免与原频道共享被外部改动）
                mergedChannel = mergedChannel.copy(lines = existing.lines.toMutableList())
                map[ch.key] = mergedChannel
            }
            for (line in ch.lines) {
                val dupIndex = mergedChannel.lines.indexOfFirst { it.url == line.url }
                if (dupIndex < 0) {
                    mergedChannel.lines += line
                } else {
                    val old = mergedChannel.lines[dupIndex]
                    // 同 URL 线路合并请求头：后到优先（后到的源/行声明覆盖先到的），
                    // UA/Referer 同理；回看信息仍先到优先（后到缺失时不覆盖已有声明）
                    mergedChannel.lines[dupIndex] = old.copy(
                        userAgent = line.userAgent ?: old.userAgent,
                        referer = line.referer ?: old.referer,
                        // 同 URL 线路分辨率取高者：先到的 576p 行被后到的 1080p 行
                        // 覆盖标记时不丢分辨率
                        resolution = maxOf(old.resolution, line.resolution),
                        catchupDays = if (old.catchupDays > 0) old.catchupDays else line.catchupDays,
                        catchupSource = old.catchupSource ?: line.catchupSource,
                        catchupType = old.catchupType ?: line.catchupType,
                        headers = old.headers + line.headers
                    )
                }
            }
        }
        return map.values.toList()
    }

    /**
     * 跨源合并入口：复用源内合并逻辑 merge——同名频道合并线路时，
     * 后到的源补齐先到缺失的 tvg-id、台标、分组（不丢弃），同 URL 线路合并
     * 请求头与回看信息（后到头优先）。调用方把多源解析结果的频道一次性
     * 拼成一个列表传入即可；不要在各源内先 merge 再丢信息地二次合并。
     */
    fun mergeCrossSource(channels: List<Channel>): List<Channel> = merge(channels)
}

/** EPG 节目 */
data class Programme(val title: String, val startMs: Long, val stopMs: Long)

/**
 * EPG 自动匹配（v1.0.6，借鉴 OwnTV Auto-match EPG）：
 * tvg-id 缺失/写错时，按台名模糊匹配节目单。只做高置信度自动匹配，
 * 没把握的不猜（返回 null，调用方按无节目单处理），不做人工复核页。
 * 只用归一化后的名字（复用合并频道的 normalizeName），规则：
 * 1) 类型后缀：一方去掉末尾一个频道类型词（综合/新闻/财经…/台）后
 *    与另一方相等，如「CCTV-1 综合」↔「CCTV1」；只剥一侧，不两侧同剥
 *    （两侧都剥会把「CCTV-1 综合」和「CCTV-1 新闻」误判成同一台）；
 * 2) 单字笔误：归一化名长度 ≥4 且只有一处非数字编辑差异，如繁简一字之差；
 *    数字差异一律不算（CCTV-1 与 CCTV-2 只差一个数字，必须是两台），
 *    数字后多一个 k 也不算（CCTV-4 与 CCTV-4K 是两台）。
 * 歧义保护：多个不同候选同时命中时返回 null，不猜。
 * 纯逻辑，可单测。
 */
object EpgAutoMatch {
    /** 频道类型词：只作后缀剥离用，不含「频道」「高清」「hd」（归一化已剥） */
    private val TYPE_SUFFIX_WORDS = listOf(
        "综合", "新闻", "财经", "综艺", "电影", "电视剧", "少儿", "体育",
        "音乐", "戏曲", "科教", "纪录", "国际", "军事", "生活", "娱乐",
        "动漫", "教育", "都市", "经济", "法制", "农业", "旅游", "健康",
        "公共", "卡通", "台"
    )

    /** 去掉末尾一个类型词（没有则原样返回） */
    fun stripTypeSuffix(normalized: String): String {
        for (word in TYPE_SUFFIX_WORDS) {
            if (normalized.length > word.length && normalized.endsWith(word)) {
                return normalized.dropLast(word.length)
            }
        }
        return normalized
    }

    /**
     * 两归一化名是否只有一处非数字编辑差异（替换/插入/删除一个字符）：
     * 长度差 >1 直接 false；同长要求恰好一位不同且该位两边都不是数字；
     * 长度差 1 要求多出的那个字符不是数字且其余部分完全相同，
     * 且多出的字符不能是紧跟数字的 k（「4k」是分辨率后缀不是笔误）。
     * 长度 <4 不判（短名一字之差误伤太大）。
     * 差异位置必须在第 3 字及之后（v1.0.6 审计补丁）：湖南/湖北、山东/山西、
     * 河南/河北这类省名只差第 2 字，误判会把别省的节目单贴过来；
     * 真笔误多在后半段（湖南卫仕），前两字不同直接不认，宁可漏配不错配。
     */
    fun singleNonDigitEdit(a: String, b: String): Boolean {
        if (a.length < 4 || b.length < 4) return false
        if (a == b) return false
        val lenDiff = kotlin.math.abs(a.length - b.length)
        if (lenDiff > 1) return false
        if (lenDiff == 0) {
            var diffs = 0
            var diffIndex = -1
            for (i in a.indices) {
                if (a[i] != b[i]) { diffs++; diffIndex = i }
            }
            if (diffs != 1) return false
            val ca = a[diffIndex]
            val cb = b[diffIndex]
            return diffIndex >= 2 && !ca.isDigit() && !cb.isDigit()
        }
        // 长度差 1：双指针找多出的字符，它不是数字、不是紧跟数字的 k，
        // 且其余相同才算
        val (shorter, longer) = if (a.length < b.length) a to b else b to a
        var i = 0
        var j = 0
        var skippedIndex = -1
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) { i++; j++ } else {
                if (skippedIndex >= 0) return false
                if (longer[j].isDigit()) return false
                skippedIndex = j
                j++
            }
        }
        if (skippedIndex < 0) {
            // 多出的字符在末尾
            if (j >= longer.length) return false
            skippedIndex = j
        }
        // 前两字不同不认（省名只差第 2 字，如湖南/湖北，见函数头注释）
        if (skippedIndex < 2) return false
        // 紧跟数字的 k 是分辨率后缀（如 CCTV-4K），不是笔误
        val extra = longer[skippedIndex]
        if ((extra == 'k' || extra == 'K') && skippedIndex > 0 &&
            longer[skippedIndex - 1].isDigit()
        ) return false
        return true
    }

    /**
     * 在候选归一化名集合里找唯一高置信度匹配；没有或多个命中返回 null。
     * 调用方应在精确/归一化直查失败后才调这里（精确命中优先）。
     */
    fun match(channelNorm: String, candidates: Set<String>): String? {
        if (channelNorm.isBlank()) return null
        val hits = LinkedHashSet<String>()
        val strippedChannel = stripTypeSuffix(channelNorm)
        for (candidate in candidates) {
            if (candidate.isBlank()) continue
            // 规则 1：类型后缀（只剥一侧）
            if (stripTypeSuffix(candidate) == channelNorm ||
                strippedChannel == candidate
            ) {
                hits += candidate
                continue
            }
            // 规则 2：单字非数字笔误
            if (singleNonDigitEdit(channelNorm, candidate)) hits += candidate
        }
        return if (hits.size == 1) hits.single() else null
    }
}

class EpgData(
    byChannelId: Map<String, List<Programme>>,
    private val idToNames: Map<String, List<String>>
) {
    // 构造时统一按开始时间排序并去重，保证 nowNext 二分查找的前提成立
    private val sortedByChannelId: Map<String, List<Programme>> =
        byChannelId.mapValues { (_, list) ->
            list.filter { it.stopMs > it.startMs }
                .distinctBy { Triple(it.title, it.startMs, it.stopMs) }
                .sortedBy { it.startMs }
        }.filterValues { it.isNotEmpty() }

    /** 节目总数（缓存校验/毒化防护用：为 0 说明拉到的不是有效 EPG） */
    val programmeCount: Int get() = sortedByChannelId.values.sumOf { it.size }

    /** 有节目单的频道数 */
    val channelCount: Int get() = sortedByChannelId.size
    // 预建 normalizedName -> 节目单索引：findList 不再每次全遍历+逐个 normalize（大 EPG 卡顿）
    private val byNormalizedName: Map<String, List<Programme>> = run {
        val map = LinkedHashMap<String, List<Programme>>()
        for ((id, names) in idToNames) {
            val list = sortedByChannelId[id] ?: continue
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
        if (list.isEmpty()) return null to null
        // 二分找最后一个 startMs <= nowMs 的节目（列表构造时已排序）
        var lo = 0
        var hi = list.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].startMs <= nowMs) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        val next = list.getOrNull(idx + 1)
        // 当前节目通常就是 idx 处；若已结束，向前回看少量重叠节目（长节目跨多档）
        var current: Programme? = null
        var i = idx
        while (i >= 0 && idx - i < 16 && list[i].startMs > nowMs - 24L * 3600_000L) {
            if (nowMs in list[i].startMs until list[i].stopMs) {
                current = list[i]
                break
            }
            i--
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
        return sortedByChannelId.values.any { list ->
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
            sortedByChannelId[id]?.let { return it }
            // tvg-id 本身已入 normalized 索引：大小写/符号差异也能直查
            byNormalizedName[normalizeName(id)]?.let { return it }
        }
        sortedByChannelId[channel.name]?.let { return it }
        byNormalizedName[normalizeName(channel.name)]?.let { return it }
        // v1.0.6 EPG 自动匹配：精确/归一化直查都失败时，按台名模糊匹配
        // （只认高置信度，多个命中或没把握返回 null，不猜）；结果按频道
        // key 缓存——EpgData 构造后不变，缓存不会过期；模糊匹配只在
        // 走到这里时才扫全表，精确命中的频道不受影响。缓存用
        // ConcurrentHashMap：findList 会在 UI 线程与节目搜索的后台
        // 线程并发调用，普通 HashMap 会 corrupt。
        fuzzyCache[channel.key]?.let { return it.ifEmpty { null } }
        val fuzzy = EpgAutoMatch.match(normalizeName(channel.name), byNormalizedName.keys)
            ?: channel.tvgId?.let {
                EpgAutoMatch.match(normalizeName(it), byNormalizedName.keys)
            }
        val list = fuzzy?.let { byNormalizedName[it] }
        fuzzyCache[channel.key] = list ?: emptyList()
        return list
    }

    /** 模糊匹配结果缓存：频道 key -> 命中的节目单（空表表示已判为无匹配） */
    private val fuzzyCache = java.util.concurrent.ConcurrentHashMap<String, List<Programme>>()
}

object EpgParser {
    // 时间窗：只保留 now 前后 8 天内节目（覆盖节目单 -1..7 天与搜索 ±7 天），
    // 超窗节目直接丢弃，防超大 EPG 撑爆内存；单频道与总量再设硬上限
    private const val WINDOW_MS = 8L * 24 * 3600_000L
    private const val MAX_PER_CHANNEL = 5_000
    private const val MAX_TOTAL = 300_000

    private val formats = listOf(
        "yyyyMMddHHmmss Z", "yyyyMMddHHmmss", "yyyyMMddHHmm Z", "yyyyMMddHHmm",
        "yyyy-MM-dd HH:mm:ss Z", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm",
        "yyyy/MM/dd HH:mm:ss", "yyyy/MM/dd HH:mm",
        "yyyyMMdd HH:mm:ss", "yyyyMMdd HH:mm"
    )

    /**
     * EPG 时间格式扩展：XMLTV 标准外兼容 ISO8601（2026-12-18T20:00:00+08:00 / Z）、
     * 带冒号时区（+08:00）、小数秒、日期分隔符写法与纯 epoch 秒/毫秒。
     */
    fun parseTime(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        var v = value.trim()
        // 纯数字 epoch：13 位毫秒、10 位秒
        if (v.all { it.isDigit() } && (v.length == 13 || v.length == 10)) {
            val n = v.toLongOrNull() ?: return null
            return if (v.length == 13) n else n * 1000L
        }
        // ISO8601 归一化：T 换空格、Z 换 +0000、+08:00 去冒号、小数秒去掉
        v = Regex("""(\d)[Tt](\d)""").replace(v) { "${it.groupValues[1]} ${it.groupValues[2]}" }
        if (v.endsWith("Z", true)) v = v.dropLast(1).trim() + " +0000"
        v = Regex("""([+-]\d{2}):(\d{2})$""").replace(v) { " ${it.groupValues[1]}${it.groupValues[2]}" }
        v = Regex("""(\d{2}:\d{2}:\d{2})\.\d+""").replace(v) { it.groupValues[1] }
        v = Regex("""(\d{14})\.\d+""").replace(v) { it.groupValues[1] }
        // 时区与时间粘连（20261218200000+0800）补空格供 Z 模式解析
        v = Regex("""^(\d{12,14})([+-]\d{4})$""").replace(v) {
            "${it.groupValues[1]} ${it.groupValues[2]}"
        }
        v = v.replace(Regex("""\s+"""), " ").trim()
        for (f in formats) {
            runCatching {
                val sdf = SimpleDateFormat(f, Locale.ROOT)
                sdf.isLenient = false
                // 要求整串消费，避免前缀匹配出错误时间
                val pos = java.text.ParsePosition(0)
                val parsed = sdf.parse(v, pos)
                if (parsed != null && pos.index == v.length) return parsed.time
            }
        }
        return null
    }

    fun parse(input: InputStream): EpgData = parse(input, System.currentTimeMillis())

    fun parse(input: InputStream, nowMs: Long): EpgData {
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
        var totalProgrammes = 0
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
                            // 时间窗 + 数量上限：超窗/超量节目不入内存
                            val inWindow = stop > nowMs - WINDOW_MS &&
                                start < nowMs + WINDOW_MS && stop > start
                            val list = byId.getOrPut(ch) { mutableListOf() }
                            if (inWindow && list.size < MAX_PER_CHANNEL &&
                                totalProgrammes < MAX_TOTAL
                            ) {
                                list += Programme(progTitle!!.take(200), start, stop)
                                totalProgrammes++
                            }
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

/**
 * 订阅缓存写入守卫（纯逻辑，可单测）：新内容解析出频道就写；
 * 新内容 0 频道时，只有旧缓存不存在或同样 0 频道才写，
 * 不用空内容覆盖已有好缓存——服务端截断/空响应（只有 #EXTM3U 头）
 * 会通过形态校验，直接写盘会把好缓存换成空源，下次启动先读缓存
 * 就只剩 0 个频道；网络再拉失败时频道列表直接被清空。
 * 截断也可能只丢后半段、仍解析出少量频道：新频道数不足旧缓存一半
 * （且旧缓存 ≥10 条）时同样不覆盖——截断通常只剩零头，合法小订阅
 * 不会触发（旧缓存小或新旧数量接近时照常写）。注意守卫只拦缓存落盘，
 * 本次内存列表仍用新拉到的全文解析，用户主动删掉大半频道时下次
 * 启动先短暂显示旧缓存、后台刷新后即纠正，不会丢频道。
 * EPG 不走这里（窗口内无节目也合法），调用方只对订阅地址用。
 */
object CacheWriteGuard {
    fun shouldOverwrite(existingText: String?, newText: String): Boolean {
        if (newText.isBlank()) return false
        val newCount = PlaylistParser.parse(newText).channels.size
        if (newCount == 0) {
            if (existingText == null) return true
            return PlaylistParser.parse(existingText).channels.isEmpty()
        }
        val oldCount = existingText?.let { PlaylistParser.parse(it).channels.size } ?: 0
        // 截断下载只剩零头：新数不足旧数一半且旧数 ≥10 时不覆盖好缓存
        if (oldCount >= 10 && newCount * 2 < oldCount) return false
        return true
    }
}

/**
 * 解码偏好有效期判定（v1.0.6 失败经验学习，纯逻辑可单测）：
 * 记录时间戳在未来（时钟回拨）按有效算，不把刚记的偏好判过期；
 * 超过有效期按无偏好处理，调用方重新试。
 */
object DecodePrefPolicy {
    fun isValid(savedAtMs: Long, nowMs: Long, validMs: Long = Store.DECODE_PREF_VALID_MS): Boolean {
        if (savedAtMs <= 0L) return false
        if (nowMs < savedAtMs) return true
        return nowMs - savedAtMs < validMs
    }
}

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("ryn", Context.MODE_PRIVATE)
    private val cacheDir = File(context.filesDir, "cache").apply { mkdirs() }

    /** 本次读取时过滤掉的旧版账号登录订阅数量（供 UI 提示改用 m3u 地址） */
    var droppedLegacySources = 0
        private set

    /** 本次读取时订阅主串损坏、已从备份串恢复（供 UI 提示用户检查订阅） */
    var restoredSourcesFromBackup = false
        private set

    /** 本次读取时逐条跳过的损坏订阅条目数量 */
    var skippedBadSources = 0
        private set

    companion object {
        // 公开版不内置任何订阅源与 EPG 地址：首次打开为空，
        // 由用户在设置「订阅源」里自行添加自己的 M3U/TXT 地址。
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 11; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
        const val LOCAL_PREFIX = "local:"
        // 记忆限量：防长期使用/异常订阅把 prefs 撑大，超限淘汰最旧条目
        const val MAX_PREFERRED_LINES = 500
        const val MAX_TRACK_PREFS = 500
        const val MAX_DECODE_PREFS = 500
        /** 解码偏好有效期 7 天：过期后下次起播重新试（防记错钉死软解） */
        const val DECODE_PREF_VALID_MS = 7L * 24 * 3600_000L
        const val MAX_RECENT = 50
        const val MAX_FAVORITE_ORDER = 1_000
        const val MAX_STRING_SET = 2_000
        const val MAX_REMINDERS = 200
    }

    /** JSON 对象限量：保留最后写入的 cap 条（JSONObject 按插入序），keepKey 必留 */
    private fun trimJsonObject(obj: JSONObject, cap: Int, keepKey: String? = null): JSONObject {
        val keys = obj.keys().asSequence().toList()
        if (keys.size <= cap) return obj
        val keep = keys.takeLast(cap).toMutableSet()
        if (keepKey != null && keepKey in keys && keepKey !in keep) {
            keep.remove(keep.first())
            keep += keepKey
        }
        val out = JSONObject()
        keys.filter { it in keep }.forEach { out.put(it, obj.opt(it)) }
        return out
    }

    fun loadSources(): MutableList<SourceConfig> {
        droppedLegacySources = 0
        skippedBadSources = 0
        restoredSourcesFromBackup = false
        val raw = prefs.getString("sources", null)
        // 新装默认无订阅源；已保存过的订阅（含旧版本地数据）原样保留
        if (raw == null) return mutableListOf()
        val list = mutableListOf<SourceConfig>()
        // 主串整串解析失败（如写盘中途被杀导致半截 JSON）不再直接返回空表：
        // 空表会让 UI 显示“还没有订阅源”，用户此时新增订阅一保存就把
        // 旧订阅永久覆盖。先读 saveSources 每次写前备份的上一份可解析旧串；
        // 合法空串 "[]" 能正常解析，不会误触发回退、不会复活已删订阅
        val arr = runCatching { JSONArray(raw) }.getOrNull()
            ?: runCatching {
                JSONArray(prefs.getString("sources_prev", null) ?: "")
            }.getOrNull()?.also { restoredSourcesFromBackup = true }
            ?: return list
        for (i in 0 until arr.length()) {
            // 逐条容错：一条损坏只跳过该条，不让全部订阅消失
            runCatching {
                val o = arr.optJSONObject(i)
                if (o == null) {
                    skippedBadSources++
                    return@runCatching
                }
                // 非 m3u 类型为旧版账号登录订阅，已不支持：跳过不加载
                val legacyType = o.optString("type")
                if (legacyType.isNotBlank() && legacyType != "m3u") {
                    droppedLegacySources++
                    return@runCatching
                }
                val url = o.optString("url").trim()
                if (url.isBlank()) {
                    skippedBadSources++
                    return@runCatching
                }
                list += SourceConfig(
                    o.optString("name", "订阅源").ifBlank { "订阅源" },
                    url,
                    o.optBoolean("enabled", true)
                )
            }.onFailure { skippedBadSources++ }
        }
        return list
    }

    fun saveSources(sources: List<SourceConfig>, deleteRemovedCaches: Boolean = true) {
        // 删源删缓存：保存前先记旧地址，保存后清掉已移除源的订阅缓存（本地文件由调用方删）；
        // 备份恢复等需要原子性的场景可先关掉，全部成功后再统一清理
        val oldUrls = loadSources().map { it.url }.toSet()
        // 写新串之前，把当前能解析的旧串备份到 sources_prev：
        // 下次 loadSources 主串损坏时读它恢复，不让一次写坏丢整库订阅；
        // 当前主串本身已损坏时不覆盖备份（留着上一份好的）
        val prevRaw = prefs.getString("sources", null)
        if (prevRaw != null && runCatching { JSONArray(prevRaw) }.isSuccess) {
            prefs.edit().putString("sources_prev", prevRaw).apply()
        }
        val arr = JSONArray()
        sources.forEach {
            arr.put(
                JSONObject().put("name", it.name).put("url", it.url).put("enabled", it.enabled)
            )
        }
        prefs.edit().putString("sources", arr.toString()).apply()
        if (deleteRemovedCaches) {
            val newUrls = sources.map { it.url }.toSet()
            (oldUrls - newUrls).forEach { deleteCache(it) }
        }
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
        // 自动采用的 EPG 来自订阅（不可信）：私有地址拒绝落盘，清空放行
        set(v) = prefs.edit()
            .putString("epg_auto_url", v.trim().takeIf { it.isEmpty() || UrlSafety.isPublicHttpUrl(it) } ?: "")
            .apply()

    var epgAutoSource: String
        get() = prefs.getString("epg_auto_source", "") ?: ""
        set(v) = prefs.edit().putString("epg_auto_source", v).apply()

    /**
     * 自动采用的 EPG 地址列表（JSON 数组存 epg_auto_urls，不拼逗号）：
     * 逗号拼串再 split 会误切地址本身含逗号的查询串，且与订阅声明的多地址
     * 语义不一致；轮试逻辑在 AppState.loadEpg（带代次校验、私有地址
     * 拦截、胜出地址优选落盘），不要另起一份复刻。
     * epgAutoUrl（单地址旧键）保留作兼容，写入时两者互不覆盖，读用方优先读列表。
     */
    var epgAutoUrls: List<String>
        get() = runCatching {
            val raw = prefs.getString("epg_auto_urls", null) ?: return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length())
                .mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() } }
        }.getOrDefault(emptyList())
        set(v) {
            val arr = JSONArray()
            v.map { it.trim() }
                .filter { it.isNotEmpty() && UrlSafety.isPublicHttpUrl(it) }
                .distinct().forEach { arr.put(it) }
            prefs.edit().putString("epg_auto_urls", arr.toString()).apply()
        }

    /**
     * 多地址轮试胜出的 EPG 地址（上次实际拉通的那条）：下次刷新把该地址
     * 排到自动列表首位（见 AppState.loadAllInner），首选长期失败、次选
     * 可用时不再每次先等首选超时；胜出地址变化时由 loadEpg 更新。
     * 地址不在当前候选列表里时忽略，不强制写回。
     */
    var epgPreferredUrl: String
        get() = prefs.getString("epg_preferred_url", "") ?: ""
        set(v) = prefs.edit()
            .putString("epg_preferred_url", v.trim().takeIf { it.isEmpty() || UrlSafety.isPublicHttpUrl(it) } ?: "")
            .apply()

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
        // 限量淘汰：已过期的（结束超过 1 天）先清，再按开始时间保留最近 MAX_REMINDERS 条
        val cutoff = System.currentTimeMillis() - 24L * 3600_000L
        records.filter { it.startMs > cutoff }
            .sortedBy { it.startMs }
            .take(MAX_REMINDERS)
            .forEach { r ->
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
        obj.remove(channelKey) // 重新插入到末尾，标记为最近使用
        obj.put(channelKey, url)
        prefs.edit().putString(
            "preferred_lines", trimJsonObject(obj, MAX_PREFERRED_LINES, channelKey).toString()
        ).apply()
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
        val trimmed = trimJsonObject(JSONObject(map), MAX_PREFERRED_LINES)
        prefs.edit().putString("preferred_lines", trimmed.toString()).apply()
    }

    /**
     * 每频道记住的解码偏好（v1.0.6 失败经验学习）：频道 key ->
     * {"soft": 是否优先软件解码, "at": 记录时间戳毫秒}。
     * 存取模式与好线路（preferredLines）完全一致：同一张 SharedPreferences、
     * 同一套 trim 上限、备份里同口径导出恢复。
     * 只记“试出来的结论”：AppState 在解码试用方向稳定播放满 30 秒后
     * 才记（见稳定记录）；起播时读到未过期的偏好直接用，不用每次重新试错。
     * 防钉死：偏好 7 天过期（见 DECODE_PREF_VALID_MS），过期按无偏好处理、
     * 下次起播重新试；设置里另有一键清除全部解码偏好。
     */
    fun decodePref(channelKey: String, nowMs: Long = System.currentTimeMillis()): Boolean? {
        val raw = prefs.getString("decode_prefs", null) ?: return null
        val obj = runCatching { JSONObject(raw).optJSONObject(channelKey) }.getOrNull()
            ?: return null
        val at = obj.optLong("at", 0L)
        if (!DecodePrefPolicy.isValid(at, nowMs)) {
            // 过期条目读到就删键落盘，不让它继续占 500 条上限与设置页计数
            runCatching {
                val all = JSONObject(raw)
                all.remove(channelKey)
                prefs.edit().putString("decode_prefs", all.toString()).apply()
            }
            return null
        }
        return obj.optBoolean("soft", false)
    }

    fun saveDecodePref(channelKey: String, preferSoftware: Boolean) {
        saveDecodePrefAt(channelKey, preferSoftware, System.currentTimeMillis())
    }

    /** 供单测/恢复用：带时间戳写入（恢复备份时保留原时间戳，不刷新有效期） */
    fun saveDecodePrefAt(channelKey: String, preferSoftware: Boolean, atMs: Long) {
        val obj = runCatching {
            JSONObject(prefs.getString("decode_prefs", null) ?: "{}")
        }.getOrDefault(JSONObject())
        obj.remove(channelKey) // 重新插入到末尾，标记为最近使用
        obj.put(channelKey, JSONObject().put("soft", preferSoftware).put("at", atMs))
        prefs.edit().putString(
            "decode_prefs", trimJsonObject(obj, MAX_DECODE_PREFS, channelKey).toString()
        ).apply()
    }

    /** 解码偏好原始 JSON（备份导出用；缺失返回 null） */
    fun loadDecodePrefsJson(): String? =
        prefs.getString("decode_prefs", null)?.takeIf { it.isNotBlank() }

    /** 备份恢复用：整体写入原始 JSON（非法 JSON 时丢弃，不污染现有数据） */
    fun saveDecodePrefsJson(json: String?) {
        if (json.isNullOrBlank()) return
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return
        prefs.edit().putString(
            "decode_prefs", trimJsonObject(obj, MAX_DECODE_PREFS).toString()
        ).apply()
    }

    /** 一键清除全部解码偏好（设置页按钮）：清完下次起播全部重新试 */
    fun clearDecodePrefs() {
        prefs.edit().remove("decode_prefs").apply()
    }

    /** 已记的解码偏好条数（设置页按钮文案用）：只数未过期的，过期条目不占数 */
    fun decodePrefCount(nowMs: Long = System.currentTimeMillis()): Int {
        val raw = prefs.getString("decode_prefs", null) ?: return 0
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().count { key ->
                val at = obj.optJSONObject(key)?.optLong("at", 0L) ?: 0L
                DecodePrefPolicy.isValid(at, nowMs)
            }
        }.getOrDefault(0)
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
        obj.remove(channelKey)
        obj.put(channelKey, "${audioId.orEmpty()}\t${subtitleId.orEmpty()}")
        prefs.edit().putString(
            "track_prefs", trimJsonObject(obj, MAX_TRACK_PREFS, channelKey).toString()
        ).apply()
    }

    fun loadTrackPrefs(): Map<String, String> {
        val raw = prefs.getString("track_prefs", null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            obj.keys().asSequence().associateWith { obj.optString(it) }
        }.getOrDefault(emptyMap())
    }

    fun saveTrackPrefs(map: Map<String, String>) {
        val trimmed = trimJsonObject(JSONObject(map), MAX_TRACK_PREFS)
        prefs.edit().putString("track_prefs", trimmed.toString()).apply()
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
        // 本地文件同样可能是 GBK 编码：走统一解码（BOM→UTF-8 严格→GBK 回退）
        return file.takeIf { it.exists() && it.length() > 0 }
            ?.let { runCatching { Fetcher.decodeTextBytes(it.readBytes(), null) }.getOrNull() }
    }

    /** 清理 imports 里不被任何订阅引用的孤儿本地文件，返回删除数（备份恢复后用） */
    fun pruneOrphanLocalSources(keepUrls: Collection<String>): Int {
        val keep = keepUrls.filter { isLocalSource(it) }
            .map { it.removePrefix(LOCAL_PREFIX) }.toSet()
        var deleted = 0
        importsDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keep && runCatching { file.delete() }.getOrDefault(false)) {
                deleted++
            }
        }
        return deleted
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

    /**
     * 删除频道（频道 key 集合）：与隐藏分开记。删除是彻底移除——
     * 各列表/搜索默认不显示，只在「已删除」分组可见、可恢复；
     * 刷新订阅后也不复活（频道 key 不变，刷新只是重新合并同名频道，
     * key 仍在集合里就继续过滤）。备份/恢复与隐藏同款处理。
     */
    fun loadDeletedChannels(): MutableSet<String> = loadStringSet("deleted_channels")

    fun saveDeletedChannels(value: Set<String>) = saveStringSet("deleted_channels", value)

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
        val trimmed = order.distinct().take(MAX_FAVORITE_ORDER)
        prefs.edit().putString("favorite_order", JSONArray(trimmed).toString()).apply()
    }

    /** 频道排序模式：0 默认（订阅顺序）/ 1 名称 / 2 收藏优先 */
    var channelSortMode: Int
        get() = prefs.getInt("channel_sort_mode", 0)
        set(v) = prefs.edit().putInt("channel_sort_mode", v).apply()

    // 家长锁功能已删除（2026-12-18）：PIN 与分组/频道锁定存储字段均已移除。

    /** 启动时自动检查更新（默认关） */
    var autoCheckUpdate: Boolean
        get() = prefs.getBoolean("auto_check_update", false)
        set(v) = prefs.edit().putBoolean("auto_check_update", v).apply()

    fun loadStringSet(key: String): MutableSet<String> =
        (prefs.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()

    fun saveStringSet(key: String, value: Set<String>) {
        // 集合限量：超限保留靠后的条目（收藏/隐藏集合防无限膨胀）
        val trimmed = if (value.size > MAX_STRING_SET) {
            value.toList().takeLast(MAX_STRING_SET).toSet()
        } else value
        prefs.edit().putStringSet(key, trimmed).apply()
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
        val trimmed = recent.distinct().take(MAX_RECENT)
        prefs.edit().putString("recent", JSONArray(trimmed).toString()).apply()
    }

    /**
     * 缓存文件名用地址的 SHA-256（旧版 32 位 hashCode 易碰撞，两源可能串缓存）。
     * readCache 兼容读旧命名文件，writeCache 写新命名并删旧文件，逐步迁移。
     */
    fun cacheFile(url: String): File =
        File(cacheDir, sha256Hex(url) + ".cache")

    private fun legacyCacheFile(url: String): File =
        File(cacheDir, url.hashCode().toUInt().toString(16) + ".cache")

    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }

    fun readCache(url: String): String? =
        cacheFile(url).takeIf { it.exists() && it.length() > 0 }?.readText(Charsets.UTF_8)
            ?: legacyCacheFile(url).takeIf { it.exists() && it.length() > 0 }
                ?.readText(Charsets.UTF_8)

    /**
     * 写缓存前先解析校验防毒化：服务器返回验证码页/错误页（HTTP 200 但内容不是订阅）
     * 时不覆盖好缓存。校验按内容形态放行，不只看解析计数：
     * 合法小订阅可能只有 1 个频道、合法 EPG 可能窗口内暂无节目（全在 8 天外），
     * 这类内容解析计数为 0 也不能当毒化丢弃。
     * 返回是否已写入。
     */
    fun writeCache(url: String, text: String): Boolean {
        if (text.isBlank()) return false
        if (!looksLikeValidContent(url, text)) return false
        // 0 频道守卫（缓存投毒防护）：新内容解析出 0 个频道时，不覆盖
        // 已有好缓存。截断下载/空响应只有 #EXTM3U 头时仍会通过上面的
        // 形态校验，不拦就会把好缓存换成空源。EPG 不走此守卫：
        // 合法 EPG 在窗口内暂无节目时解析计数为 0 也正常。
        if (!url.startsWith("epg:") &&
            !CacheWriteGuard.shouldOverwrite(readCache(url), text)
        ) return false
        return runCatching {
            val target = cacheFile(url)
            // 原子写：先写临时文件再 rename，进程被杀/断电不留半截缓存
            val tmp = File(cacheDir, target.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                // 个别文件系统 rename 覆盖失败时退回直写
                target.writeText(text, Charsets.UTF_8)
                tmp.delete()
            }
            legacyCacheFile(url).delete()
            true
        }.getOrDefault(false)
    }

    /**
     * 缓存内容合法性判定（防毒化校验）：
     * - EPG：解析出节目即合法；无节目时含 <tv>/<programme> 结构也放行
     *   （合法 EPG 可能窗口内暂无节目），其余拒绝；
     * - 订阅：解析出频道即合法；无频道时 #EXTM3U 空源放行（合法空订阅），
     *   TXT 单行「名,地址」形态放行（合法小订阅可能只有一行），其余拒绝
     *   （验证码页/错误页 HTML 含尖括号，不会误判为 TXT 行）。
     */
    private fun looksLikeValidContent(url: String, text: String): Boolean = runCatching {
        if (url.startsWith("epg:")) {
            if (Fetcher.parseEpgText(text).programmeCount > 0) return@runCatching true
            val head = text.take(4096)
            head.contains("<tv", ignoreCase = true) &&
                head.contains("<programme", ignoreCase = true)
        } else {
            if (PlaylistParser.parse(text).channels.isNotEmpty()) return@runCatching true
            if (text.trimStart().startsWith("#EXTM3U")) return@runCatching true
            text.lineSequence().any { line ->
                val l = line.trim()
                !l.startsWith("#") && !l.contains('<') && !l.contains('>') &&
                    l.contains(",") &&
                    listOf("http://", "https://", "rtsp://", "rtmp://").any { l.contains(it) }
            }
        }
    }.getOrDefault(false)

    /** 删除某地址的缓存（新旧命名都删）；删源时调用 */
    fun deleteCache(url: String) {
        runCatching { cacheFile(url).delete() }
        runCatching { legacyCacheFile(url).delete() }
        runCatching { File(cacheDir, cacheFile(url).name + ".tmp").delete() }
    }

    /** 删源连带删缓存的显式入口（saveSources 已自动处理，这里供删除流程直接调用） */
    fun deleteSourceCache(url: String) = deleteCache(url)

    /** 清理不被现存订阅/EPG 引用的孤儿缓存文件，返回删除数 */
    fun pruneOrphanCaches(keepUrls: Collection<String>): Int {
        val keepNames = keepUrls.flatMap {
            listOf(cacheFile(it).name, legacyCacheFile(it).name)
        }.toSet()
        var deleted = 0
        cacheDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keepNames &&
                runCatching { file.delete() }.getOrDefault(false)
            ) deleted++
        }
        return deleted
    }
}

/**
 * GitHub raw 地址镜像兜底（v0.5.4 真机反馈：托管在 raw.githubusercontent.com
 * 的源在电视上失败，国内家庭网络常被墙或极慢；自有域名的源则正常）。
 * 把 raw 地址等价换成 jsDelivr CDN 地址：
 * raw.githubusercontent.com/{owner}/{repo}/{ref}/{path}
 *   -> cdn.jsdelivr.net/gh/{owner}/{repo}@{ref}/{path}（另备 fastly 节点）
 * github.com/{owner}/{repo}/raw|blob/{ref}/{path} 同样转换。
 * 纯函数，可单测；非 GitHub 地址原样返回单候选。
 */
object MirrorUrls {
    fun candidates(url: String): List<String> {
        val trimmed = url.trim()
        val parsed = runCatching { URL(trimmed) }.getOrNull() ?: return listOf(trimmed)
        // 地址 query 含 token/签名等敏感参数时不走 jsDelivr 镜像，
        // 避免把凭证泄露给第三方 CDN，只直连原地址；普通参数保留并带到镜像。
        // 按参数名精确匹配：子串匹配会误伤无辜参数（如 ?design=1 含 "sign"、
        // ?monkey=1 含 "key="），白白丢掉镜像兜底。
        val sensitiveQuery = parsed.query?.split('&')
            ?.any { param ->
                param.substringBefore('=').trim().lowercase(Locale.ROOT) in
                    setOf("token", "sign", "auth", "key", "apikey", "api_key",
                        "api-key", "access_token", "password", "secret", "session")
            } == true
        if (sensitiveQuery) return listOf(trimmed)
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

/**
 * 订阅源添加前预检（第4项）。
 *
 * 根因：原来三个添加入口（手动填地址 / 扫码推送 / 文件导入）只校验
 * 地址格式、上限 50 个与去重，拉取与解析全在添加后才由刷新做——
 * 坏源（域名不通、返回错误页/验证码页、空源、线路全死）先入库，
 * 用户要等刷新失败才知道，设置页还显示「已添加」。
 * 预检把「拉取→格式/条数→可播抽测→与现有版本比对」提前到入库前：
 * 任何一步失败都只报具体原因、不添加；全部通过才入库并刷新。
 *
 * 判定口径（避免误杀正常源）：
 * - 拉取失败：直接拒绝，原因用 FetchErrors.describe 讲清（DNS/超时/SSL 等）；
 * - 格式/条数：解析出 0 个频道即拒绝，并区分空源 / HTML 错误页 / 格式无法识别；
 * - 可播抽测：只抽 [PROBE_SAMPLE_SIZE] 条（首/中/末频道各取首条线路，
 *   覆盖不同分组），HTTP HEAD 不通再试 GET（有的源禁 HEAD）；
 *   只有「可测线路全部失败」才拒绝——单个死链在大型公开源里常见，
 *   全拒会误杀好源；部分失败只记警告随成功消息一起报；
 *   非 http(s) 线路（rtmp/rtsp 等）无法用 HTTP 抽测，计入跳过、不判死；
 *   域名无法解析（DNS 失败）不是“无法抽测”，是确定死链，记失败不记跳过，
 *   这样域名写错的源在添加时就会警告点名，不等播到才暴露；
 * - 版本比对：同一地址已有缓存时算 SHA-256，比对内容是否与缓存一致
 *   （一致即无更新）；再与已有订阅的缓存解析结果比对频道重合数，
 *   重合只提示、不拦截——重合源当备份是合法用法。
 * 预检是网络 IO，必须在 IO 线程跑（调用方用挂起函数，见 SettingsForm）。
 */
sealed class SourceCheckResult {
    /** 预检通过：[warnings] 为不拦截的提醒（部分线路抽测失败、无更新等） */
    data class Ok(
        val channelCount: Int,
        val lineCount: Int,
        val probeOk: Int,
        val probeFailed: Int,
        val probeSkipped: Int,
        val overlapCount: Int,
        val existingChannelCount: Int,
        val unchangedFromCache: Boolean,
        val warnings: List<String>
    ) : SourceCheckResult() {
        /** 成功消息：条数 + 抽测结果 + 比对结论，供设置页直接显示 */
        fun describe(): String = buildString {
            append("共 $channelCount 个频道、$lineCount 条线路")
            val probed = probeOk + probeFailed
            if (probed > 0) append("，可播抽测 $probeOk/$probed 通过")
            if (probeSkipped > 0) append("，$probeSkipped 条线路未抽测（非 http(s) 或内网地址）")
            if (unchangedFromCache) append("；内容与本地缓存版本一致，无更新")
            if (overlapCount > 0) append("；其中 $overlapCount 个频道已存在于其他订阅中")
            if (warnings.isNotEmpty()) append("。注意：${warnings.joinToString("；")}")
        }
    }

    /** 预检失败：[reason] 为具体原因，调用方原样提示、不添加 */
    data class Failed(val reason: String) : SourceCheckResult()
}

/** 单条线路抽测结果：Ok=通；Failed=明确不通；Skipped=无法用 HTTP 抽测 */
sealed class ProbeOutcome {
    object Ok : ProbeOutcome()
    data class Failed(val reason: String) : ProbeOutcome()
    data class Skipped(val reason: String) : ProbeOutcome()
}

object SourcePrecheck {
    /** 抽测采样数：首/中/末频道各取首条线路，覆盖不同分组 */
    const val PROBE_SAMPLE_SIZE = 3
    /** 单条线路抽测超时：HEAD+GET 各一次，总耗时有界，不拖添加流程 */
    private const val PROBE_TIMEOUT_MS = 5_000

    /** 格式/条数校验：返回拦截原因，null 表示通过 */
    fun formatProblem(text: String, result: ParseResult): String? {
        if (text.isBlank()) return "订阅内容为空"
        if (result.channels.isNotEmpty()) return null
        val head = text.trimStart()
        return when {
            head.startsWith("#EXTM3U") ->
                "订阅文件为空：含 #EXTM3U 但解析出 0 个频道"
            head.contains("<html", ignoreCase = true) ->
                "拉到的不是订阅文件，可能是网站错误页/验证码页（返回了 HTML）"
            else -> "格式无法识别：既不是 m3u（无 #EXTM3U/#EXTINF），" +
                "也不是「频道名,地址」文本格式"
        }
    }

    /** 抽测采样：首/中/末频道各取首条线路，去重；频道不足时有几取几 */
    fun sampleStreamUrls(channels: List<Channel>, size: Int = PROBE_SAMPLE_SIZE): List<String> {
        if (channels.isEmpty() || size <= 0) return emptyList()
        val picks = when {
            channels.size <= size -> channels.indices.toList()
            else -> (0 until size).map { (it * (channels.size - 1)) / (size - 1) }
        }
        return picks.mapNotNull { channels.getOrNull(it)?.lines?.firstOrNull()?.url }
            .map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }

    /**
     * 地址校验失败的抽测分类（纯逻辑）：DNS 解析失败与地址格式错误是确定
     * 死链，记 Failed（全死才拒、部分死只警告并点名域名，判定口径不变）；
     * 私有地址拒绝是安全策略不是源坏了，仍记跳过。
     */
    fun classifyValidationFailure(e: Throwable): ProbeOutcome = when (e) {
        is UnknownHostException -> ProbeOutcome.Failed("DNS 解析失败")
        is IllegalStateException -> {
            if (e.message?.contains("地址格式错误") == true) {
                ProbeOutcome.Failed("地址格式错误")
            } else {
                ProbeOutcome.Skipped("地址校验未通过，不抽测")
            }
        }
        else -> ProbeOutcome.Skipped("地址校验未通过，不抽测")
    }

    /** HTTP 状态码是否算通：2xx 正常，3xx 重定向（连接层默认跟随，见到即算通） */
    fun isOkHttpStatus(code: Int): Boolean = code in 200..399

    /**
     * 抽测单条线路（阻塞 IO，调用方放 IO 线程）：
     * 先 HEAD，HEAD 不被接受时再 GET（Range 只取 1 字节，不下载整条流）；
     * 任一方法通即算通。非 http(s) 线路无法用 HTTP 抽测，计入跳过。
     */
    fun probeStreamUrl(url: String): ProbeOutcome {
        val trimmed = url.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return ProbeOutcome.Skipped("非 http(s) 线路（$scheme），无法用 HTTP 抽测")
        }
        // 抽测只探公开地址：订阅内嵌的线路地址是订阅作者写的、不是用户填的，
        // 私有/解析到内网的地址不发请求（播放时同样会被拦截），记跳过不判死；
        // 否则恶意订阅可借“添加前抽测”让电视向内网发请求（SSRF）。
        // 但地址校验失败要分清：DNS 解析失败是确定死链（域名不存在，再试也
        // 不通），记 Failed 而不是跳过——否则域名写错的源（如把
        // ali-m-l.cztv.com 写成不存在的 ali-m-l-cztv.com）抽测时悄悄跳过、
        // 添加后才在播放失败卡里暴露；分类逻辑抽成纯函数便于单测。
        runCatching { Fetcher.validateTargetUrl(trimmed) }.onFailure { e ->
            return classifyValidationFailure(e)
        }
        var lastCode = -1
        var lastError: Exception? = null
        // 有的源禁 HEAD（如 405/403），HEAD 失败不直接判死，GET 再试一次
        for (method in listOf("HEAD", "GET")) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(trimmed).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = PROBE_TIMEOUT_MS
                    readTimeout = PROBE_TIMEOUT_MS
                    // 不跟随重定向：重定向目标不经过 validateTargetUrl，
                    // 恶意订阅可借 302 把抽测请求打到内网地址（SSRF）；
                    // 3xx 本身已算通（isOkHttpStatus 含 200..399），
                    // 不跟随也不影响“线路可达”的判定，真正播放入口
                    // Fetcher.fetchOnce 是手动逐跳校验后才跟随的。
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "RynPlayer/1.0")
                    if (method == "GET") setRequestProperty("Range", "bytes=0-0")
                }
                val code = conn.responseCode
                runCatching { conn.inputStream?.close() }
                if (isOkHttpStatus(code)) return ProbeOutcome.Ok
                lastCode = code
            } catch (e: Exception) {
                lastError = e
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        return if (lastCode > 0) ProbeOutcome.Failed("HTTP $lastCode")
        else ProbeOutcome.Failed(FetchErrors.describe(lastError ?: IllegalStateException("抽测失败")))
    }

    /** 远程订阅预检：拉取 → 格式/条数 → 抽测 → 版本比对 */
    suspend fun checkRemote(url: String, userAgent: String, store: Store): SourceCheckResult {
        val text = try {
            // 手动添加的源与刷新时一致放行私有地址（家里 NAS/局域网源合法）；
            // 拉取本身走 Fetcher 的镜像兜底与总时限（30 秒），不会无限挂起
            withContext(Dispatchers.IO) { Fetcher.fetchText(url, userAgent, allowPrivate = true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SourceCheckResult.Failed("拉取订阅失败：${FetchErrors.describe(e)}")
        }
        val cached = runCatching { withContext(Dispatchers.IO) { store.readCache(url) } }.getOrNull()
        val result = checkText(text, store, cachedText = cached)
        // 预检通过就把刚拉到的全文写进订阅缓存：入库后 refresh() 先从缓存出频道，
        // 不用等网络再拉一次才有画面（refresh 仍会联网拉一次拿更新，只是不卡首屏）。
        // 写缓存自带内容校验（writeCache 防毒化），格式有问题的文本不会覆盖好缓存
        if (result is SourceCheckResult.Ok) {
            runCatching { withContext(Dispatchers.IO) { store.writeCache(url, text) } }
        }
        return result
    }

    /** 本地文件订阅预检：内容已在手里，只做格式/条数 → 抽测（无缓存可比对） */
    suspend fun checkLocal(text: String, store: Store): SourceCheckResult =
        checkText(text, store, cachedText = null)

    private suspend fun checkText(
        text: String,
        store: Store,
        cachedText: String?
    ): SourceCheckResult {
        val result = withContext(Dispatchers.Default) { PlaylistParser.parse(text) }
        formatProblem(text, result)?.let { return SourceCheckResult.Failed(it) }
        val unchanged = cachedText != null && sha256Hex(cachedText) == sha256Hex(text)
        val (overlap, existingTotal) = withContext(Dispatchers.Default) {
            overlapWithExisting(store, result.channels)
        }
        val samples = sampleStreamUrls(result.channels)
        val outcomes = withContext(Dispatchers.IO) {
            samples.map { it to probeStreamUrl(it) }
        }
        val probeOk = outcomes.count { it.second is ProbeOutcome.Ok }
        val failed = outcomes.filter { it.second is ProbeOutcome.Failed }
        val probeSkipped = outcomes.count { it.second is ProbeOutcome.Skipped }
        val warnings = mutableListOf<String>()
        if (unchanged) warnings += "内容与本地缓存版本一致，无更新"
        if (overlap > 0 && overlap == result.channels.size) {
            warnings += "全部频道均已存在于其他订阅中"
        }
        if (failed.isNotEmpty()) {
            val detail = failed.joinToString("；") { (u, o) ->
                "${hostOf(u)}：${(o as ProbeOutcome.Failed).reason}"
            }
            if (probeOk == 0 && probeSkipped == 0) {
                // 可测线路全死：源大概率已失效或当前网络无法访问，拒绝添加
                return SourceCheckResult.Failed("可播抽测全部失败（${samples.size} 条线路）：$detail")
            }
            warnings += "抽测 ${failed.size} 条线路不通：$detail"
        }
        if (samples.isEmpty()) warnings += "没有可抽测的线路"
        return SourceCheckResult.Ok(
            channelCount = result.channels.size,
            lineCount = result.channels.sumOf { it.lines.size },
            probeOk = probeOk,
            probeFailed = failed.size,
            probeSkipped = probeSkipped,
            overlapCount = overlap,
            existingChannelCount = existingTotal,
            unchangedFromCache = unchanged,
            warnings = warnings
        )
    }

    /**
     * 与现有版本比对：解析各已有订阅的缓存（本地源读文件），
     * 算新源频道 key 已存在多少、已有订阅共多少频道；任一源缓存损坏只跳过该源。
     */
    private fun overlapWithExisting(store: Store, newChannels: List<Channel>): Pair<Int, Int> {
        val newKeys = newChannels.map { it.key }.toSet()
        val existingKeys = mutableSetOf<String>()
        for (src in runCatching { store.loadSources() }.getOrDefault(emptyList())) {
            runCatching {
                val text = if (store.isLocalSource(src.url)) store.readLocalSource(src.url)
                else store.readCache(src.url)
                if (text != null) {
                    PlaylistParser.parse(text).channels.mapTo(existingKeys) { it.key }
                }
            }
        }
        return (newKeys intersect existingKeys).size to existingKeys.size
    }

    private fun hostOf(url: String): String =
        runCatching { URL(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: url.take(60)

    /** 与 Store 内部同款 SHA-256（Store.sha256Hex 是私有的，这里单独立一份） */
    private fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xFF) }
}

object Fetcher {
    // 单次尝试超时：有镜像时原地址不必久等，失败尽快切镜像；
    // 无镜像时对超时/IO 错误重试一次。总时长有界，不会无限挂起。
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000
    // 整体总时限：镜像逐个试+重定向+慢读也不能无限拖（单次超时只是分段上限）
    private const val TOTAL_DEADLINE_MS = 30_000L
    // 每候选子预算下限：第一个候选（常为被墙的原地址）不能吃掉全部总时限，
    // 必须给后续镜像留时间
    private const val MIN_CANDIDATE_BUDGET_MS = 6_000L
    private const val MAX_BYTES = 30 * 1024 * 1024

    /**
     * 拉取订阅文本。allowPrivate=false（默认）：严格模式，订阅带来的地址只许公网，
     * 字面私有 IP 与解析到私有 IP 的域名（DNS 重绑定）一律拒绝；
     * allowPrivate=true：用户手动添加的源放行私有地址（家里 NAS/局域网源是合法用法），
     * 调用方须在手动添加入口传 true 并向用户提示。本地文件源不走网络，不受此限。
     */
    fun fetchText(
        url: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap(),
        allowPrivate: Boolean = false
    ): String {
        val result = fetchBytesWithFallback(url, userAgent, headers, allowPrivate)
        return decodeTextBytes(result.bytes, result.contentType)
    }

    /** 带自定义请求头的拉取（如更新检查的 Accept: application/vnd.github+json） */
    fun fetchTextWithHeaders(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        allowPrivate: Boolean = false
    ): String = fetchText(url, userAgent, headers, allowPrivate)

    /** 拉取 EPG 原文（解压后文本），供解析与本地缓存共用；同样走镜像兜底 */
    fun fetchEpgText(
        url: String,
        userAgent: String,
        allowPrivate: Boolean = false
    ): String {
        val result = fetchBytesWithFallback(url, userAgent, emptyMap(), allowPrivate)
        return decodeTextBytes(result.bytes, result.contentType)
    }

    /**
     * 拉取 EPG 原始字节（已解压、未转码）：直接喂 XML 解析器，
     * 由解析器按 XML 声明的 encoding 解码，GBK 声明的 EPG 不会乱码。
     * allowPrivate=false（默认）时拒绝私有地址（自动采用的 EPG 用）；手动地址传 true 放行。
     */
    fun fetchEpgBytes(
        url: String,
        userAgent: String,
        allowPrivate: Boolean = false
    ): ByteArray {
        if (!allowPrivate && !UrlSafety.isPublicHttpUrl(url)) {
            throw IllegalStateException("EPG 地址指向私有网络，已拒绝自动拉取")
        }
        return fetchBytesWithFallback(url, userAgent, emptyMap(), allowPrivate).bytes
    }

    /** 拉取并直接解析 EPG（原始字节喂解析器） */
    fun fetchEpgData(
        url: String,
        userAgent: String,
        allowPrivate: Boolean = false
    ): EpgData =
        EpgParser.parse(ByteArrayInputStream(fetchEpgBytes(url, userAgent, allowPrivate)))

    /**
     * 播放/回看/台标地址的目标校验入口（供播放器、回看构造、图片加载等
     * 不走 Fetcher 拉取的调用方统一校验）：默认严格模式，域名解析到私有 IP
     * 即拒绝（DNS 重绑定防护）；用户手动填写的地址调用方传 allowPrivate=true。
     * 只做校验不发请求，抛 IllegalStateException/UnknownHostException 说明拒绝原因。
     */
    fun validateTargetUrl(url: String, allowPrivate: Boolean = false) {
        checkTargetPublic(url, allowPrivate)
    }

    /**
     * 目标地址公网校验：字面私有 IP 直接拒绝；域名解析后逐个地址校验，
     * 任一解析地址私有即拒绝（防 DNS 重绑定：首次解析公网、连接时解析内网）。
     * allowPrivate=true 时跳过全部校验（手动地址）。注意：解析结果只在校验
     * 瞬间有效，连接层仍可能再次解析，属 TOCTOU 残留风险，已在注释中明示，
     * 彻底防住需连接层按校验过的 IP 直连，本文件不改连接层实现。
     * 换台时同域名反复 InetAddress.getAllByName 会拖慢起播、弱网下还可能
     * 超时误判：只缓存“通过”的结论 60 秒，解析到私有地址的拒绝不缓存，
     * 下次换台重新解析；DNS 解析失败（UnknownHostException）单独记 10 秒
     * 否定缓存——同一坏域名多频道共用时，每次换台都在主线程重新解析，
     * 弱网下解析器还可能挂数秒，10 秒到期重查，DNS 恢复后最多晚 10 秒发现。
     */
    private val targetCheckCache =
        java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val TARGET_CHECK_CACHE_TTL_MS = 60_000L
    private val targetCheckFailureCache =
        java.util.concurrent.ConcurrentHashMap<String, Long>()
    private const val TARGET_CHECK_FAILURE_TTL_MS = 10_000L

    /** DNS 解析单次上限（毫秒）：主线程预检挂死的上界，见 checkTargetPublic */
    private const val DNS_LOOKUP_TIMEOUT_MS = 2_000L
    /** DNS 解析线程池：daemon 线程，解析本身不可中断、超时后线程可能
     * 滞留至系统返回，不阻塞进程退出；cached 池按需建线程，超时滞留量小 */
    private val dnsExecutor = java.util.concurrent.Executors.newCachedThreadPool { r ->
        Thread(r, "ryn-dns").apply { isDaemon = true }
    }

    /**
     * 带超时的域名解析：2 秒内返回解析结果；超时返回 null（未知，调用方放行）；
     * 解析立即失败（UnknownHostException 等）原样抛出，调用方按失败处理；
     * 调用线程被中断时恢复中断标志并按未知返回 null。
     */
    private fun resolveHostWithTimeout(host: String): Array<InetAddress>? {
        val future = dnsExecutor.submit<Array<InetAddress>> { InetAddress.getAllByName(host) }
        return try {
            future.get(DNS_LOOKUP_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            null
        } catch (e: java.util.concurrent.ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun checkTargetPublic(url: String, allowPrivate: Boolean) {
        if (allowPrivate) return
        val trimmed = url.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return // 非 http(s) 不在此校验
        val host = runCatching { URL(trimmed).host }.getOrNull()
            ?.lowercase(Locale.ROOT)?.trim('[', ']')?.trimEnd('.')
            ?: throw IllegalStateException("地址格式错误，已拒绝：$trimmed")
        if (!UrlSafety.isPublicHttpUrl(trimmed)) {
            throw IllegalStateException("地址指向私有网络，已拒绝：$host")
        }
        if (UrlSafety.isLiteralIp(host)) return // 字面 IP 上一步已校验
        // 同域名 60 秒内已校验通过：跳过重复 DNS 解析，换台不重复做昂贵预检
        val cachedAt = targetCheckCache[host]
        if (cachedAt != null &&
            System.currentTimeMillis() - cachedAt < TARGET_CHECK_CACHE_TTL_MS
        ) return
        // 10 秒内刚 DNS 失败过：直接按失败处理，不在主线程重复解析
        // （起播仍按失败原因切线/报错，提示与重查时一致）
        val failedAt = targetCheckFailureCache[host]
        if (failedAt != null &&
            System.currentTimeMillis() - failedAt < TARGET_CHECK_FAILURE_TTL_MS
        ) throw UnknownHostException("DNS 解析失败：$host")
        // 解析带 2 秒上限：起播预检在主线程调这里，DNS 服务器无响应时
        // getAllByName 会挂数秒、界面冻结且起播超时计时还没开始；
        // 超时按“未知”放行（不记失败缓存、不拒绝），播放器在后台线程
        // 还会再解析，失败走正常 onPlayerError/起播超时/自动切线。
        // 立即返回的 DNS 失败仍记 10 秒否定缓存并抛错，保留现有归因。
        val addresses = try {
            resolveHostWithTimeout(host)
        } catch (e: UnknownHostException) {
            targetCheckFailureCache[host] = System.currentTimeMillis()
            throw UnknownHostException("DNS 解析失败：$host")
        } ?: return
        if (addresses.any { UrlSafety.isPrivateAddress(it) }) {
            throw IllegalStateException("域名解析到私有地址，已拒绝（DNS 重绑定防护）：$host")
        }
        // 结论缓存只增不减：恶意订阅带大量不同域名会无限膨胀；
        // 超限清空重查，代价只是下次换台多一次 DNS 解析
        if (targetCheckCache.size > 1000) targetCheckCache.clear()
        targetCheckFailureCache.remove(host)
        targetCheckCache[host] = System.currentTimeMillis()
    }

    /**
     * 自动 EPG 多地址轮试：按声明顺序逐个拉取，首个解析出节目（>0）的胜出，
     * 私有地址直接跳过。返回 (胜出地址, EPG 数据)；全部失败抛最后一个错误。
     */
    /** 解析已缓存的 EPG 文本：文本已是解码后的 Unicode，声明里的旧 encoding 改为 UTF-8 防误读 */
    fun parseEpgText(text: String): EpgData {
        val normalized = Regex(
            """(<\?xml[^>]*encoding\s*=\s*["'])[^"']*(["'])""", RegexOption.IGNORE_CASE
        ).replace(text) { "${it.groupValues[1]}UTF-8${it.groupValues[2]}" }
        return EpgParser.parse(normalized.byteInputStream(Charsets.UTF_8))
    }

    /** 解析 EPG 原始字节（解析器按 XML 声明解码） */
    fun parseEpgBytes(bytes: ByteArray): EpgData =
        EpgParser.parse(ByteArrayInputStream(bytes))

    private data class FetchResult(val bytes: ByteArray, val contentType: String?)

    private fun fetchBytesWithFallback(
        url: String,
        userAgent: String,
        headers: Map<String, String>,
        allowPrivate: Boolean = false
    ): FetchResult {
        val trimmed = url.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            throw IllegalStateException("只支持 http/https 地址")
        }
        val candidates = MirrorUrls.candidates(trimmed)
        val attempts = if (candidates.size > 1) candidates else listOf(trimmed, trimmed)
        var lastError: Exception? = null
        val triedHosts = mutableListOf<String>()
        val deadline = System.currentTimeMillis() + TOTAL_DEADLINE_MS
        for ((index, candidate) in attempts.withIndex()) {
            val now = System.currentTimeMillis()
            if (now >= deadline) {
                lastError = SocketTimeoutException("拉取超过总时限")
                break
            }
            // 每候选子预算：剩余总时限按剩余候选均分（不低于下限、不超过总截止），
            // 原地址挂死时到点切镜像，不把镜像的时间吃光
            val remainingAttempts = attempts.size - index
            val fairShare = (deadline - now) / remainingAttempts
            val candidateDeadline = minOf(
                deadline,
                now + maxOf(MIN_CANDIDATE_BUDGET_MS, fairShare)
            )
            val host = runCatching { URL(candidate).host }.getOrDefault(candidate)
            if (host !in triedHosts) triedHosts += host
            try {
                return fetchOnce(candidate, userAgent, headers, candidateDeadline, allowPrivate)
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
        deadline: Long = Long.MAX_VALUE,
        allowPrivate: Boolean = false
    ): FetchResult {
        fun checkDeadline() {
            if (System.currentTimeMillis() >= deadline) {
                throw SocketTimeoutException("拉取超过总时限")
            }
        }
        // 手动跟随重定向（最多 5 次）：HttpURLConnection 不跟 http↔https 跨协议跳转。
        // 每一跳打开连接前都校验解析 IP：重定向到私有地址/解析到内网的域名
        // （DNS 重绑定）直接拒绝，不等读到响应体。
        var current = encodeUrlForFetch(url)
        var currentHeaders = sanitizeHeadersForTarget(headers, current)
        checkTargetPublic(current, allowPrivate)
        var conn = open(current, userAgent, currentHeaders, deadline)
        var redirects = 0
        val visited = mutableSetOf(current)
        while (true) {
            checkDeadline()
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || ++redirects > 5) {
                    throw HttpStatusException(code)
                }
                val next = URL(URL(current), encodeUrlForFetch(location.trim()))
                // 重定向只许 http/https，防跳到 file 等协议
                if (next.protocol != "http" && next.protocol != "https") {
                    throw IllegalStateException("重定向到不支持的协议：${next.protocol}")
                }
                val nextUrl = next.toString()
                if (!visited.add(nextUrl)) {
                    throw IllegalStateException("重定向循环")
                }
                // 跨 host 跳转只保留 UA，不把 Referer/Cookie 等自定义头带给第三方
                if (!next.host.equals(URL(current).host, ignoreCase = true)) {
                    currentHeaders = emptyMap()
                }
                current = nextUrl
                // 重定向后的新目标同样先校验解析 IP 再连接
                checkTargetPublic(current, allowPrivate)
                conn = open(current, userAgent, currentHeaders, deadline)
                continue
            }
            break
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpStatusException(code)
            val raw = readCapped(conn.inputStream, deadline)
            if (raw.isEmpty()) throw IllegalStateException("服务器返回空内容")
            val bytes = decompress(raw, conn.contentEncoding, current)
            if (bytes.isEmpty()) throw IllegalStateException("服务器返回空内容")
            return FetchResult(bytes, conn.contentType)
        } finally {
            conn.disconnect()
        }
    }

    /** 限长读取：误填大文件/直播流地址时不 OOM（订阅/EPG 上限 30MB） */
    private fun readCapped(stream: InputStream, deadline: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        stream.use { input ->
            while (true) {
                if (System.currentTimeMillis() >= deadline) {
                    throw SocketTimeoutException("拉取超过总时限")
                }
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_BYTES) {
                    throw IllegalStateException("内容过大（超过 30MB），请检查地址是否正确")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    /**
     * gzip/deflate 容错解压：按魔数识别（不只信 Content-Encoding），
     * 服务器声明了压缩却发了明文、或 .gz 地址实际是明文时原样返回明文；
     * 解压后同样限长防 zip 炸弹。全部解压方式失败才抛错（明文兜底优先）。
     */
    fun decompress(raw: ByteArray, encoding: String?, url: String): ByteArray {
        val isGzipMagic = raw.size >= 2 && raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte()
        val isZlibMagic = raw.size >= 2 && raw[0] == 0x78.toByte()
        val declared = encoding?.lowercase(Locale.ROOT).orEmpty()
        val looksCompressed = isGzipMagic || isZlibMagic ||
            declared.contains("gzip") || declared.contains("deflate") ||
            url.substringBefore('?').endsWith(".gz", true)
        if (!looksCompressed) return raw
        val attempts: List<() -> InputStream> = when {
            isGzipMagic -> listOf({ GZIPInputStream(ByteArrayInputStream(raw)) })
            isZlibMagic -> listOf(
                { InflaterInputStream(ByteArrayInputStream(raw)) },
                { InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)) }
            )
            else -> listOf(
                { GZIPInputStream(ByteArrayInputStream(raw)) },
                { InflaterInputStream(ByteArrayInputStream(raw)) },
                { InflaterInputStream(ByteArrayInputStream(raw), Inflater(true)) }
            )
        }
        for (openStream in attempts) {
            val decoded = runCatching {
                openStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) {
                            throw IllegalStateException("内容过大（超过 30MB），请检查地址是否正确")
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            }.getOrNull()
            if (decoded != null && decoded.isNotEmpty()) return decoded
        }
        // 声明压缩但实际是明文（或压缩损坏）：明文兜底，交给上层解析校验
        return raw
    }

    /**
     * 文本解码顺序：BOM → Content-Type charset → XML 声明 encoding →
     * UTF-8 严格解码 → 启发式回退（见下）。
     * 启发式回退：UTF-8 严格失败不再整文件重解为 GBK（整文件重解会把原文
     * 已是 UTF-8 的中文段也搅成乱码）。先用 REPLACE 解一次 UTF-8：坏字节
     * 很少（替换符 <2%）时原文就是 UTF-8、只是个别字节损坏，直接保留
     * REPLACE 结果；否则再试 GBK 严格解码，取两者中可打印中文占比更高者，
     * GBK 不占优时仍保留 UTF-8 的 REPLACE 结果。
     */
    fun decodeTextBytes(bytes: ByteArray, contentType: String?): String {
        if (bytes.isEmpty()) return ""
        // BOM 优先
        when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // Content-Type 声明的 charset（GBK/GB2312 统一按 GB18030 解，兼容超集）
        val declared = contentType?.let {
            Regex("""charset\s*=\s*"?([^";\s]+)""", RegexOption.IGNORE_CASE)
                .find(it)?.groupValues?.get(1)
        } ?: xmlDeclaredEncoding(bytes)
        if (!declared.isNullOrBlank()) {
            charsetFor(declared)?.let { charset ->
                decodeStrict(bytes, charset)?.let { return it }
                // 声明与实际不符时不硬套，继续走 UTF-8/GBK 探测
            }
        }
        decodeStrict(bytes, Charsets.UTF_8)?.let { return it }
        // UTF-8 严格失败：启发式判定，不整文件重解
        val utf8Lossy = decodeWithReplace(bytes, Charsets.UTF_8)
        val replacementRatio =
            utf8Lossy.count { it == '\uFFFD' }.toDouble() / maxOf(utf8Lossy.length, 1)
        if (replacementRatio < 0.02) return utf8Lossy
        val gbk = runCatching {
            decodeStrict(bytes, Charset.forName("GB18030"))
        }.getOrNull()
        if (gbk != null && chinesePrintableRatio(gbk) >= chinesePrintableRatio(utf8Lossy)) {
            return gbk
        }
        return utf8Lossy
    }

    /** REPLACE 容错解码：坏字节/不可映射字符用 U+FFFD 替换，不抛错、不丢其余内容 */
    private fun decodeWithReplace(bytes: ByteArray, charset: Charset): String = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrDefault(String(bytes, Charsets.UTF_8))

    /**
     * 可打印中文占比：CJK 字符数 / 全部非空白字符数。
     * GBK 与 UTF-8 容错结果二选一时用：中文占比高者更可能是正确解码。
     */
    private fun chinesePrintableRatio(text: String): Double {
        var total = 0
        var cjk = 0
        for (ch in text) {
            if (ch.isWhitespace() || ch == '\uFFFD') continue
            total++
            if (ch in '\u4E00'..'\u9FFF' || ch in '\u3400'..'\u4DBF' ||
                ch in '\uF900'..'\uFAFF'
            ) cjk++
        }
        return if (total == 0) 0.0 else cjk.toDouble() / total
    }

    private fun charsetFor(name: String): Charset? {
        val normalized = name.trim().lowercase(Locale.ROOT)
        val mapped = when (normalized) {
            "gbk", "gb2312", "gb_2312", "gb-2312", "x-gbk", "cp936", "ms936" -> "GB18030"
            "utf8" -> "UTF-8"
            else -> name
        }
        return runCatching { Charset.forName(mapped) }.getOrNull()
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = runCatching {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    /** 从 XML 声明里取 encoding（只看头部 256 字节的 ASCII 部分） */
    private fun xmlDeclaredEncoding(bytes: ByteArray): String? {
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.US_ASCII)
        if (!head.trimStart().startsWith("<?xml")) return null
        return Regex("""encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(head)?.groupValues?.get(1)
    }

    /**
     * URL 中文/特殊字符编码：路径与查询串里的非 ASCII、空格等百分号编码，
     * 已有 %XX 不重复编码；主机名中文走 IDN 转 punycode。
     * 订阅地址常含中文路径，不编码 HttpURLConnection 会直接抛错或发乱码。
     */
    fun encodeUrlForFetch(url: String): String {
        val trimmed = url.trim()
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return encodeUrlPart(trimmed)
        val rest = trimmed.substring(schemeEnd + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        val tail = rest.substring(authorityEnd)
        // authority 可能是 user:pass@host:port，只对 host 做 IDN
        val atIndex = authority.lastIndexOf('@')
        val userInfo = if (atIndex >= 0) authority.substring(0, atIndex + 1) else ""
        val hostPort = authority.substring(atIndex + 1)
        val colonIndex = hostPort.lastIndexOf(':')
        val host = if (colonIndex > 0 && hostPort.substring(colonIndex + 1)
                .all { it.isDigit() }
        ) hostPort.substring(0, colonIndex) else hostPort
        val port = if (host.length < hostPort.length) hostPort.substring(host.length) else ""
        val asciiHost = if (host.any { it.code > 127 }) {
            runCatching { IDN.toASCII(host) }.getOrDefault(host)
        } else host
        return trimmed.substring(0, schemeEnd + 3) + userInfo + asciiHost + port +
            encodeUrlPart(tail)
    }

    private fun encodeUrlPart(part: String): String {
        val sb = StringBuilder(part.length)
        var i = 0
        while (i < part.length) {
            val c = part[i]
            when {
                // 已有合法 %XX 保留，不双重编码
                c == '%' && i + 2 < part.length &&
                    part[i + 1].isHexDigit() && part[i + 2].isHexDigit() -> {
                    sb.append(part, i, i + 3)
                    i += 3
                }
                c.code in 33..126 && c !in "<>\"{}|\\^`" -> {
                    sb.append(c)
                    i++
                }
                else -> {
                    // 按 UTF-8 字节百分号编码（空格、中文、控制字符等）
                    for (b in c.toString().toByteArray(Charsets.UTF_8)) {
                        sb.append('%')
                        sb.append("%02X".format(Locale.ROOT, b.toInt() and 0xFF))
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    /** 请求头按目标地址收敛：Referer 跨域只留 origin（防路径/query 泄露） */
    private fun sanitizeHeadersForTarget(
        headers: Map<String, String>,
        targetUrl: String
    ): Map<String, String> {
        if (headers.isEmpty()) return headers
        return headers.mapValues { (name, value) ->
            if (name.equals("Referer", true) || name.equals("Referrer", true)) {
                UrlSafety.sanitizeRefererForTarget(value, targetUrl)
            } else value
        }
    }

    private fun open(
        url: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap(),
        deadline: Long = Long.MAX_VALUE
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        // 连接/读取超时不超过本候选子预算剩余时间
        val remaining = (deadline - System.currentTimeMillis())
            .coerceIn(1_000L, Int.MAX_VALUE.toLong()).toInt()
        conn.connectTimeout = minOf(CONNECT_TIMEOUT_MS, remaining)
        conn.readTimeout = minOf(READ_TIMEOUT_MS, remaining)
        conn.instanceFollowRedirects = false // 重定向在 fetchOnce 手动跟随（支持跨协议）
        conn.setRequestProperty("User-Agent", userAgent)
        conn.setRequestProperty("Accept-Encoding", "gzip, deflate")
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        return conn
    }
}
