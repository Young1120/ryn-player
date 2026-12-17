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
 * 加载错误重试策略（起播与播放中分片刷新区别对待）：
 * 起播 fast-fail：还没出过画面就加载失败，不在单条线路上重试耗时间，
 * 立刻报错走自动切线；播放中分片刷新失败则多给几次重试（网络抖动常见），
 * 指数退避封顶 5 秒。AppState 的 fastFailPolicy 接线时按 hasBeenReady
 * 取 maxRetries/retryDelayMsFor，不要起播与播放中用同一重试次数。
 */
object LoadErrorPolicy {
    /** 起播最大重试次数：0 次，失败即切线/报错 */
    const val STARTUP_MAX_RETRIES = 0

    /** 播放中分片刷新最大重试次数 */
    const val IN_PLAY_MAX_RETRIES = 3

    /** 播放中重试基础延迟 1 秒，指数退避 */
    const val IN_PLAY_BASE_DELAY_MS = 1_000L

    /** 播放中重试延迟封顶 5 秒 */
    const val IN_PLAY_MAX_DELAY_MS = 5_000L

    /** 该状态下的最大重试次数（hasBeenReady=false 即起播） */
    fun maxRetries(hasBeenReady: Boolean): Int =
        if (hasBeenReady) IN_PLAY_MAX_RETRIES else STARTUP_MAX_RETRIES

    /**
     * 第 errorCount 次失败后的重试延迟：起播 0（不重试）；
     * 播放中 1s/2s/4s 指数退避、封顶 5s。errorCount 从 0 计。
     */
    fun retryDelayMsFor(errorCount: Int, hasBeenReady: Boolean): Long {
        if (!hasBeenReady) return 0L
        var delay = IN_PLAY_BASE_DELAY_MS
        repeat(errorCount.coerceAtLeast(0)) {
            delay = minOf(delay * 2, IN_PLAY_MAX_DELAY_MS)
        }
        return delay
    }
}

/**
 * 直播窗口过期（BEHIND_LIVE_WINDOW）处理策略：
 * 同线 seek 到直播边缘重同步，不换线（换线也解决不了窗口问题）；
 * 重同步带退避、超限才切线/报错；点播型 HLS 不走这套逻辑；
 * 重同步期间起播超时计时暂停（否则重同步本身会被起播超时打断切线）。
 * AppState 接线：onPlayerError 的重同步分支按 shouldResync 判定、
 * 用 resyncBackoffMs(attempt) 延迟重试，重同步期间取消/暂停 startupJob。
 */
object LiveWindowPolicy {
    /** 同线重同步最多次数，超限才切线/报错 */
    const val MAX_RESYNC_ATTEMPTS = 3

    /** 直播窗口过短阈值：窗口小于 10 秒时 behind-live 几乎必然，
     * 应先重同步而非切线（切线换到同样短窗口的源也一样过期） */
    const val MIN_LIVE_WINDOW_MS = 10_000L

    /** 第 attempt 次重同步前的退避（attempt 从 0 计）：0s/2s/5s */
    fun resyncBackoffMs(attempt: Int): Long = when (attempt.coerceAtLeast(0)) {
        0 -> 0L
        1 -> 2_000L
        else -> 5_000L
    }

    /**
     * 是否按直播窗口过期走同线重同步：回看与点播型 HLS 不参与
     * （点播没有直播窗口，BEHIND_LIVE_WINDOW 在其上是误报）；
     * 重同步次数未超限才继续。
     */
    fun shouldResync(
        isBehindLiveWindow: Boolean,
        isCatchup: Boolean,
        isVod: Boolean,
        resyncCount: Int
    ): Boolean =
        isBehindLiveWindow && !isCatchup && !isVod && resyncCount < MAX_RESYNC_ATTEMPTS

    /**
     * 是否点播型 HLS：含 #EXT-X-ENDLIST（已播完的完整列表）或
     * #EXT-X-PLAYLIST-TYPE:VOD 即点播，无直播窗口概念。
     */
    fun isVodPlaylist(playlistText: String): Boolean {
        val upper = playlistText.uppercase()
        return "#EXT-X-ENDLIST" in upper || "#EXT-X-PLAYLIST-TYPE:VOD" in upper
    }

    /** 直播窗口长度：#EXTINF 时长之和（毫秒）；无 EXTINF 返回 0 */
    fun liveWindowMs(playlistText: String): Long {
        var totalMs = 0L
        Regex("""#EXTINF:([0-9]+(?:\.[0-9]+)?)""").findAll(playlistText).forEach { m ->
            totalMs += ((m.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000).toLong()
        }
        return totalMs
    }

    /** 窗口是否过短（有窗口但小于阈值）：过短先重同步，不直接切线 */
    fun isWindowTooShort(windowMs: Long): Boolean =
        windowMs in 1 until MIN_LIVE_WINDOW_MS

    /** 重同步期间起播超时计时是否暂停：重同步中暂停，不暂停会被超时打断 */
    fun startupTimerPaused(resyncing: Boolean): Boolean = resyncing
}

/**
 * RTSP 传输回落：默认 RTP over TCP（UDP 在多数家庭网络/NAT 下丢包花屏
 * 甚至连不上）；TCP 的 SETUP/连接失败后回落 UDP 一次，UDP 再失败不再重试。
 * AppState 接线：rtsp 分支首次 setForceUseRtpTcp(true)，失败且
 * fallbackAfterFailure(TCP) 非空时用 UDP（setForceUseRtpTcp(false)）同线重试一次。
 */
object RtspPolicy {
    enum class Transport { TCP, UDP }

    /** 某传输方式失败后的回落：TCP→UDP 一次；UDP 失败返回 null（不再重试） */
    fun fallbackAfterFailure(tried: Transport): Transport? = when (tried) {
        Transport.TCP -> Transport.UDP
        Transport.UDP -> null
    }

    /** 该传输方式是否强制 RTP over TCP（供 RtspMediaSource.Factory 传参） */
    fun forceTcp(transport: Transport): Boolean = transport == Transport.TCP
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

    fun isRtmp(url: String): Boolean = schemeOf(url) == "rtmp"

    /** rtmps：播放器不支持，解析层已跳过并计数（见 PlaylistParser.skippedRtmps），
     * 此处单独识别出来供播放前拦截提示，不静默当 rtmp 播 */
    fun isRtmps(url: String): Boolean = schemeOf(url) == "rtmps"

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
     * - rtsp/rtsps/rtmp/udp/rtp：只给 null（走对应数据源，不设 mime）；
     * - rtmps 同样只给 [null]（解析层已跳过，这里是手动地址的兜底，不降级 rtmp）。
     */
    fun mimeCandidates(url: String): List<String?> {
        val lower = url.trim().lowercase()
        val path = lower.substringBefore('?').substringBefore('#')
        return when {
            isRtsp(url) || isRtmp(url) || isRtmps(url) ||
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
