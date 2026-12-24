package com.ryn.app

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

    /** 掉帧严重判定窗口：窗口内掉这么多帧视为解码器跟不上/输出异常 */
    const val DROPPED_FRAMES_WINDOW_MS = 10_000L

    /** 掉帧严重阈值：10 秒内掉 60 帧约等于丢 2.4 秒画面（25fps），
     * 零星掉帧（起播抖动/个别坏帧）远到不了这个数，不误伤 */
    const val DROPPED_FRAMES_THRESHOLD = 60

    /** 窗口内掉帧数是否达到严重阈值 */
    fun isSevereDroppedFrames(droppedInWindow: Int): Boolean =
        droppedInWindow >= DROPPED_FRAMES_THRESHOLD

    /**
     * 掉帧严重时选线：同频道未试线路里优先选分辨率低于当前线路的最高档
     * （低分辨率更轻，解码跟不上的概率更低）；没有更低档时按顺序取下一条
     * 未试线路；全部试过返回 null。resolutions 与线路下标一一对应。
     */
    fun nextUntriedLinePreferLowerRes(
        current: Int,
        resolutions: List<Int>,
        tried: Set<Int>
    ): Int? {
        if (resolutions.isEmpty()) return null
        val currentRes = resolutions.getOrNull(current) ?: 0
        if (currentRes > 0) {
            var bestIdx: Int? = null
            var bestRes = -1
            resolutions.forEachIndexed { i, res ->
                if (i !in tried && res in 1 until currentRes && res > bestRes) {
                    bestRes = res
                    bestIdx = i
                }
            }
            if (bestIdx != null) return bestIdx
        }
        return nextUntriedLine(current, resolutions.size, tried)
    }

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

    /**
     * DNS 失败时选下一条未试线路：只选 host 不同的线路。hosts 与线路
     * 下标一一对应（调用方用 PlaybackUrls.hostOf 取域名）。
     * 同 host 的线路在否定缓存有效期内必定报同一个 DNS 失败，逐条试
     * 只会把整频道的线路一次性全部烧进 triedLines，报“全部线路均不可用”；
     * DNS 恢复后这些线路本可播，但本轮已无未试线路可切，重启才恢复。
     * 没有不同 host 的候选返回 null（调用方走报错分支，不烧线）。
     */
    fun nextUntriedLineDifferentHost(current: Int, hosts: List<String>, tried: Set<Int>): Int? {
        if (hosts.size <= 1) return null
        val currentHost = hosts.getOrNull(current) ?: return null
        for (step in 1 until hosts.size) {
            val candidate = (current + step) % hosts.size
            if (candidate !in tried && hosts.getOrNull(candidate) != currentHost) {
                return candidate
            }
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

    /** 播放中重试基础延迟 1 秒，指数退避（Loader 侧 errorCount 从 1 计，
     * 首错实际延迟 2 秒，见 retryDelayMsFor） */
    const val IN_PLAY_BASE_DELAY_MS = 1_000L

    /** 播放中重试延迟封顶 5 秒 */
    const val IN_PLAY_MAX_DELAY_MS = 5_000L

    /** 该状态下的最大重试次数（hasBeenReady=false 即起播） */
    fun maxRetries(hasBeenReady: Boolean): Int =
        if (hasBeenReady) IN_PLAY_MAX_RETRIES else STARTUP_MAX_RETRIES

    /**
     * 第 errorCount 次失败后的重试延迟：起播 0（不重试，配合
     * getMinimumLoadableRetryCount=0 首错即致命）；
     * 播放中 2s/4s/5s 指数退避、封顶 5s——注意 Loader 侧 errorCount
     * 从 1 计（首错即 1），所以首次延迟是 2 秒不是 1 秒；
     * 次数上限由 maxRetries 单独管（3 次），这里只算延迟。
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
 * 音频编码识别（纯逻辑）：解复用层给出的 sampleMimeType 与 HLS 的 CODECS
 * 字符串都可能说明编码，两者结合判断。mime 字符串照抄 MimeTypes 的取值，
 * 不引 Media3 常量，保持本文件无 Android 依赖、可单测。
 *
 * MP2 的关键点：TS 里 MP2 帧头层位是 Layer II，Media3 按帧头报
 * audio/mpeg-L2（不是 audio/mpeg）；而 Android 只强制要求 MP3
 * （Layer III）解码器，AOSP 的 MP3 解码器只认 audio/mpeg，
 * audio/mpeg-L2 在多数设备上没有任何系统解码器认领，轨道直接被标
 * unsupported、不选轨、也不报 onPlayerError，只剩有画面没声音。
 * 所以 MP2 无声一般不是选轨漏了，而是设备真没有该编码的解码器。
 * 2026-12-18 改方案：接 Media3 FFmpeg 扩展（只开 mp3 解码器），
 * FfmpegLibrary 把 audio/mpeg-L1/L2 全映射到 "mp3" 解码器，
 * 其统一解码路径按帧头 layer 分支处理 Layer I/II/III，MP2 由
 * FFmpeg 软解兜底直接出声；AC3/DTS 等仍不在 mp3 解码器覆盖范围，
 * 只能切线。见 shouldAutoSwitchForUnsupported。
 */
object AudioCodecPolicy {
    /** 是否 MP2（MPEG-1/2 Layer II）：mime 优先，CODECS 里写 mp2 也算 */
    fun isMp2(mimeType: String?, codecs: String?): Boolean {
        if (mimeType?.equals("audio/mpeg-L2", ignoreCase = true) == true) return true
        return codecTokens(codecs).any { it == "mp2" || it.startsWith("mp2.") }
    }

    /** 是否 MP1（MPEG-1/2 Layer I） */
    fun isMp1(mimeType: String?, codecs: String?): Boolean {
        if (mimeType?.equals("audio/mpeg-L1", ignoreCase = true) == true) return true
        return codecTokens(codecs).any { it == "mp1" || it.startsWith("mp1.") }
    }

    /** 是否 MPEG 音频（MP1/MP2/MP3）：FFmpeg 扩展只开 mp3 一个解码器，
     * 但该解码器按帧头 layer 分支处理 Layer I/II/III，三种都解得了
     * （Media3 的 FfmpegLibrary 也是把 audio/mpeg、audio/mpeg-L1、
     * audio/mpeg-L2 全映射到 "mp3" 解码器）。显示名 MP1/MP2/MP3 即此类。 */
    fun isMpegAudio(label: String): Boolean =
        label == "MP1" || label == "MP2" || label == "MP3"

    /**
     * 编码不支持时是否值得自动切线（纯逻辑，供 AppState.scheduleNoAudioCheck
     * 与单测共用）：
     * - labels 为空 → 不切；
     * - 全是 MPEG 音频且 FFmpeg 软解可用 → 不切：软解直接出声，切线反而
     *   把能播的线路换掉（2026-12-18 用户反馈的根因）；
     * - 全是 MPEG 音频但软解不可用（原生库没编进本版）→ 切：反正本线
     *   出不了声，换 AAC 线比一直静音强；
     * - 混有 FFmpeg 也解不了的编码（AC3/DTS/EAC3 等）→ 切。
     */
    fun shouldAutoSwitchForUnsupported(
        labels: List<String>,
        ffmpegAvailable: Boolean
    ): Boolean {
        if (labels.isEmpty()) return false
        if (labels.all { isMpegAudio(it) }) return !ffmpegAvailable
        return true
    }

    /** CODECS 字符串按逗号拆成小写 token（"mp2" / "mp4a.40.2" 这类写法） */
    private fun codecTokens(codecs: String?): List<String> =
        codecs?.split(',')?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }
            ?: emptyList()

    /** 音频 mime/codecs → 用户能懂的编码名（无声提示与音轨菜单用） */
    fun displayName(mimeType: String?, codecs: String? = null): String {
        val lower = mimeType?.lowercase()
        return when {
            lower == "audio/mpeg-l2" || isMp2(mimeType, codecs) -> "MP2"
            lower == "audio/mpeg-l1" || isMp1(mimeType, codecs) -> "MP1"
            lower == "audio/ac3" -> "AC3"
            lower == "audio/eac3" || lower == "audio/eac3-joc" -> "EAC3"
            lower == "audio/vnd.dts" -> "DTS"
            lower == "audio/vnd.dts.hd" -> "DTS-HD"
            lower == "audio/truehd" -> "TrueHD"
            lower == "audio/mp4a-latm" || lower == "audio/aac" -> "AAC"
            lower == "audio/mpeg" -> "MP3"
            lower == "audio/opus" -> "Opus"
            lower == "audio/vorbis" -> "Vorbis"
            lower == "audio/flac" -> "FLAC"
            lower == "audio/alac" -> "ALAC"
            lower == "audio/raw" || lower == "audio/wav" -> "PCM"
            lower != null -> lower.substringAfter('/').uppercase()
            else -> "未知编码"
        }
    }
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
 * 整台调谐预算（v1.0.6 回退梯子，借鉴 OwnTV LiveLadder + 总预算）：
 * 一次调谐（用户选一台、从起播到出画面）内所有尝试——换线路、
 * 同线换格式、RTSP 回落、换引擎——加起来不能超过这个预算，超时
 * 直接给结论，不让用户看一分半钟黑屏。各次尝试自己的超时（起播
 * 10 秒、连接 8 秒等）照常生效，预算只是总兜底。
 * 预算只管调谐阶段：出画面（READY）后清零，播放中卡顿/断流走
 * 原有的卡顿与冷却逻辑，不再受预算限制；用户暂停/后台期间不
 * 计入（自动动作只在 canAutoAct 时发生，计时本身按墙钟算，但
 * 暂停/后台时不会发起新尝试，预算看门狗到点也会因 canAutoAct
 * 直接作废）。AppState 接线：手动起播时起表，READY 时清表，
 * 预算看门狗到点仍未出画面则报失败卡。
 */
object TuningBudget {
    /** 整台调谐总预算 30 秒（OwnTV 默认值，可设 15/30/60 秒/不限；
     * 本版先写死 30 秒，不做设置项，保持简单） */
    const val BUDGET_MS = 30_000L

    /** 剩余预算毫秒（未起表返回 BUDGET_MS 全额；已用完返回 0） */
    fun remainingMs(startedAtMs: Long, nowMs: Long): Long {
        if (startedAtMs <= 0L) return BUDGET_MS
        return (BUDGET_MS - (nowMs - startedAtMs)).coerceIn(0L, BUDGET_MS)
    }

    /** 预算是否已用完（未起表返回 false） */
    fun exhausted(startedAtMs: Long, nowMs: Long): Boolean =
        startedAtMs > 0L && nowMs - startedAtMs >= BUDGET_MS

    /**
     * 本次尝试的等待上限：起播超时这类单次计时不得超过剩余预算，
     * 否则预算看门狗与单次计时打架（预算到了还在等单次超时）。
     * 未起表时返回原超时，不改行为。
     */
    fun capDelayMs(startedAtMs: Long, nowMs: Long, timeoutMs: Long): Long {
        if (startedAtMs <= 0L) return timeoutMs
        return minOf(timeoutMs, remainingMs(startedAtMs, nowMs))
    }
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
