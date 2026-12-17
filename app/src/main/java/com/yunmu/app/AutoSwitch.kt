package com.yunmu.app

/**
 * 自动切换线路的纯逻辑（阈值与选线），不依赖 Android，便于单元测试。
 * AppState 负责计时与执行，这里只做判断。
 */
object AutoSwitchPolicy {
    /** 起播超时：切台/切线路后这么久还没出画面（未 READY），自动换下一线路 */
    const val STARTUP_TIMEOUT_MS = 10_000L

    /** 持续缓冲超过这么久视为卡顿 */
    const val STALL_BUFFER_MS = 8_000L

    /** 反复缓冲判定窗口 */
    const val REPEAT_WINDOW_MS = 30_000L

    /** 窗口内缓冲达到这么多次视为不稳定 */
    const val REPEAT_COUNT = 3

    /** 卡顿触发切换后的冷却期：期内不再因卡顿切换，避免来回跳 */
    const val COOLDOWN_MS = 15_000L

    /** 稳定播放这么久才把当前线路记为「好线路」 */
    const val STABLE_RECORD_MS = 30_000L

    /**
     * 从当前线路之后环形找下一条还没试过的线路。
     * 全部试过返回 null（停在失败卡片，不再自动切换）。
     */
    fun nextUntriedLine(current: Int, total: Int, tried: Set<Int>): Int? {
        if (total <= 1) return null
        for (step in 1 until total) {
            val candidate = (current + step) % total
            if (candidate !in tried) return candidate
        }
        return null
    }

    /** 最近窗口内的缓冲次数是否达到反复缓冲阈值 */
    fun isRepeatBuffering(bufferStarts: List<Long>, now: Long): Boolean =
        bufferStarts.count { now - it in 0..REPEAT_WINDOW_MS } >= REPEAT_COUNT

    /** 距上次卡顿切换是否还在冷却期内（lastSwitchAt<=0 表示从未切换） */
    fun inCooldown(lastSwitchAt: Long, now: Long): Boolean =
        lastSwitchAt > 0 && now - lastSwitchAt in 0 until COOLDOWN_MS

    /** 冷却剩余毫秒（已过冷却返回 0） */
    fun cooldownRemainingMs(lastSwitchAt: Long, now: Long): Long =
        if (inCooldown(lastSwitchAt, now)) COOLDOWN_MS - (now - lastSwitchAt) else 0L
}

/**
 * 播放地址格式推断（v0.5.4 真机「一直播放失败」审计）：
 * 很多直播地址没有 .m3u8 后缀（如芒果 TV 的 .../HNWS... 路径，实测为 HLS），
 * MediaItem 不设 mimeType 时 ExoPlayer 按后缀推断会误判为普通文件流而解析失败。
 * 规则：.m3u8→HLS、.mpd→DASH、.ts/.mp4/.mkv 等→普通流（null 交给推断）、
 * http(s) 无后缀→按 HLS 试（IPTV 无后缀地址绝大多数是 HLS 播放列表）；
 * 解析失败时 AppState 会再以普通流重试一次兜底。
 * 返回 Media3 MimeTypes 常量值字符串，null 表示不指定。
 */
object PlaybackUrls {
    const val MIME_HLS = "application/x-mpegURL"
    const val MIME_DASH = "application/dash+xml"
    const val MIME_SMOOTH_STREAMING = "application/vnd.ms-sstr+xml"

    /** 地址 scheme（小写，无 scheme 返回空串） */
    fun schemeOf(url: String): String =
        url.trim().substringBefore("://", "").lowercase()

    fun isRtsp(url: String): Boolean = schemeOf(url) in setOf("rtsp", "rtsps")

    fun isRtmp(url: String): Boolean = schemeOf(url) in setOf("rtmp", "rtmps")

    /** 是否需要 RTSP 数据源（rtsp/rtsps，含 TLS 的 rtsps） */
    fun needsRtspDataSource(url: String): Boolean = isRtsp(url)

    /** 是否需要 RTMP 数据源（rtmp/rtmps） */
    fun needsRtmpDataSource(url: String): Boolean = isRtmp(url)

    /** 是否为 http(s) 地址 */
    fun isHttp(url: String): Boolean = schemeOf(url) in setOf("http", "https")

    fun mimeType(url: String): String? = mimeCandidates(url).firstOrNull()

    /**
     * mime 候选链：按可能性排序的 mimeType 尝试顺序（null = 不指定、交给播放器推断/普通流）。
     * 调用方起播失败时依次换下一个候选重试，而不是只试一个：
     * - 明确后缀（.m3u8/.mpd/.ism）：该格式在前，普通流兜底；
     * - 普通流后缀（.ts/.mp4 等）：普通流在前，不再误试 HLS；
     * - http(s) 无后缀：HLS 在前（IPTV 多数如此），普通流兜底；
     * - rtsp/rtsps/rtmp/rtmps/udp/rtp：只给 null（走对应数据源，不设 mime）。
     */
    fun mimeCandidates(url: String): List<String?> {
        val lower = url.trim().lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            isRtsp(url) || isRtmp(url) ||
                lower.startsWith("udp://") || lower.startsWith("rtp://") -> listOf(null)
            path.endsWith(".m3u8") || path.endsWith(".m3u") ||
                path.contains(".m3u8/") -> listOf(MIME_HLS, null)
            path.endsWith(".mpd") || path.contains(".mpd/") -> listOf(MIME_DASH, null)
            path.endsWith(".ism") || path.endsWith(".isml") ||
                path.contains(".ism/") || path.contains(".isml/") ||
                path.endsWith("/manifest") -> listOf(MIME_SMOOTH_STREAMING, MIME_HLS, null)
            path.endsWith(".ts") || path.endsWith(".mp4") || path.endsWith(".mkv") ||
                path.endsWith(".flv") || path.endsWith(".mov") || path.endsWith(".mp3") ||
                path.endsWith(".aac") || path.endsWith(".webm") ||
                path.endsWith(".avi") -> listOf(null)
            isHttp(url) -> listOf(MIME_HLS, null)
            else -> listOf(null)
        }
    }

    /** 播放前编码地址中的中文/空格等字符（与订阅拉取同一套编码规则） */
    fun encodedUrl(url: String): String = Fetcher.encodeUrlForFetch(url.trim())

    /** 地址的域名（失败提示/日志用，不带路径与参数） */
    fun hostOf(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: "未知服务器"
}
