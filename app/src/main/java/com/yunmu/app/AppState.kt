package com.yunmu.app

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * TV / 手机共享的状态与播放逻辑。两套 UI 只读状态、调方法，不各自维护一份。
 */
@OptIn(UnstableApi::class)
class AppState(
    private val context: Context,
    private val scope: CoroutineScope
) {
    val store = Store(context)

    var channels by mutableStateOf<List<Channel>>(emptyList())
        private set
    var epg by mutableStateOf<EpgData?>(null)
        private set
    var status by mutableStateOf("正在加载订阅源…")
        private set
    var loading by mutableStateOf(true)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    /** 没有启用的订阅源（新装未添加，或全部停用）：UI 显示添加引导而非加载失败 */
    var noSources by mutableStateOf(false)
        private set
    var currentIndex by mutableIntStateOf(-1)
        private set
    var currentLine by mutableIntStateOf(0)
        private set
    var buffering by mutableStateOf(false)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var playError by mutableStateOf<String?>(null)
        private set
    var videoInfo by mutableStateOf<String?>(null)
        private set
    var skippedScriptTotal by mutableIntStateOf(0)
        private set
    /** 每次换台/切线路自增，UI 用它触发信息条显示与自动隐藏 */
    var playEvent by mutableIntStateOf(0)
        private set
    /** 自动切换线路开关（设置「播放」可关，关后只手动切换） */
    var autoSwitchEnabled by mutableStateOf(store.autoSwitchLine)
        private set
    /** 自动切换提示文案，UI 监听 noticeEvent 弹 Toast */
    var switchNotice by mutableStateOf<String?>(null)
        private set
    var noticeEvent by mutableIntStateOf(0)
        private set
    /** 当前实际使用的 EPG 地址与来源说明（手动 / 自动采用自某订阅 / 未设置），设置页可见 */
    var epgUrlInUse by mutableStateOf("")
        private set
    var epgUrlOrigin by mutableStateOf("未设置")
        private set
    /** 自动采用的 EPG 地址因指向私有网络被拒（设置页提示手动填写） */
    var epgPrivateBlocked by mutableStateOf(false)
        private set

    /** 一条可选音轨/字幕轨 */
    data class TrackOption(
        val groupIndex: Int,
        val trackIndex: Int,
        val label: String,
        val id: String,
        val selected: Boolean
    )

    var audioTracks by mutableStateOf<List<TrackOption>>(emptyList())
        private set
    var subtitleTracks by mutableStateOf<List<TrackOption>>(emptyList())
        private set
    var subtitlesOff by mutableStateOf(false)
        private set
    /** 本次播放是否已套用记住的音轨/字幕选择 */
    private var trackPrefAppliedFor = -1

    /** 收藏顺序（频道 key），与 favorites 同步维护并持久化 */
    val favoriteOrder = mutableStateListOf<String>().apply { addAll(store.loadFavoriteOrder()) }
    /** 收藏频道 key，按 favoriteOrder 排序；order 中没有的收藏追加尾部 */
    val favorites = mutableStateListOf<String>().apply {
        val stored = store.loadStringSet("favorites")
        addAll(favoriteOrder.filter { it in stored })
        addAll(stored.filter { it !in favoriteOrder })
        // 内存中把 order 归一化为与 favorites 一致（下次变更时持久化）
        favoriteOrder.clear()
        favoriteOrder.addAll(this)
    }
    val recent = mutableStateListOf<String>().apply { addAll(store.loadRecent()) }
    /** 隐藏频道 key：默认不在各列表/搜索中显示，只在「已隐藏」分组可见 */
    val hiddenChannels = mutableStateListOf<String>().apply { addAll(store.loadHiddenChannels()) }
    /**
     * 删除频道 key：与隐藏分开记。删除是彻底移除——各列表/搜索默认不显示，
     * 只在「已删除」分组可见、可恢复；刷新上游源后也不复活（频道 key 不变，
     * 刷新只是重新合并同名频道，key 仍在集合里就继续过滤）。
     */
    val deletedChannels = mutableStateListOf<String>().apply { addAll(store.loadDeletedChannels()) }
    /** 频道排序模式：0 默认 / 1 名称 / 2 收藏优先 */
    var channelSortMode by mutableIntStateOf(store.channelSortMode)
        private set

    // 家长锁功能已删除（2026-12-18）：PIN、分组/频道锁定、解锁会话均不再保留。
    /** 当前是否在前台：后台不自动切线/切解码/重连，避免后台唤醒播放 */
    @Volatile private var inForeground = true

    // ---- 回看 ----
    /** 正在回看的节目；null = 直播 */
    var catchupProgramme by mutableStateOf<Programme?>(null)
        private set
    val isCatchup: Boolean get() = catchupProgramme != null
    /** 回看状态文案（重连中/已播完/加载超时等），UI 直接展示；直播时为 null */
    var catchupStatus by mutableStateOf<String?>(null)
        private set
    /** 无声风险提示（无音轨/音轨未选中/音频编码设备不支持），UI 展示；正常有声时为 null */
    var noAudioWarning by mutableStateOf<String?>(null)
        private set
    /** 当前线路探测到的、存在但本设备不支持解码的音频编码（AC3/DTS/EAC3 等）：
     * ExoPlayer 对无解码器的编码直接不选轨、也不报 onPlayerError，
     * 只剩有画面没声音；updateTrackOptions 里被跳过的轨单独记在这里
     * （存 AudioCodecPolicy 给出的显示名，如 MP2、AC3），
     * 供无声提示区分“源没有音轨”和“有音轨但设备解不了”，否则一律报
     * “没有音轨”会误导用户去换源。
     * MP1/MP2/MP3 例外：FFmpeg 扩展（只开 mp3 解码器）编进 APK 后，
     * FfmpegAudioRenderer 会认领这些轨，isTrackSupported 为 true，
     * 根本不会出现在这里；只有原生库还没编进本版时 MP2 才会落到这里，
     * 此时 scheduleNoAudioCheck 按“软解未启用”处理（见该函数注释）。 */
    var unsupportedAudioLabels by mutableStateOf<List<String>>(emptyList())
        private set
    /** 分组频道数缓存（全部/收藏/最近/已隐藏/地区·X/各订阅分组），UI 用 groupCount() 读 */
    var groupCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    /** 正在播放的频道快照：刷新后频道被移除时 currentIndex=-1，
     *  UI 仍可据此显示「正在播」；频道重新出现时按 key 恢复下标 */
    var nowPlayingSnapshot by mutableStateOf<Channel?>(null)
        private set
    private var playingChannelKey: String? = null
    private var playingLineUrl: String? = null

    // ---- 更新检查 ----
    private var updateJob: Job? = null
    var updateChecking by mutableStateOf(false)
        private set
    var updateInfo by mutableStateOf<UpdateCheck.Release?>(null)
        private set
    var updateMessage by mutableStateOf<String?>(null)
        private set
    /** 启动时自动检查更新开关 */
    var autoCheckUpdateEnabled by mutableStateOf(store.autoCheckUpdate)
        private set

    val player: ExoPlayer = ExoPlayer.Builder(context)
        // 解码器兜底：首选解码器初始化失败时自动换其他解码器（国内源编码杂，
        // 无兜底时表现为播放失败或有画面没声音）
        // FFmpeg 扩展渲染器（libraries/decoder-ffmpeg，Media3 1.5.1 源码，
        // 只编了 mp3 一个解码器，覆盖 MP1/MP2/MP3）：EXTENSION_RENDERER_MODE_ON
        // 表示设备解码器优先，只在 MediaCodec 不支持该格式时才用 FFmpeg
        // 软解兜底（PREFER 会反过来让软解抢先，不要用）。MediaCodec 与
        // FFmpeg 都不支持的编码（AC3/DTS 等）仍走无声提示 + 切线。
        // 注意：FFmpeg 原生库（libffmpegJNI.so）须先按
        // libraries/decoder-ffmpeg/BUILD-MP3.md 编好并打进 APK 才生效；
        // 没编时渲染器类虽在 APK 里，但 FfmpegLibrary.isAvailable()
        // 为 false，supportsFormatInternal 一律返回不支持，等于没接
        // 扩展，播放器行为与原来完全一致，不崩溃。
        .setRenderersFactory(
            DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true)
                .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    // 个别设备查询解码器会抛异常，兜底空表让渲染器走默认/兜底逻辑，不崩溃
                    val all = runCatching {
                        MediaCodecUtil.getDecoderInfos(
                            mimeType, requiresSecureDecoder, requiresTunnelingDecoder
                        )
                    }.getOrDefault(emptyList())
                    // 生效方向：本次播放的临时试用（解码失败/冻结后只对当前线路
                    // 试一次另一侧）优先于用户设置；都没指定时按系统默认顺序。
                    // 兼容优先时按 MediaCodecInfo 的 hardwareAccelerated/
                    // softwareOnly 标志分软件/硬件，不再按名字前缀猜
                    // （厂商软件解码器不叫 omx.google/c2.android，按名字会漏排；
                    // 硬件解码器也可能叫 c2.*，按名字会误排）。组内保持原顺序。
                    val preferSoftware = decoderOverride ?: store.preferSoftwareDecoder
                    if (preferSoftware) {
                        all.sortedWith(
                            compareByDescending<MediaCodecInfo> {
                                it.softwareOnly || !it.hardwareAccelerated
                            }
                        )
                    } else all
                }
        )
        .setLoadControl(
            DefaultLoadControl.Builder()
                // 起播缓冲 2.5 秒→1.5 秒：首帧更快；最小/最大缓冲不变，
                // 弱网仍有 15 秒垫底，不为快首帧牺牲抗抖动
                .setBufferDurationsMs(15_000, 50_000, 1_500, 5_000)
                .build()
        )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true
        )
        .build().apply {
            playWhenReady = true
            // ABR 视口上限：按屏幕尺寸封顶且不超过 1080p，避免弱网/低端电视
            // 被自适应码率拉到 4K 档卡顿；单码率 4K 线路不受影响（无更低档可选时仍播）
            val metrics = context.resources.displayMetrics
            val screenW = maxOf(metrics.widthPixels, metrics.heightPixels)
            val screenH = minOf(metrics.widthPixels, metrics.heightPixels)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguages("zh", "chi", "zho", "en")
                // 音轨偏好 AAC 优先（兼容性最好），其次 MP3/MP2；治多音轨源默认选到
                // 设备解不了的 AC3/DTS 导致有画面没声音。偏好只是排序不是过滤：
                // AC3/EAC3/DTS 故意不进偏好表（多音轨时不抢 AAC 的位置），单音轨源
                // 仍按设备支持情况选；MP2 列进来是让带 MP2 解码器的设备也能正常
                // 排到它（无解码器的设备上它照样不选，见 AudioCodecPolicy）。
                .setPreferredAudioMimeTypes(
                    MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2
                )
                .setMaxVideoSize(
                    if (screenW > 0) minOf(screenW, 1920) else 1920,
                    if (screenH > 0) minOf(screenH, 1080) else 1080
                )
                .build()
        }

    companion object {
        private const val SUBTITLE_OFF = "__off__"
        /** 当前版本号，更新检查与设置页展示共用（升版时与 versionName 同步改） */
        const val CURRENT_VERSION = "1.0.5"
        /** 启用订阅源上限：超过只加载前 50 个（防误导入海量源拖垮刷新） */
        const val MAX_SOURCES = 50
        /** 节目预约上限 */
        const val MAX_REMINDERS = 100
        /** 画面冻结判定：位置连续这么久不推进视为卡顿 */
        const val FREEZE_TIMEOUT_MS = 6_000L
        /** 多源并发拉取上限 */
        private const val MAX_CONCURRENT_FETCH = 4
    }

    /** 加载错误策略接线 LoadErrorPolicy：起播（hasBeenReady=false）0 次重试
     * 立刻报错走自动切线；播放中分片刷新最多 3 次、指数退避封顶 5 秒。
     * 光改延迟不够：重试次数上限由 Loader.maybeThrowError 按
     * getMinimumLoadableRetryCount 的返回值判定（各 MediaSource 在起加载
     * 与抛错时都取它），构造参数只影响基类默认值；不 override 它，
     * 起播也会按构造的 3 次重试（2026-12-19 A 路审核实测 1.5.1 AAR
     * 字节码确认：getRetryDelayMsFor 返回 TIME_UNSET 才致命，
     * 返回 0 只是“立即重试”）。 */
    private val fastFailPolicy = object : DefaultLoadErrorHandlingPolicy(
        LoadErrorPolicy.IN_PLAY_MAX_RETRIES
    ) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            LoadErrorPolicy.retryDelayMsFor(
                loadErrorInfo.errorCount, hasBeenReady
            )

        /**
         * 重试次数上限也按起播/播放中区分：起播 0 次（首个加载错误即抛错，
         * 不在死线路上连试三次耗时间），READY 后开始的加载 3 次。
         * 取样时机是每次起加载/抛错时当下的 hasBeenReady：起播期开始的
         * 加载取 0，出画面后开始的分片加载取 3，不会把两种阶段算混。
         */
        override fun getMinimumLoadableRetryCount(type: Int): Int =
            LoadErrorPolicy.maxRetries(hasBeenReady)
    }
    /** RTSP 当前传输方式（默认 TCP，失败后按 RtspPolicy 回落 UDP 一次） */
    private var rtspTransport = RtspPolicy.Transport.TCP
    private var rtspFallbackTried = false

    // ---- 自动切换线路状态 ----
    /** 本轮（同一频道）已试过的线路，全部试过后停在失败卡片 */
    private val triedLines = mutableSetOf<Int>()
    /** 当前线路是否已出画面（READY 过），区分起播缓冲与播放中卡顿 */
    private var hasBeenReady = false
    /** 当前线路是否已同线路快速重连过一次 */
    private var reconnectTried = false
    /** 本次播放是否已试过另一侧解码器（每线路只试一次，防循环重播） */
    private var decoderTrialDone = false
    /** 本次播放临时试用的解码方向：true=软件，false=硬件，null=用用户设置。
     * 解码失败/冻结/掉帧严重时才置值，只对当前线路试一次，不写 Store、
     * 不改用户设置；换线路/换台/用户改设置时清零（见 playUrl 与
     * updatePreferSoftwareDecoder）。选择器每次选解码器都重读它。 */
    private var decoderOverride: Boolean? = null
    /** 当前源生效的时刻（elapsedRealtime 毫秒）：AnalyticsListener 的
     * 时间线/节目切换事件记。迟到错误归因用：错误 EventTime 早于此时刻
     * 的，一定属于上一个源，不算到新台上。 */
    private var currentSourceSinceElapsedMs = 0L
    /** 掉帧统计窗口：窗口起点（毫秒）与窗口内掉帧数；窗口一满 10 秒重开 */
    private var droppedWindowStartMs = 0L
    private var droppedInWindow = 0
    /** 本次播放是否已因掉帧严重处理过一次（解码试用会清掉它，让试完仍
     * 严重的下一波能继续走切线；切线/提示后置位，本次播放不再重复处理） */
    private var droppedFramesActionDone = false
    /** 当前播放地址与推断格式（解析失败时换格式重试、失败提示带域名用） */
    private var currentPlayUrl: String = ""
    private var currentMime: String? = null
    /** mime 候选链：解析失败依次换下一个候选重试（同线路），链尾为 null（普通流推断） */
    private var mimeChain: List<String?> = emptyList()
    private var mimeChainIndex = 0
    /** 直播窗口过期同线重同步次数（成功出画面后清零），超限才切线/报错 */
    private var behindLiveResyncCount = 0
    /** BEHIND_LIVE_WINDOW 重同步进行中：起播超时/卡顿计时暂停，不在重同步期间切线 */
    @Volatile private var liveResyncInProgress = false
    /** 重同步协程（带退避延迟）；新起播/取消自动任务时取消，防旧重同步 seek 到新节目 */
    private var resyncJob: Job? = null
    /** 最近一次 AppState 主动 seek 的宽限截止（elapsedRealtime）：看门狗在此期间不计冻结 */
    private var seekGraceUntilElapsed = 0L
    /** 回看是否已自动重连过一次 */
    private var catchupRetryTried = false
    /** 关自动切线时卡顿提示是否已弹过（本次缓冲只弹一次） */
    private var stallNoticeShown = false
    private var freezeJob: Job? = null
    private var audioCheckJob: Job? = null
    /** 最近缓冲开始时间（反复缓冲判定） */
    private val bufferStarts = mutableListOf<Long>()
    /** 上次因卡顿自动切换的时间（冷却期判定） */
    private var lastStallSwitchAt = 0L
    private var startupJob: Job? = null
    private var stallJob: Job? = null
    private var stableJob: Job? = null

    private fun now() = System.currentTimeMillis()

    private fun cancelAutoJobs() {
        startupJob?.cancel(); startupJob = null
        stallJob?.cancel(); stallJob = null
        stableJob?.cancel(); stableJob = null
        freezeJob?.cancel(); freezeJob = null
        audioCheckJob?.cancel(); audioCheckJob = null
        resyncJob?.cancel(); resyncJob = null
        liveResyncInProgress = false
    }

    /** 是否允许自动动作（切线/重连/切解码）：用户已暂停或 App 在后台时不唤醒播放 */
    private fun canAutoAct(): Boolean = player.playWhenReady && inForeground

    /**
     * 画面冻结看门狗：READY 且用户意图播放、非缓冲时每 2 秒采样播放位置，
     * 连续 6 秒不推进（解码器假死/流停了但不断开）按卡顿处理。
     * 暂停、缓冲、后台、报错、重同步、seek 期间不采样，避免误判。
     */
    private fun startFreezeWatchdog() {
        freezeJob?.cancel()
        freezeJob = scope.launch {
            var lastPos = -1L
            var frozenMs = 0L
            while (true) {
                delay(2_000)
                if (!canAutoAct() || buffering || playError != null ||
                    liveResyncInProgress ||
                    player.playbackState != Player.STATE_READY
                ) {
                    lastPos = -1L; frozenMs = 0L
                    continue
                }
                val pos = player.currentPosition
                // 位置恒为 0 的流（个别 RTSP/无时间戳源）无法判断冻结，不误杀
                if (pos <= 0L) { lastPos = pos; frozenMs = 0L; continue }
                // seek 宽限期（AppState 主动 seek 后 5 秒内位置未推进也正常）与位置回跳
                // （快退/回看 seek/重同步 seek 到边缘）都不计冻结，防 seek 被误杀
                if (SystemClock.elapsedRealtime() < seekGraceUntilElapsed) {
                    lastPos = pos; frozenMs = 0L; continue
                }
                if (lastPos >= 0 && pos < lastPos) {
                    lastPos = pos; frozenMs = 0L; continue
                }
                if (lastPos >= 0 && pos <= lastPos + 250) {
                    frozenMs += 2_000
                } else {
                    frozenMs = 0L
                }
                lastPos = pos
                if (frozenMs >= FREEZE_TIMEOUT_MS) {
                    frozenMs = 0L
                    lastPos = -1L
                    onFrozen()
                }
            }
        }
    }

    /** 画面冻结处理：回看重连一次；直播先试另一侧解码器（冻结多为解码器
     * 假死/输出异常，换线治不了同编码的解码问题），再按卡顿切线；
     * 关自动切线只提示 */
    private fun onFrozen() {
        if (!canAutoAct() || playError != null) return
        if (isCatchup) {
            if (!reconnectCatchup("回看画面冻结")) {
                catchupStatus = "回看画面长时间未更新，可重试或返回直播"
                notifySwitch("回看画面长时间未更新，可重试或返回直播")
            }
            return
        }
        // 冻结（位置不推进但不断开）先试另一侧解码器同线重播一次：
        // 换线换的是服务器，同编码在新线路上一样解不了；试用不改用户设置
        if (tryDecoderTrial("画面冻结")) return
        if (!autoSwitchEnabled) {
            if (!stallNoticeShown) {
                stallNoticeShown = true
                notifySwitch("画面长时间未更新（已关闭自动切换线路，可手动切线路）")
            }
            return
        }
        val ch = currentChannel ?: return
        if (ch.lines.size <= 1) {
            if (!reconnectTried) {
                reconnectTried = true
                notifySwitch("画面冻结，正在重连…")
                playLine(currentIndex, currentLine, auto = true, keepTried = true)
            } else {
                buffering = false
                playError = "播放失败：画面长时间未更新（服务器 " +
                    PlaybackUrls.hostOf(currentPlayUrl) + "），可重试或手动切线路"
            }
            return
        }
        onStall()
    }

    /** 回看自动重连一次（同回看 URL 重播，不跳直播）；已重连过或暂停/后台返回 false */
    private fun reconnectCatchup(reason: String): Boolean {
        val programme = catchupProgramme ?: return false
        if (catchupRetryTried || !canAutoAct() || currentIndex < 0) return false
        catchupRetryTried = true
        catchupStatus = "$reason，正在重连…"
        notifySwitch("$reason，正在重连…")
        playUrl(currentIndex, currentLine, currentPlayUrl, programme,
            auto = true, keepTried = true,
            mimeChainOverride = mimeChain, mimeChainIndexOverride = mimeChainIndex)
        return true
    }

    private fun notifySwitch(text: String) {
        switchNotice = text
        status = text
        noticeEvent++
    }

    /**
     * 自动切到下一条未试过的线路。reason 用于提示文案。
     * 返回是否已切换；全部试过则停在失败卡片。
     */
    private fun autoSwitchToNext(reason: String): Boolean {
        // 回看不自动换线（避免把回看切成直播），失败直接显示错误
        if (isCatchup) return false
        // 暂停/后台不自动切线：不把用户暂停的播放唤醒
        if (!canAutoAct()) return false
        val ch = currentChannel ?: return false
        if (!autoSwitchEnabled || ch.lines.size <= 1) return false
        val next = AutoSwitchPolicy.nextUntriedLine(currentLine, ch.lines.size, triedLines)
        if (next == null) {
            buffering = false
            playError = "全部 ${ch.lines.size} 条线路均不可用（最后服务器 " +
                PlaybackUrls.hostOf(currentPlayUrl) + "），可重试或手动切线路"
            return false
        }
        notifySwitch("线路 ${currentLine + 1} $reason，已自动切换到线路 ${next + 1}")
        playLine(currentIndex, next, auto = true)
        return true
    }

    /**
     * 解码器试用：本次播放把解码方向换到另一侧（硬件↔软件）同线重播一次。
     * 只改本次播放的临时方向，不写 Store、不改用户设置；换线路/换台时清零。
     * 返回 true=已发起试用，false=已试过/回看/暂停后台（调用方走下一步）。
     * 试用时清掉帧窗口与处理标志：试完仍严重时重新攒满阈值才再处理，
     * 不在同一波掉帧里连跳两次。
     */
    private fun tryDecoderTrial(reason: String): Boolean {
        if (isCatchup || decoderTrialDone || !canAutoAct() || currentIndex < 0) return false
        decoderTrialDone = true
        val current = decoderOverride ?: store.preferSoftwareDecoder
        decoderOverride = !current
        droppedWindowStartMs = 0L
        droppedInWindow = 0
        droppedFramesActionDone = false
        notifySwitch(
            "$reason，已切换${if (!current) "兼容" else "硬件"}解码重试…"
        )
        playLine(currentIndex, currentLine, auto = true, keepTried = true)
        return true
    }

    /**
     * 掉帧严重处理（AnalyticsListener 掉帧回调攒满阈值时调）：
     * 掉帧是播放中才有的症状（位置在推进，只是帧被大量丢掉），缓冲/冻结
     * 的卡顿逻辑覆盖不到。先试另一侧解码器（解码器跟不上或输出异常是
     * 常见根因），再按分辨率降档切线（低分辨率更轻）；都不行只提示。
     * 音画不同步没有直接可调的接口：ExoPlayer 内部以音频时钟为准同步，
     * 视频解码慢/丢帧就是画面落后于声音的可观测形态，走同一条处理链。
     */
    private fun onSevereDroppedFrames() {
        if (!canAutoAct() || playError != null || isCatchup) return
        if (tryDecoderTrial("视频掉帧严重")) return
        val ch = currentChannel ?: return
        val next = AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
            currentLine, ch.lines.map { it.resolution }, triedLines
        )
        if (next != null && autoSwitchEnabled) {
            lastStallSwitchAt = now()
            notifySwitch("线路 ${currentLine + 1} 掉帧严重，已自动切换到线路 ${next + 1}")
            playLine(currentIndex, next, auto = true)
        } else if (next == null) {
            notifySwitch("视频掉帧严重，可手动切线路或切换兼容解码试试")
        } else {
            notifySwitch("视频掉帧严重（已关闭自动切换线路，可手动切线路或切换兼容解码）")
        }
    }

    /** 卡顿处理：先同线路快速重连一次，再卡才换线；冷却期内延后判定 */
    private fun onStall() {
        if (isCatchup || !autoSwitchEnabled || playError != null) return
        if (!canAutoAct()) return
        val ch = currentChannel ?: return
        if (ch.lines.size <= 1) return
        val remain = AutoSwitchPolicy.cooldownRemainingMs(lastStallSwitchAt, now())
        if (remain > 0) {
            // 冷却期内不重复触发；冷却结束若仍在缓冲再判定
            stallJob?.cancel()
            stallJob = scope.launch {
                delay(remain)
                if (buffering && canAutoAct()) onStall()
            }
            return
        }
        if (!reconnectTried) {
            reconnectTried = true
            notifySwitch("线路 ${currentLine + 1} 卡顿，正在重连…")
            playLine(currentIndex, currentLine, auto = true, keepTried = true)
            return
        }
        lastStallSwitchAt = now()
        autoSwitchToNext("不稳定")
    }

    /** 当前是否有已连接的网络（DNS 归因用：无网时解析失败不是域名问题）。
     * 取不到服务时按有网走原归因，不误判。activeNetworkInfo 在新版 API
     * 已废弃但仍可用，minSdk 23 下它是最稳的同步查询。 */
    @Suppress("DEPRECATION")
    private fun isNetworkConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager ?: return true
        return cm.activeNetworkInfo?.isConnected == true
    }

    /**
     * DNS 失败的补充提示：有网还解析失败时，域名本身不存在的可能性最大
     * （如订阅源把 ali-m-l.cztv.com 写成不存在的 ali-m-l-cztv.com），
     * 提醒用户查订阅源地址而不是反复重试同一条死线路；无网时不追加
     * （原因在网络不在地址）。
     */
    private fun dnsSourceHint(cause: Throwable): String {
        val dnsFailed = generateSequence(cause) { it.cause }
            .any { it is java.net.UnknownHostException }
        return if (dnsFailed && isNetworkConnected())
            "；该域名无法解析，可能是订阅源里的地址写错了" else ""
    }

    /** 播放错误码 -> 用户能懂的具体原因 */
    private fun playbackErrorReason(error: PlaybackException): String {
        val cause = generateSequence(error as Throwable) { it.cause }.toList()
        val httpCode = cause.filterIsInstance<
            androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode
        if (httpCode != null) {
            return "服务器返回 HTTP $httpCode" + when (httpCode) {
                403 -> "（地址可能已过期或被地区限制）"
                404 -> "（地址不存在，源可能已更新）"
                else -> ""
            }
        }
        // 原因链优先于错误码归因：ExoPlayer 把 DNS 失败包成
        // ERROR_CODE_IO_NETWORK_CONNECTION_FAILED，不拆原因链就只能报
        // 含糊的“网络连接失败”；DNS 失败 / 超时 / 404 各自明示，互不串味。
        // 注意 UnknownHostException 不只代表“域名坏了”：没网时解析器同样
        // 报它，先分网络未连接，别把“没网”说成“域名坏了”。
        if (cause.any { it is java.net.UnknownHostException }) {
            return if (!isNetworkConnected()) "网络未连接（请检查 Wi-Fi/网络后重试）"
            else "DNS 解析失败（域名无法解析，检查网络/DNS）"
        }
        if (cause.any { it is java.net.SocketTimeoutException }) {
            return "连接超时（网络太慢或服务器不可达）"
        }
        if (cause.any { it is java.net.ConnectException }) {
            return "连接被服务器拒绝（服务器可能已停服或端口未开）"
        }
        if (cause.any { it is java.net.SocketException }) {
            return "网络连接中断（连接被重置或网络不可达）"
        }
        if (cause.any { it is javax.net.ssl.SSLException }) {
            return "安全连接失败（证书或 TLS 握手问题）"
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "连接超时（网络太慢或服务器不可达）"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                "网络连接失败（服务器不可达或被墙）"
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "服务器返回错误状态"
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "地址不存在（源可能已更新）"
            PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "明文 HTTP 被系统拦截"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                "播放地址格式无法识别（源地址可能已失效）"
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED ->
                "设备解码失败（该频道编码电视不支持，可换高清线路）"
            PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> "直播窗口已过期，正在重新同步"
            else -> error.errorCodeName
        }
    }

    /** 当前是否直播流：直播才有直播窗口可追；点播型 HLS 时长确定，不走重同步 */
    private fun isLiveStream(): Boolean {
        if (player.duration != C.TIME_UNSET && player.duration > 0) return false
        return runCatching { player.isCurrentMediaItemLive }
            .getOrDefault(player.duration == C.TIME_UNSET)
    }

    /** 当前直播窗口长度（毫秒）；取不到返回 TIME_UNSET */
    private fun liveWindowDurationMs(): Long = runCatching {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return@runCatching C.TIME_UNSET
        val window = Timeline.Window()
        timeline.getWindow(player.currentMediaItemIndex, window)
        window.durationMs
    }.getOrDefault(C.TIME_UNSET)

    /**
     * 播放分析监听，只做三件事：
     * 1) 迟到错误归因：时间线/节目切换事件记下当前源生效的时刻，错误
     *    EventTime 早于此时刻的一律丢弃（换台竞态：旧源错误晚到不能算到
     *    新台上）。EventTime 按播放器更新顺序单调，同一批事件内时间戳
     *    相同按“不算迟到”，宁可放过一次迟到也不误杀新源的真实错误。
     *    另两道旧防线（URI 比对、IDLE 检查）保留在 handlePlayerError 里。
     * 2) 掉帧统计：播放中大量丢帧（位置在推进）是缓冲/冻结逻辑覆盖不到
     *    的症状，攒满阈值按解码问题处理。
     * 3) 错误处理入口：AnalyticsCollector 在播放器构造时最先注册为
     *    Player.Listener，同一错误先到这里，且只有这里能拿到带时间的
     *    EventTime，所以错误处理统一走这里，Player.Listener 不再重写
     *    onPlayerError，避免同一错误处理两次。
     */
    private val analyticsListener = object : AnalyticsListener {
        override fun onTimelineChanged(eventTime: AnalyticsListener.EventTime, reason: Int) {
            // 每次 setMediaSource 都产生新时间线（含同一频道重播）：
            // 以此为“当前源生效时刻”
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                currentSourceSinceElapsedMs = eventTime.realtimeMs
            }
        }

        override fun onMediaItemTransition(
            eventTime: AnalyticsListener.EventTime,
            mediaItem: MediaItem?,
            reason: Int
        ) {
            currentSourceSinceElapsedMs = eventTime.realtimeMs
        }

        override fun onPlayerError(
            eventTime: AnalyticsListener.EventTime,
            error: PlaybackException
        ) {
            if (eventTime.realtimeMs < currentSourceSinceElapsedMs) return
            handlePlayerError(error)
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long
        ) {
            if (!canAutoAct() || playError != null || isCatchup) return
            if (player.playbackState != Player.STATE_READY) return
            val nowMs = now()
            if (droppedWindowStartMs == 0L ||
                nowMs - droppedWindowStartMs > AutoSwitchPolicy.DROPPED_FRAMES_WINDOW_MS
            ) {
                droppedWindowStartMs = nowMs
                droppedInWindow = 0
            }
            droppedInWindow += droppedFrames
            if (!droppedFramesActionDone &&
                AutoSwitchPolicy.isSevereDroppedFrames(droppedInWindow)
            ) {
                droppedFramesActionDone = true
                onSevereDroppedFrames()
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            buffering = state == Player.STATE_BUFFERING
            when (state) {
                Player.STATE_READY -> {
                    playError = null
                    hasBeenReady = true
                    behindLiveResyncCount = 0
                    liveResyncInProgress = false
                    stallNoticeShown = false
                    if (isCatchup) catchupStatus = null
                    startupJob?.cancel(); startupJob = null
                    stallJob?.cancel(); stallJob = null
                    startFreezeWatchdog()
                    scheduleNoAudioCheck()
                }
                Player.STATE_BUFFERING -> {
                    // 重同步期间不按卡顿排 stallJob：位置本来就没推进，等重同步超时兜底判定
                    if (hasBeenReady && !liveResyncInProgress && canAutoAct()) {
                        armStallTimerForBuffering()
                    }
                }
                Player.STATE_ENDED -> {
                    stallJob?.cancel(); stallJob = null
                    freezeJob?.cancel(); freezeJob = null
                    if (isCatchup) {
                        // 回看播完明确提示，不自动跳直播（用户可能想重看/选别的节目）
                        buffering = false
                        catchupStatus = "回看已播完，可返回直播"
                        notifySwitch("回看已播完，可返回直播")
                    } else if (hasBeenReady && playError == null && canAutoAct()) {
                        // 直播断流：自动切线/重连，不黑屏无提示；暂停/后台不唤醒
                        if (!autoSwitchToNext("断流")) {
                            buffering = false
                            playError = "播放已结束（服务器断流），可重试或手动切线路"
                        }
                    }
                }
                Player.STATE_IDLE -> {
                    stallJob?.cancel(); stallJob = null
                }
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            stableJob?.cancel(); stableJob = null
            if (playing && !isCatchup) {
                // 一出声就记为上次线路：切到别的频道再切回、或重启软件后，
                // playChannelAt 经 preferredLineIndex 直接用这条线，不用等
                // 30 秒稳定——否则 30 秒内切走/重启就丢了。播失败的线不会
                // 走到这里（失败不进 playing）；卡顿后自动切走的线，出声
                // 时会再记新线覆盖。30 秒稳定记录仍保留作“好线路”兜底。
                val idx = currentIndex
                val line = currentLine
                channels.getOrNull(idx)?.lines?.getOrNull(line)?.let {
                    store.savePreferredLine(channels[idx].key, it.url)
                }
                // 稳定播放满 30 秒才记住这条好线路（回看 URL 不记）；
                // idx/line 复用上面已声明的两个变量
                stableJob = scope.launch {
                    delay(AutoSwitchPolicy.STABLE_RECORD_MS)
                    val ch = channels.getOrNull(idx) ?: return@launch
                    if (currentIndex == idx && currentLine == line && isPlaying &&
                        canAutoAct()
                    ) {
                        ch.lines.getOrNull(line)?.let { store.savePreferredLine(ch.key, it.url) }
                    }
                }
            }
        }

        /**
         * 卡在 IDLE 的恢复：BEHIND_LIVE_WINDOW 重同步退避期间用户暂停或退
         * 后台，resyncJob 到点因 canAutoAct() 直接作废（清重同步标记与转圈），
         * 而播放器已因致命错误回到 IDLE、playError 又是 null；此时再按播放
         * （playWhenReady false→true）只改标志位，IDLE 下 play() 不触发
         * prepare，播放器永远停在 IDLE、无错误无转圈，只能手动重试。
         * 这里在用户恢复播放意图时认出这种死机状态并重播当前线路。
         * 守卫说明：正常起播时 buffering=true（playUrl 里先置位、后调
         * play()），失败卡/拦截分支都写了 playError，启动前 currentIndex=-1，
         * 都不会误触；回看走重连/报错分支、到不了这种状态，这里也不碰。
         * 同理：直播流在暂停/后台期间走到 STATE_ENDED（断流发生在用户
         * 没看着的时候），恢复播放意图时 play() 在 ENDED 下同样不触发
         * prepare，会一直停在末帧无提示；这里同样重播当前线路（回看播完
         * 是正常结束、提示里已写“可返回直播”，不碰）。
         */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady && playError == null && !isCatchup && currentIndex >= 0 &&
                !buffering &&
                (player.playbackState == Player.STATE_IDLE ||
                    player.playbackState == Player.STATE_ENDED)
            ) {
                playLine(currentIndex, currentLine)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            updateVideoInfo(videoSize.width, videoSize.height)
        }

        override fun onTracksChanged(tracks: Tracks) {
            val format = tracks.groups
                .firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                ?.let { group ->
                    (0 until group.length).firstOrNull { group.isTrackSelected(it) }
                        ?.let { group.getTrackFormat(it) }
                }
            if (format != null && format.width > 0) {
                val bitrate = if (format.bitrate > 0)
                    " · %.1f Mbps".format(format.bitrate / 1_000_000f) else ""
                videoInfo = "${format.width}×${format.height}$bitrate"
            }
            updateTrackOptions(tracks)
            applyRememberedTracks()
        }

    }

    /**
     * 播放错误处理（唯一入口：AnalyticsListener.onPlayerError，带 EventTime
     * 做迟到归因；Player.Listener 不再重写 onPlayerError，避免同一错误
     * 处理两次）。
     */
    private fun handlePlayerError(error: PlaybackException) {
            // 迟到错误防护：用户已换台后，旧源的错误回调可能晚到；
            // 此时播放器当前 mediaItem 已是新频道地址，与旧报错无关，
            // 不处理——否则会把新频道也打上旧频道的失败卡（换台“不起作用”）
            val currentUri = runCatching {
                player.currentMediaItem?.localConfiguration?.uri?.toString()
            }.getOrNull()
            if (currentUri != null && currentUri != PlaybackUrls.encodedUrl(currentPlayUrl) &&
                currentUri != currentPlayUrl
            ) return
            // 迟到错误第二层防护（DNS 报错后换台被旧错误误伤的主因之一）：
            // 上面的 URI 比对并不可靠——playUrl 里先改 currentPlayUrl、后
            // setMediaSource，两行同在主线程、回调插不进来，而
            // currentMediaItem 是异步才更新：迟到错误落在“已更新为新台”
            // 之后就比对通过，照样走进处理，先 cancelAutoJobs() 砍掉新台
            // 的起播/卡顿/冻结计时，再按旧原因给新台打失败卡或切新台的
            // 线路，看起来就是“下一台按了没反应”。
            // 可靠信号是播放器状态：致命错误一定把播放器打回 IDLE，
            // 新台起播后状态是 BUFFERING/READY——此时到的错误不可能是
            // 当前源的，只能是旧源迟到的，直接丢弃。唯一例外是新台也已
            // 失败回 IDLE（两源先后失败），那时按旧原因处理新台与按新
            // 原因处理结果相同（都是切线/报错），可接受。
            if (player.playbackState != Player.STATE_IDLE) return
            val host = PlaybackUrls.hostOf(currentPlayUrl)
            val reason = playbackErrorReason(error)
            cancelAutoJobs()
            // 直播窗口过期：只对直播流同线 seek 到直播边缘重同步，不换线
            // （换线也解决不了窗口问题）；重同步 3 次仍失败才走切线/报错。
            // 暂停/后台不唤醒，直接走通用失败处理（只报错不切线）。
            if (!isCatchup &&
                error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            ) {
                // 点播型 HLS（有确定时长/不是直播流）没有直播窗口可追：不重同步、不切线，
                // 只报错等用户重试/手动切线，防把点播内容误判成直播断流换线。
                if (!isLiveStream()) {
                    liveResyncInProgress = false
                    buffering = false
                    playError = "播放失败：内容已超出可播范围，可重试或手动切线路"
                    return
                }
                // 窗口长度判定：直播窗口短于起播超时（10 秒）属于退化窗口，
                // seek 到边缘会立刻再次过期，重同步无意义，直接走切线/报错。
                val windowMs = liveWindowDurationMs()
                val shortWindow = windowMs != C.TIME_UNSET &&
                    windowMs in 1 until AutoSwitchPolicy.STARTUP_TIMEOUT_MS
                // 统一走 LiveWindowPolicy：次数上限、退避、窗口过短判定都在策略里，
                // AppState 不再手写 3 次/退避毫秒数（与 AutoSwitch.kt 重复定义已删）
                val shouldResync = LiveWindowPolicy.shouldResync(
                    isBehindLiveWindow = true, isCatchup = isCatchup,
                    isVod = !isLiveStream(), resyncCount = behindLiveResyncCount
                )
                if (canAutoAct() && shouldResync && !shortWindow) {
                    behindLiveResyncCount++
                    liveResyncInProgress = true
                    playError = null
                    buffering = true
                    hasBeenReady = false
                    // 退避按策略（0s/2s/5s），窗口偏短（<15 秒）再多等 2 秒，
                    // 避免立刻再次过期；退避期间起播超时不计时（计时从 seek 完成后再起）。
                    val backoffMs = LiveWindowPolicy.resyncBackoffMs(behindLiveResyncCount - 1) +
                        if (windowMs != C.TIME_UNSET && windowMs < 15_000L) 2_000L else 0L
                    notifySwitch("直播窗口已过期，正在重新同步…")
                    resyncJob?.cancel()
                    val event = playEvent
                    resyncJob = scope.launch {
                        delay(backoffMs)
                        if (event != playEvent || !liveResyncInProgress ||
                            !canAutoAct()
                        ) {
                            liveResyncInProgress = false
                            // 同一节目且只是用户暂停/退后台：不等重同步了，清掉转圈状态；
                            // 已换台时新起播自己管 buffering，别动
                            if (event == playEvent && !canAutoAct()) buffering = false
                            return@launch
                        }
                        seekGraceUntilElapsed =
                            SystemClock.elapsedRealtime() + 5_000L
                        val seekOk = runCatching {
                            player.seekToDefaultPosition()
                            player.prepare()
                            player.play()
                        }.isSuccess
                        if (!seekOk) {
                            liveResyncInProgress = false
                            buffering = false
                            playError = "播放失败：直播窗口过期且重同步失败，可重试或手动切线路"
                            return@launch
                        }
                        startFreezeWatchdog()
                        // 重同步超时兜底：seek 完成后再等 10 秒仍不出画面才切线/报错，
                        // 退避等待时间不计入，不无限转圈
                        startupJob?.cancel()
                        startupJob = scope.launch {
                            delay(AutoSwitchPolicy.STARTUP_TIMEOUT_MS)
                            if (event == playEvent && liveResyncInProgress &&
                                !hasBeenReady && playError == null && canAutoAct() &&
                                !autoSwitchToNext("直播重同步超时")
                            ) {
                                liveResyncInProgress = false
                                buffering = false
                                playError = "播放失败：直播窗口过期且重同步超时，可重试或手动切线路"
                            }
                        }
                    }
                    return
                }
                // 重同步次数用完/窗口过短/暂停后台：清重同步标记，走下面的通用失败处理
                // （自动切线或报错；暂停/后台时 autoSwitchToNext 内部因 canAutoAct 拒绝）。
                liveResyncInProgress = false
            }
            // 格式误判兜底：沿 mime 候选链换下一种格式同线重试
            // （无后缀地址 HLS/DASH/普通流都有可能；同线纠错，关自动切线也执行）
            val parsingError = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
            )
            if (parsingError && currentIndex >= 0 && canAutoAct() &&
                mimeChainIndex + 1 < mimeChain.size
            ) {
                notifySwitch("线路 ${currentLine + 1} 格式识别失败，换一种方式重试…")
                playUrl(currentIndex, currentLine, currentPlayUrl, catchupProgramme,
                    auto = true, keepTried = true,
                    mimeChainOverride = mimeChain,
                    mimeChainIndexOverride = mimeChainIndex + 1)
                return
            }
            // RTSP 传输回落：TCP 失败后按 RtspPolicy 用 UDP 同线重试一次，
            // UDP 再失败才走通用失败处理（不再重试）
            if (PlaybackUrls.isRtsp(currentPlayUrl) && !isCatchup &&
                !rtspFallbackTried
            ) {
                val fallback = RtspPolicy.fallbackAfterFailure(rtspTransport)
                if (fallback != null && canAutoAct()) {
                    rtspFallbackTried = true
                    rtspTransport = fallback
                    notifySwitch("RTSP 连接失败，换 UDP 传输重试…")
                    playUrl(currentIndex, currentLine, currentPlayUrl, catchupProgramme,
                        auto = true, keepTried = true,
                        mimeChainOverride = mimeChain,
                        mimeChainIndexOverride = mimeChainIndex)
                    return
                }
            }
            // 回看失败：同回看 URL 重连一次，再失败报错（不切直播）
            if (isCatchup) {
                if (reconnectCatchup("回看播放失败")) return
                buffering = false
                catchupStatus = "回看播放失败，可重试或返回直播"
                playError = "回看播放失败：$reason（服务器 $host），可重试或返回直播"
                return
            }
            // 解码失败先试另一侧解码器同线重试一次，再切线：硬解不支持某编码
            // 时，换到同编码的线路也一样解不了，切线治标不治本；反过来软件
            // 解不动的高码率/4K 流也可能硬解能播，所以两个方向都只试一次。
            // 试用是本次播放临时的（不写 Store、不改用户设置）。MP2 这类
            // 根本没有解码器的编码不在此列——它连选轨都不会被选，不会走到
            // 这里报错，无声走无声检测分支。只在直播做，回看失败仍走上面
            // 的重连一次。
            if (!isCatchup && (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED)
            ) {
                if (tryDecoderTrial("解码失败")) return
            }
            if (autoSwitchEnabled && autoSwitchToNext("播放失败")) return
            // 单线路频道：自动重连一次再报失败（多线路已在上面换线；暂停/后台不唤醒）
            val ch = currentChannel
            if (autoSwitchEnabled && canAutoAct() && ch != null &&
                ch.lines.size <= 1 && !reconnectTried
            ) {
                reconnectTried = true
                notifySwitch("播放失败，正在重连…")
                playLine(currentIndex, currentLine, auto = true, keepTried = true)
                return
            }
            buffering = false
            playError = "播放失败：$reason（服务器 $host）" + dnsSourceHint(error)
        }

    /**
     * 无声检测：出画面 3 秒后查音轨——无音轨、音轨未选中、或音频编码设备
     * 不支持时提示切线路，不再让用户对着有画面没声音干猜。暂停/后台不检测。
     *
     * 无声原因归属（ffprobe 排查思路，ffprobe -v error -show_streams "<地址>"）：
     * - 无 audio stream → 源本身无声，软件修不了，只能换线路/换源；
     * - 有 audio stream，codec 为 MP1/MP2/MP3 → 接了 FFmpeg 扩展后由
     *   FfmpegAudioRenderer 软解直接出声（设备解码器优先，软解只兜底），
     *   正常情况根本不会走到本函数；只有原生库还没编进本版
     *   （FfmpegLibrary.isAvailable() 为 false）时才仍无声，此时按
     *   “软解未启用”提示并允许自动切线（总比一直静音强），原生库
     *   编好后这条分支自然不再触发；
     * - 有 audio stream，codec 为 ac3/eac3/dts/truehd，且本设备无对应解码器
     *   → 设备兼容问题：FFmpeg 扩展只开了 mp3 解码器，解不了这类编码，
     *   只能切到 AAC/MP3 线路，或换支持该编码的设备；
     * - 多条 audio stream，默认选中非主音轨/无语言标签 → 软件选择问题，
     *   靠音轨偏好（AAC 优先、zh/en 优先）与音轨菜单手动选修；
     * - aac/mp3 且轨道已选中仍无声 → 查系统音量/静音/音频焦点/耳机，
     *   不是源与选轨问题。
     * 以上只区分原因归属；本机无真机实测结论，不断言某具体频道属于哪一类。
     */
    private fun scheduleNoAudioCheck() {
        audioCheckJob?.cancel()
        val event = playEvent
        audioCheckJob = scope.launch {
            delay(3_000)
            if (event != playEvent || !canAutoAct() || playError != null) return@launch
            val warning = when {
                unsupportedAudioLabels.isNotEmpty() -> {
                    // MP2/MP1 单独写清：分两种情况——FFmpeg 软解已启用时 MP2
                    // 根本不会出现在这里（轨已被认领）；出现在这里说明本版
                    // 没编进原生库，软解未启用，才仍无声。不要再写“本设备
                    // 没有 MP2 解码器所以无声”一笔带过，用户分不清是设备
                    // 不行还是本版没编软解。
                    if (unsupportedAudioLabels.all { AudioCodecPolicy.isMpegAudio(it) }) {
                        if (FfmpegLibrary.isAvailable()) {
                            // 软解明明可用却仍无声：不是编码问题，别误导用户换线
                            "当前线路音频为 ${unsupportedAudioLabels.joinToString("、")}，" +
                                "软解已启用但仍无声，可能是源本身异常，可切线路试试"
                        } else {
                            "当前线路音频为 ${unsupportedAudioLabels.joinToString("、")}，" +
                                "本设备没有对应解码器且本版未启用 FFmpeg 软解所以无声，" +
                                "可切到 AAC 线路试试"
                        }
                    } else {
                        "当前线路音频为 ${unsupportedAudioLabels.joinToString("、")}，" +
                            "本设备没有对应解码器所以无声，可切线路试试"
                    }
                }
                audioTracks.isEmpty() ->
                    "当前线路没有音轨，可能无声，可切线路试试"
                audioTracks.none { it.selected } ->
                    "当前线路音轨未选中，可能无声，可在音轨菜单选择或切线路"
                else -> null
            }
            if (warning == null) {
                noAudioWarning = null
                return@launch
            }
            // 编码不支持时自动切线（2026-12-18 改方案）：MP1/MP2/MP3 不再
            // 无条件切线——FFmpeg 软解编进 APK 后这些编码直接出声，切线
            // 反而把能播的线路换掉（用户反馈“MP2 还是没声音而且直接就
            // 切其他线路了”，根因就是这里）。新规则见
            // AudioCodecPolicy.shouldAutoSwitchForUnsupported：
            // 只有 FFmpeg 也解不了的编码（AC3/DTS/EAC3 等），或软解库
            // 没编进本版（FfmpegLibrary.isAvailable() 为 false）时，
            // 才自动切线；MP2 + 软解可用时不切。单线路、关了自动切线、
            // 回看时只提示不切；切完一圈仍无声就停在当前线路只留提示，
            // 不报失败卡（画面还在播，报失败卡会把能看的画面掐掉）。
            // triedLines 保证每条线最多试一次，不循环。
            if (unsupportedAudioLabels.isNotEmpty() && autoSwitchEnabled &&
                !isCatchup && canAutoAct() &&
                AudioCodecPolicy.shouldAutoSwitchForUnsupported(
                    unsupportedAudioLabels, FfmpegLibrary.isAvailable()
                )
            ) {
                val next = AutoSwitchPolicy.nextUntriedLine(
                    currentLine, currentChannel?.lines?.size ?: 0, triedLines
                )
                if (next != null) {
                    // 切线原因写清是“软解也解不了”还是“本版没编软解”，
                    // 别让用户以为 MP2 永远播不了。
                    val reason = if (unsupportedAudioLabels.all { AudioCodecPolicy.isMpegAudio(it) }) {
                        "本版未启用 FFmpeg 软解，本设备也没有对应解码器"
                    } else {
                        "本设备没有对应解码器（FFmpeg 软解只支持 MP1/MP2/MP3）"
                    }
                    notifySwitch(
                        "当前线路音频为 ${unsupportedAudioLabels.joinToString("、")}，" +
                            "$reason，已自动切换到线路 ${next + 1}"
                    )
                    playLine(currentIndex, next, auto = true)
                    return@launch
                }
            }
            if (noAudioWarning != warning) {
                noAudioWarning = warning
                notifySwitch(warning)
            }
        }
    }

    init {
        player.addListener(listener)
        player.addAnalyticsListener(analyticsListener)
        ensureUpstreamSources()
        if (AppDistribution.HAS_DEFAULT_SOURCE) seedHuashijieSource()
        if (store.autoCheckUpdate) checkForUpdate(silent = true)
    }

    /**
     * 自用版启动补加上游订阅源（后台跑，不阻塞播放）：
     * 只在打开 App 时做这一次，没有定时器、没有每天定时任务；真正的
     * 拉取发生在 MainActivity 启动时调的 refresh()（缓存先行、再联网
     * 拉一次），这里只负责“订阅表里有没有这 5 个上游地址”。
     * 流程：先算用户删掉的上游源（曾入库、现在订阅里没了）记入 removed
     * 不再补加；缺失的上游源并行走现有订阅预检
     * （SourcePrecheck.checkRemote：拉取走 Fetcher 镜像兜底 + 30 秒
     * 总时限、格式/条数校验、首/中/末 3 条线路抽测），通过的才入库，
     * 失败的本启动跳过、下次打开再试；入库后 refresh() 一次。
     * 任一源失败不影响其他源、不清空本地旧频道、不弹失败卡、不打断播放。
     * 旧版自用版升级上来时：已播种的本地源「云幕直播精选」原样保留作
     * 兜底（与上游源同名频道合并去重，不同 URL 的旧线路会多留一条，
     * 播失败自动切线），不删、不丢现有频道。
     */
    private fun ensureUpstreamSources() {
        if (!AppDistribution.HAS_DEFAULT_SOURCE) return
        val upstream = AppDistribution.UPSTREAM_SOURCES
        if (upstream.isEmpty()) return
        scope.launch {
            runCatching {
                val existing = store.loadSources()
                // loadSources 逐条容错：有条目损坏被跳过时列表不完整，此时不能把
                // “曾入库、现在没了”当成用户亲手删掉，否则坏掉的上游源永远加不回来
                val loadClean = store.skippedBadSources == 0 &&
                    store.droppedLegacySources == 0
                val existingNorm = existing
                    .map { UpstreamSourcePlan.normalize(it.url) }.toSet()
                val added = store.upstreamAddedUrls.toMutableSet()
                val removed = store.upstreamRemovedUrls.toMutableSet()
                // 已在订阅表里的上游源也记入 added：升级上来的用户可能早已
                // 手动加过这 5 个源，它们从没经过本轮入库、added 里没有；
                // 不补记的话，用户以后在设置里删掉其中一个，下次启动会因
                // “added 里没有、订阅里也没了”被当成缺失重新补加，删源复活。
                // 只补记“已在表里”的，removed 里的仍不补。
                val alreadyPresent = UpstreamSourcePlan.alreadyPresent(upstream, existingNorm)
                if (alreadyPresent.isNotEmpty() && !added.containsAll(alreadyPresent)) {
                    added += alreadyPresent
                    store.upstreamAddedUrls = added
                }
                // 用户在设置里删掉的上游源：曾入库、现在订阅里找不到了
                val deletedByUser = if (loadClean) {
                    UpstreamSourcePlan.removedByUser(added, existingNorm)
                } else emptySet()
                if (deletedByUser.isNotEmpty()) {
                    removed += deletedByUser
                    added -= deletedByUser
                    store.upstreamRemovedUrls = removed
                    store.upstreamAddedUrls = added
                }
                val missing = UpstreamSourcePlan.toAdd(upstream, existingNorm, removed)
                var addedAny = false
                if (missing.isNotEmpty()) {
                    // 并行预检：5 个源各走镜像兜底与总时限，互不拖累；
                    // 预检通过的会把全文写进订阅缓存，入库后 refresh() 先从缓存出频道
                    val passed = coroutineScope {
                        missing.map { (name, url) ->
                            async {
                                val result = runCatching {
                                    SourcePrecheck.checkRemote(
                                        url, store.globalUserAgent, store
                                    )
                                }.getOrElse {
                                    // 取消异常不吞：AppState 释放时预检应随之停下，
                                    // 吞掉会让取消后还继续写订阅表、调 refresh()
                                    if (it is kotlinx.coroutines.CancellationException) throw it
                                    null
                                }
                                if (result is SourceCheckResult.Ok) name to url else null
                            }
                        }.awaitAll().filterNotNull()
                    }
                    if (passed.isNotEmpty()) {
                        // 保存前再读一次订阅表再合并：预检耗时几秒到几十秒，
                        // 这段时间用户在设置里新增的订阅不能被“预检前那份 + 新源”
                        // 的旧快照覆盖掉
                        val latest = store.loadSources()
                        val latestNorm = latest
                            .map { UpstreamSourcePlan.normalize(it.url) }.toSet()
                        val fresh = passed.filter { (_, url) ->
                            UpstreamSourcePlan.normalize(url) !in latestNorm
                        }
                        if (fresh.isNotEmpty()) {
                            // 只追加不覆盖：用户自己的订阅与旧本地源原样保留
                            val merged = latest + fresh.map { (name, url) ->
                                SourceConfig(name, url)
                            }
                            store.saveSources(merged)
                            added += fresh.map { (_, url) ->
                                UpstreamSourcePlan.normalize(url)
                            }
                            store.upstreamAddedUrls = added
                            addedAny = true
                        }
                    }
                }
                // 兜底：5 个上游源一个都没加上、且当前一个订阅都没有时，
                // 播种包内旧精简源离线看；已有订阅（用户自己的或旧本地源）
                // 时不播种。播种过的本地源被用户删掉后不再重种（标志在
                // seedLocalFallback 里只在真正播种成功时记）。
                if (!addedAny && store.loadSources().isEmpty()) {
                    seedLocalFallback()
                }
                if (addedAny) refresh()
            }
        }
    }

    /**
     * 离线兜底播种（只在上游源全挂且无任何订阅时走一次）：
     * 把个人版 assets 里的 default_playlist.m3u 经 importLocalSource
     * 导入为本地源。已有订阅时不播种（也不记标志，以后删光了还能兜底）。
     * 播种失败（assets 缺失/内容无频道/写入失败）不崩溃、不记标志，
     * 回落到公开版行为（引导自加订阅），下次启动再试。
     * 标志用 defaultFallbackSeeded：旧标志 defaultSourceSeeded 在老版本里
     * “已有任意订阅时”就记 true，升级用户拿它判断会永远播种不到兜底源。
     */
    private fun seedLocalFallback() {
        if (store.defaultFallbackSeeded) return
        // 保存前再确认一次订阅表：检查与写入之间用户在设置里新增了订阅，
        // 直接 saveSources(listOf(本地源)) 会把刚加的源覆盖掉
        val current = store.loadSources()
        if (current.isNotEmpty()) return
        val text = runCatching {
            context.assets.open("default_playlist.m3u")
                .bufferedReader(Charsets.UTF_8).readText()
        }.getOrNull() ?: return
        if (!text.contains("#EXTINF")) return
        runCatching {
            val source = store.importLocalSource("云幕直播精选", text)
            // 再读一次：导入文件读盘的几毫秒里也可能有人加源，追加不覆盖
            val latest = store.loadSources()
            if (latest.isEmpty()) {
                store.saveSources(listOf(source))
                store.defaultFallbackSeeded = true
            }
            // 有人刚加了源：不播种、不记标志，下次无订阅时还能兜底；
            // 刚导入的本地文件成孤儿文件，由备份恢复时的
            // pruneOrphanLocalSources 清理（不常驻也无大碍，仅一份小 m3u）
        }
    }

    /**
     * 华视界本地源播种（自用版 v1.0.5 起，启动时跑一次）：
     * 把个人版 assets 里的 huashijie_playlist.m3u（51 台，地址是
     * huashijie.tv 的 live_resolve.php 解析链接，播放时现取直播流）
     * 经 importLocalSource 导入为名为「华视界」的本地订阅源，追加到
     * 现有订阅表末尾，不覆盖用户自己的订阅与上游源。
     * 与离线兜底播种不同：已有订阅时也播种（升级用户已有 5 个上游源，
     * 也要能看到华视界）；只播种一次，用户删掉后不再重种。
     * 播种失败（assets 缺失/内容无频道/写入失败）不崩溃、不记标志，
     * 下次启动再试。公开版包内无此 assets 文件，读不到直接返回。
     * 风险提示：解析链接每次播放都要现取一次流（实测约 6 秒），且
     * 该站曾对非浏览器 UA 返回 403；播放与预检用的都是全局浏览器 UA
     *（store.globalUserAgent），真机能不能播以实测为准。
     */
    private fun seedHuashijieSource() {
        if (store.huashijieSeeded) return
        val text = runCatching {
            context.assets.open("huashijie_playlist.m3u")
                .bufferedReader(Charsets.UTF_8).readText()
        }.getOrNull() ?: return
        if (!text.contains("#EXTINF")) return
        runCatching {
            // 已有同名源（用户自己导入过、或上次播种后标志没记上）不重复播种
            if (store.loadSources().any { it.name == "华视界" }) {
                store.huashijieSeeded = true
                return
            }
            val source = store.importLocalSource("华视界", text)
            // 保存前再读一次：导入的几毫秒里用户在设置里新增了订阅，
            // 直接用旧快照追加会把刚加的源覆盖掉
            val latest = store.loadSources()
            if (latest.any { it.name == "华视界" }) {
                store.huashijieSeeded = true
                return
            }
            store.saveSources(latest + source)
            store.huashijieSeeded = true
        }
    }

    fun release() {
        cancelAutoJobs()
        loadJob?.cancel(); loadJob = null
        updateJob?.cancel(); updateJob = null
        reminderJob?.cancel(); reminderJob = null
        player.removeListener(listener)
        player.removeAnalyticsListener(analyticsListener)
        player.release()
    }

    var preferSoftwareDecoder by mutableStateOf(store.preferSoftwareDecoder)
        private set

    fun updatePreferSoftwareDecoder(enabled: Boolean) {
        if (preferSoftwareDecoder == enabled) return
        preferSoftwareDecoder = enabled
        store.preferSoftwareDecoder = enabled
        // 用户亲手改了方向：本次播放的临时试用作废，以用户选择为准
        decoderOverride = null
        // 切换后重播当前节目使新解码方式立即生效；暂停/后台不唤醒，
        // 下次手动播放时解码器选择器会读到新设置自然生效
        if (currentIndex >= 0 && canAutoAct()) {
            val programme = catchupProgramme
            if (programme != null) {
                playUrl(currentIndex, currentLine, currentPlayUrl, programme,
                    auto = true, keepTried = true,
                    mimeChainOverride = mimeChain, mimeChainIndexOverride = mimeChainIndex)
            } else {
                playLine(currentIndex, currentLine, auto = true, keepTried = true)
            }
        }
    }

    // ---- 节目预约提醒（借鉴超级直播节目预约）----
    data class Reminder(val channelKey: String, val channelName: String,
                        val title: String, val startMs: Long)
    var reminders by mutableStateOf<List<Reminder>>(emptyList())
        private set

    private var reminderJob: Job? = null

    init { loadReminders() }

    fun isReminded(channel: Channel, programme: Programme): Boolean =
        reminders.any { it.channelKey == channel.key && it.startMs == programme.startMs }

    /**
     * 未来节目确认键预约/取消；到点前 1 分钟弹提示。
     * 返回 true=已预约，false=已取消或未预约成功（已播节目/达到上限，原因走 switchNotice 提示）。
     */
    fun toggleReminder(channel: Channel, programme: Programme): Boolean {
        val exists = isReminded(channel, programme)
        if (!exists) {
            if (programme.startMs < System.currentTimeMillis() - 60_000) {
                notifySwitch("该节目已开始或已播完，不能预约")
                return false
            }
            if (reminders.size >= MAX_REMINDERS) {
                notifySwitch("预约已达上限 $MAX_REMINDERS 条，请先取消部分预约")
                return false
            }
        }
        reminders = if (exists) reminders.filterNot {
            it.channelKey == channel.key && it.startMs == programme.startMs
        } else reminders + Reminder(channel.key, channel.name, programme.title, programme.startMs)
        store.saveReminders(reminders.map {
            ReminderRecord(it.channelKey, it.channelName, it.title, it.startMs)
        })
        return !exists
    }

    /** 从 Store 重读预约并重启提醒任务（备份恢复后也走这里同步） */
    fun loadReminders() {
        val now = System.currentTimeMillis()
        // 去重（同频道同时刻只留一条）+ 按开始时间排序 + 上限截断，防备份导入海量预约；
        // 按开始时间升序取前 MAX_REMINDERS 条，丢弃的是最晚的
        val valid = store.loadReminders()
            .map { Reminder(it.channelKey, it.channelName, it.title, it.startMs) }
            .filter { it.startMs > now - 60_000 }
            .distinctBy { it.channelKey to it.startMs }
            .sortedBy { it.startMs }
        val kept = valid.take(MAX_REMINDERS)
        if (valid.size > kept.size) {
            // 超限截断要落盘回 Store：只提示不保存的话下次启动还会再提示一次；
            // Store 自身上限是 200（Data.kt），AppState 侧统一按 100 截断
            store.saveReminders(kept.map {
                ReminderRecord(it.channelKey, it.channelName, it.title, it.startMs)
            })
            reminders = kept
            notifySwitch(
                "预约超过上限 $MAX_REMINDERS 条，已保留最早的 $MAX_REMINDERS 条，" +
                    "丢弃最晚的 ${valid.size - kept.size} 条"
            )
        } else {
            reminders = kept
        }
        reminderJob?.cancel()
        reminderJob = scope.launch {
            while (true) {
                delay(20_000)
                val t = System.currentTimeMillis()
                val due = reminders.filter { it.startMs in t - 60_000..t + 60_000 }
                if (due.isNotEmpty()) {
                    // 同分钟多条预约合并一条提示列全部，避免逐条覆盖只看到最后一条
                    notifySwitch(
                        if (due.size == 1) {
                            "预约节目「${due[0].title}」即将开始（${due[0].channelName}）"
                        } else {
                            "预约节目即将开始：" + due.joinToString("；") {
                                "「${it.title}」（${it.channelName}）"
                            }
                        }
                    )
                    reminders = reminders - due.toSet()
                    store.saveReminders(reminders.map {
                        ReminderRecord(it.channelKey, it.channelName, it.title, it.startMs)
                    })
                }
            }
        }
    }

    fun updateAutoSwitchEnabled(enabled: Boolean) {
        autoSwitchEnabled = enabled
        store.autoSwitchLine = enabled
        // 不取消起播/卡顿计时任务：它们到点按当前开关分支，
        // 关自动切线时改为超时提示，开回来则继续自动切线
    }

    /**
     * 该频道记住的上次线路下标（无记录或线路已不在订阅中时，优先最高分辨率线路，
     * 无分辨率标记时返回首条）。记录来源有三处：手动切线路时立即记、出声时
     * 立即记上次线路、稳定播放 30 秒记好线路——三者都写同一张 preferred_lines
     * 表（按 URL 存，换源后 URL 不在新源里自动回落默认优选；备份含这张表）。
     * 只选下标、不重排 lines：重排会改动 currentLine / triedLines 的下标语义，
     * 自动切线与记住的好线路（按 URL 存）都会错位。
     */
    fun preferredLineIndex(channel: Channel): Int {
        val url = store.preferredLineUrl(channel.key)
        if (url != null) {
            val idx = channel.lines.indexOfFirst { it.url == url }
            if (idx >= 0) return idx
        }
        var bestIdx = 0
        var bestRes = -1
        channel.lines.forEachIndexed { i, line ->
            if (line.resolution > bestRes) {
                bestRes = line.resolution
                bestIdx = i
            }
        }
        return bestIdx
    }

    // ---- 音轨 / 字幕切换 ----
    private fun trackLabel(format: androidx.media3.common.Format, index: Int, kind: String): String {
        val lang = format.language?.takeIf { it.isNotBlank() && it != "und" }
        val label = format.label?.takeIf { it.isNotBlank() }
        val base = label ?: lang ?: "$kind ${index + 1}"
        val extra = when {
            kind == "音轨" && format.channelCount > 0 -> " · ${format.channelCount} 声道"
            else -> ""
        }
        return base + extra
    }

    private fun trackId(format: androidx.media3.common.Format): String =
        "${format.language.orEmpty()}|${format.label.orEmpty()}|${format.codecs.orEmpty()}"

    private fun updateTrackOptions(tracks: Tracks) {
        fun options(type: Int, kind: String): List<TrackOption> {
            val list = mutableListOf<TrackOption>()
            tracks.groups.forEachIndexed { gi, group ->
                if (group.type != type) return@forEachIndexed
                for (ti in 0 until group.length) {
                    if (!group.isTrackSupported(ti)) continue
                    val format = group.getTrackFormat(ti)
                    list += TrackOption(
                        groupIndex = gi,
                        trackIndex = ti,
                        label = trackLabel(format, list.size, kind),
                        id = trackId(format),
                        selected = group.isTrackSelected(ti)
                    )
                }
            }
            return list
        }
        audioTracks = options(C.TRACK_TYPE_AUDIO, "音轨")
        subtitleTracks = options(C.TRACK_TYPE_TEXT, "字幕")
        // 存在但设备不支持的音频轨单独收集（options() 里因 isTrackSupported
        // 为 false 被跳过）：无声时才能区分“源没给音轨”和“给了但解不了”，
        // 后者不报 onPlayerError，只剩有画面没声音，不记下来就永远误报。
        // 存显示名（mime + CODECS 一起判断：TS 里 MP2 报 audio/mpeg-L2，
        // HLS 里可能只在 CODECS 写 mp2，见 AudioCodecPolicy）。
        unsupportedAudioLabels = buildList {
            tracks.groups.forEach { group ->
                if (group.type != C.TRACK_TYPE_AUDIO) return@forEach
                for (ti in 0 until group.length) {
                    if (!group.isTrackSupported(ti)) {
                        val format = group.getTrackFormat(ti)
                        add(
                            AudioCodecPolicy.displayName(
                                format.sampleMimeType, format.codecs
                            )
                        )
                    }
                }
            }
        }.distinct()
        subtitlesOff = player.trackSelectionParameters.disabledTrackTypes
            .contains(C.TRACK_TYPE_TEXT) ||
            (subtitleTracks.isNotEmpty() && subtitleTracks.none { it.selected })
    }

    /**
     * 选择音轨/字幕轨并按频道记住（字幕传 null 表示关闭字幕；音轨传 null 无效）。
     * 点击时校验轨道仍存在且受支持（列表可能是切台前的旧快照），
     * 校验不过返回 false 并提示，不套用失效覆盖（防没声音/崩溃）。
     */
    fun selectTrack(isAudio: Boolean, option: TrackOption?): Boolean {
        val type = if (isAudio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        if (option == null && isAudio) return false
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(type, true)
        } else {
            val currentOptions = if (isAudio) audioTracks else subtitleTracks
            val stillListed = currentOptions.any {
                it.groupIndex == option.groupIndex &&
                    it.trackIndex == option.trackIndex && it.id == option.id
            }
            val group = player.currentTracks.groups.getOrNull(option.groupIndex)
            val valid = stillListed && group != null && group.type == type &&
                option.trackIndex in 0 until group.length &&
                group.isTrackSupported(option.trackIndex)
            if (!valid || group == null) {
                notifySwitch("该轨道已变化，请重新打开音轨/字幕菜单选择")
                return false
            }
            builder.setTrackTypeDisabled(type, false)
            builder.setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
            )
        }
        player.trackSelectionParameters = builder.build()
        currentChannel?.let { ch ->
            val (audioId, subId) = store.trackPref(ch.key)
            if (isAudio) {
                store.saveTrackPref(ch.key, option?.id, subId)
            } else {
                store.saveTrackPref(ch.key, audioId, option?.id ?: SUBTITLE_OFF)
            }
        }
        if (isAudio && option != null) noAudioWarning = null
        return true
    }

    /**
     * 每次起播轨道就绪后，套用该频道记住的音轨/字幕。
     * 记住的轨道还没出现时不标记完成，轨道晚到（字幕轨常见）时下次回调再套。
     */
    private fun applyRememberedTracks() {
        if (trackPrefAppliedFor == playEvent) return
        if (audioTracks.isEmpty() && subtitleTracks.isEmpty()) return
        val ch = currentChannel ?: return
        val (audioId, subId) = store.trackPref(ch.key)
        if (audioId == null && subId == null) {
            trackPrefAppliedFor = playEvent
            return
        }
        val audioReady = audioId == null || audioTracks.any { it.id == audioId }
        val subReady = subId == null || subId == SUBTITLE_OFF ||
            subtitleTracks.any { it.id == subId }
        if (audioReady && subReady) trackPrefAppliedFor = playEvent
        val builder = player.trackSelectionParameters.buildUpon()
        var changed = false
        if (audioId != null) {
            audioTracks.firstOrNull { it.id == audioId && !it.selected }?.let { opt ->
                val group = player.currentTracks.groups.getOrNull(opt.groupIndex)
                if (group != null && group.type == C.TRACK_TYPE_AUDIO &&
                    opt.trackIndex in 0 until group.length &&
                    group.isTrackSupported(opt.trackIndex)
                ) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    builder.setOverrideForType(
                        TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex)
                    )
                    changed = true
                }
            }
        }
        if (subId == SUBTITLE_OFF) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            changed = true
        } else if (subId != null) {
            subtitleTracks.firstOrNull { it.id == subId && !it.selected }?.let { opt ->
                val group = player.currentTracks.groups.getOrNull(opt.groupIndex)
                if (group != null && group.type == C.TRACK_TYPE_TEXT &&
                    opt.trackIndex in 0 until group.length &&
                    group.isTrackSupported(opt.trackIndex)
                ) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    builder.setOverrideForType(
                        TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex)
                    )
                    changed = true
                }
            }
        }
        if (changed) player.trackSelectionParameters = builder.build()
    }

    /**
     * 备份恢复后：同步全部设置并立即生效，再刷新订阅。
     * 覆盖：收藏/最近/隐藏/排序/自动切线/解码方式/预约/更新检查开关；
     * 解码方式变了且正在播则重播当前节目；自动检查更新开则立即查一次；
     * EPG 自动地址作废重解析。TV 比例/面板时长等 UI 直读 Store 的设置
     * 由 UI 重读 Store 生效（不在 AppState 持有）。
     */
    fun applyRestoredBackup() {
        // 备份恢复的订阅超上限：只留前 50 个并提示（与 loadAll 的加载上限一致，
        // 否则设置页存 50+ 但实际只加载前 50 个，显示与加载对不上；
        // Backup.import 本身不限量，截断只能在 AppState 侧做）
        val restoredSources = store.loadSources()
        if (restoredSources.size > MAX_SOURCES) {
            store.saveSources(restoredSources.take(MAX_SOURCES))
            // 被截掉的本地源文件也要删：saveSources 只清缓存不删本地文件，
            // Backup 阶段 4 的 prune 按恢复前的全量 newUrls 保留过这些文件，
            // 此后无人再调 prune，不删就永久成孤儿（每个可达 MB 级）
            restoredSources.drop(MAX_SOURCES).forEach { dropped ->
                if (store.isLocalSource(dropped.url)) {
                    store.deleteLocalSourceFile(dropped.url)
                }
            }
            notifySwitch(
                "备份含 ${restoredSources.size} 个订阅源，超过上限 $MAX_SOURCES 个，" +
                    "仅恢复前 $MAX_SOURCES 个"
            )
        }
        val storedFavorites = store.loadStringSet("favorites")
        val restoredOrder = store.loadFavoriteOrder()
        favorites.clear()
        favorites.addAll(restoredOrder.distinct().filter { it in storedFavorites })
        favorites.addAll(storedFavorites.filter { it !in favorites })
        favoriteOrder.clear()
        favoriteOrder.addAll(favorites)
        recent.clear()
        recent.addAll(store.loadRecent().distinct().take(30))
        hiddenChannels.clear()
        hiddenChannels.addAll(store.loadHiddenChannels().distinct())
        deletedChannels.clear()
        deletedChannels.addAll(store.loadDeletedChannels().distinct())
        channelSortMode = store.channelSortMode.coerceIn(0, 2)
        autoCheckUpdateEnabled = store.autoCheckUpdate
        autoSwitchEnabled = store.autoSwitchLine
        loadReminders()
        // EPG 重新解析：清掉旧源自动采用记录的展示状态，刷新时按恢复后的设置重选
        lastEpgUrl = ""
        epg = null
        // 解码方式立即生效：变了且正在播（非暂停/后台）重播当前节目
        val restoredDecoder = store.preferSoftwareDecoder
        if (restoredDecoder != preferSoftwareDecoder) {
            preferSoftwareDecoder = restoredDecoder
            decoderOverride = null
            if (currentIndex >= 0 && canAutoAct()) {
                val programme = catchupProgramme
                if (programme != null) {
                    playUrl(currentIndex, currentLine, currentPlayUrl, programme,
                        auto = true, keepTried = true,
                        mimeChainOverride = mimeChain,
                        mimeChainIndexOverride = mimeChainIndex)
                } else {
                    playLine(currentIndex, currentLine, auto = true, keepTried = true)
                }
            }
        }
        if (autoCheckUpdateEnabled) checkForUpdate(silent = true)
        refresh()
    }

    private fun updateVideoInfo(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val existing = videoInfo
        val bitratePart = existing?.substringAfter(" · ", "")?.takeIf { it.isNotBlank() }
        videoInfo = if (bitratePart != null) "$width×$height · $bitratePart" else "$width×$height"
    }

    val currentChannel: Channel? get() = channels.getOrNull(currentIndex)

    fun isFavorite(channel: Channel): Boolean = favorites.contains(channel.key)

    fun toggleFavorite(channel: Channel) {
        if (favorites.contains(channel.key)) favorites.remove(channel.key)
        else favorites.add(channel.key)
        favoriteOrder.clear()
        favoriteOrder.addAll(favorites)
        store.saveStringSet("favorites", favorites.toSet())
        store.saveFavoriteOrder(favoriteOrder)
    }

    /** 收藏列表内上移/下移（delta -1 上移、+1 下移），越界不处理 */
    fun moveFavorite(channel: Channel, delta: Int) {
        val from = favorites.indexOf(channel.key)
        if (from < 0) return
        val to = from + delta
        if (to !in favorites.indices) return
        favorites.removeAt(from)
        favorites.add(to, channel.key)
        favoriteOrder.clear()
        favoriteOrder.addAll(favorites)
        store.saveFavoriteOrder(favoriteOrder)
    }

    // 频道 key -> 全局下标索引缓存：channels 引用变化时重建，列表查询 O(1) 定位
    private var indexCacheFor: List<Channel>? = null
    private var indexByKey: Map<String, Int> = emptyMap()

    private fun channelIndexByKey(): Map<String, Int> {
        val snapshot = channels
        if (indexCacheFor !== snapshot) {
            indexCacheFor = snapshot
            indexByKey = HashMap<String, Int>(snapshot.size * 2).apply {
                snapshot.forEachIndexed { i, ch -> if (ch.key !in this) put(ch.key, i) }
            }
        }
        return indexByKey
    }

    /** 按收藏顺序返回收藏频道（隐藏/删除的收藏不在此列出） */
    fun favoriteChannels(): List<Channel> {
        val snapshot = channels
        val index = channelIndexByKey()
        val excluded = hiddenChannels.toSet() + deletedChannels.toSet()
        return favorites.toList().mapNotNull { key ->
            index[key]?.let { snapshot.getOrNull(it) }
        }.filter { it.key !in excluded }
    }

    fun isHidden(channel: Channel): Boolean = hiddenChannels.contains(channel.key)

    /** 隐藏/取消隐藏频道；隐藏正在播放的频道不中断播放 */
    fun toggleHidden(channel: Channel) {
        if (hiddenChannels.contains(channel.key)) hiddenChannels.remove(channel.key)
        else hiddenChannels.add(channel.key)
        store.saveHiddenChannels(hiddenChannels.toSet())
    }

    fun isDeleted(channel: Channel): Boolean = deletedChannels.contains(channel.key)

    /**
     * 删除频道（点即删，不弹二次确认弹窗；误删在「已删除」分组点一下恢复）：
     * 记入已删除集合并持久化，同时清掉它的隐藏位（删了就不用再占隐藏位，
     * 恢复后直接可见）。删正在播的频道自动切到下一台（“全部”可见顺序里
     * 被删台之后的第一个，没有之后了就回到第一台）；一台都不剩就停播。
     */
    fun deleteChannel(channel: Channel) {
        if (deletedChannels.contains(channel.key)) return
        val idx = channels.indexOfFirst { it.key == channel.key }
        val wasPlaying = idx >= 0 && idx == currentIndex
        // 先按未删顺序找下一台（再记删除，否则下一台算出来是它自己）；
        // 候选必须同时排除隐藏、已删除（含之前删过的台）与无线路频道，
        // 否则下一台算到已删/无线路的台上，playChannelAt 会直接拒绝，
        // 播放器不停、currentIndex 还指着刚删的台，已删频道继续播。
        val excluded = hiddenChannels.toSet() + deletedChannels.toSet() + channel.key
        val ordered = channels.withIndex()
            .filter { it.value.key !in excluded && it.value.lines.isNotEmpty() }
            .map { it.index }
        val nextIdx = if (idx >= 0) ChannelDeletePolicy.nextIndex(ordered, idx) else null
        deletedChannels.add(channel.key)
        if (hiddenChannels.remove(channel.key)) {
            store.saveHiddenChannels(hiddenChannels.toSet())
        }
        store.saveDeletedChannels(deletedChannels.toSet())
        // 删台顺手清掉它的节目预约：只弹提示不播台，留着会在到点时报一个已删频道的名字
        if (reminders.any { it.channelKey == channel.key }) {
            reminders = reminders.filterNot { it.channelKey == channel.key }
            store.saveReminders(reminders.map {
                ReminderRecord(it.channelKey, it.channelName, it.title, it.startMs)
            })
        }
        if (!wasPlaying) return
        if (nextIdx != null) {
            playChannelAt(nextIdx)
        } else {
            // 最后一台也删了：停播，不留一个已删的频道在画面上；
            // 同时清掉转圈与旧失败卡，否则删台时正缓冲/正报错会一直残留
            player.stop()
            buffering = false
            playError = null
            currentIndex = -1
            nowPlayingSnapshot = null
            playingChannelKey = null
        }
    }

    /** 恢复已删除频道：从集合里移除并持久化，列表里立即重新出现 */
    fun restoreDeleted(channel: Channel) {
        if (deletedChannels.remove(channel.key)) {
            store.saveDeletedChannels(deletedChannels.toSet())
        }
    }

    /** 设置频道排序模式：0 默认 / 1 名称 / 2 收藏优先 */
    fun updateChannelSortMode(mode: Int) {
        channelSortMode = mode.coerceIn(0, 2)
        store.channelSortMode = channelSortMode
    }

    /**
     * 退后台记录（MainActivity onStop 调用）：停看门狗，后台不自动动作。
     */
    fun onAppBackground() {
        inForeground = false
        freezeJob?.cancel(); freezeJob = null
        audioCheckJob?.cancel(); audioCheckJob = null
    }

    /**
     * 回前台检查（MainActivity onStart 调用）：恢复前台状态，
     * 正在播时重启画面冻结看门狗，并把退后台期间作废的超时计时重排。
     *
     * 看门狗不要求 playWhenReady：MainActivity 先调这里、后恢复播放，
     * 若还要求 playWhenReady，这里永远等不到恢复、看门狗自退后台起就
     * 再也不启动；恢复播放又不经过 READY，监听器也不会再触发它。
     * 看门狗循环内每 2 秒自查 canAutoAct()，暂停时空转不误判，
     * READY 下直接重启是安全的。
     *
     * 计时重排（起播超时/播放中卡顿）：退后台期间到期的计时因
     * canAutoAct() 直接作废且不重排，回前台仍在缓冲就再无兜底；
     * 这里按“计时已空（未启动或已跑完）且仍在缓冲”重排，给满额时长，
     * 到点仍按原条件判定，不唤醒暂停/后台播放。重同步进行中不重排，
     * 起播/卡顿计时归重同步的超时兜底管。
     */
    fun onAppForeground() {
        inForeground = true
        if (player.playbackState == Player.STATE_READY) {
            startFreezeWatchdog()
        }
        if (buffering && playError == null && currentIndex >= 0 &&
            !liveResyncInProgress
        ) {
            if (!hasBeenReady && startupJob?.isActive != true) {
                armStartupTimeout(currentIndex, currentLine, playEvent, catchupProgramme)
            }
            if (hasBeenReady && stallJob?.isActive != true) {
                armStallTimerForBuffering()
            }
        }
    }

    /** 耳机拔出/音频变嘈杂（MainActivity 广播调用）：暂停并提示，不自动恢复 */
    fun onAudioBecomingNoisy() {
        if (player.playWhenReady) {
            player.pause()
            notifySwitch("耳机已断开，播放已暂停")
        }
    }

    // ---- 回看 ----

    fun canCatchup(channel: Channel): Boolean =
        channel.lines.any { Catchup.isSupported(it) }

    /**
     * 回看指定节目：找第一条能拼出回看 URL 的线路播放。
     * 无可用回看线路时返回 false。
     * 回看期间禁用自动切线，失败只显示错误，不会切回直播。
     */
    fun playCatchup(channel: Channel, programme: Programme): Boolean {
        // 已删除频道不回看：节目搜索与节目单都已过滤已删除，这里是兜底，
        // 不让删掉的台经回看入口又播出来（播出来它还留在已删除集合里，状态就拧了）
        if (isDeleted(channel)) return false
        val channelIndex = channels.indexOfFirst { it.key == channel.key }
        if (channelIndex < 0) return false
        val nowMs = now()
        channel.lines.forEachIndexed { lineIndex, line ->
            val url = Catchup.buildUrl(line, programme.startMs, programme.stopMs, nowMs)
            if (!url.isNullOrBlank()) {
                playUrl(channelIndex, lineIndex, url, programme)
                return true
            }
        }
        return false
    }

    /** 回到当前频道的直播 */
    fun backToLive() {
        catchupProgramme = null
        catchupStatus = null
        catchupRetryTried = false
        if (currentIndex >= 0) playChannelAt(currentIndex)
        else notifySwitch("当前频道已不在订阅中，请重新选台")
    }

    // ---- 节目搜索 / 更新检查 ----

    /**
     * 在 EPG 中搜索节目（隐藏/删除频道不参与）。
     * 并发安全：先快照 channels/epg/隐藏/删除集合再搜索，刷新并发替换列表
     * 不会让搜索看到一半新一半旧的数据。
     */
    fun searchProgrammes(query: String): List<ProgrammeHit> {
        val data = epg ?: return emptyList()
        if (query.isBlank()) return emptyList()
        val excluded = hiddenChannels.toSet() + deletedChannels.toSet()
        val snapshot = channels.filter { it.key !in excluded }
        return ProgrammeSearch.search(snapshot, data, query, now(), 50)
    }

    private val searchGeneration = AtomicInteger(0)

    /**
     * 异步版节目搜索（后台线程算，大 EPG 不卡 UI）：
     * 连续输入时旧查询结果自动作废返回空表，UI 只需展示最新一次的非空/最终结果。
     * 注意：返回空表也可能是真的无结果，UI 以最后一次调用的返回为准即可。
     */
    suspend fun searchProgrammesAsync(query: String, limit: Int = 50): List<ProgrammeHit> {
        val generation = searchGeneration.incrementAndGet()
        val data = epg ?: return emptyList()
        if (query.isBlank()) return emptyList()
        val excluded = hiddenChannels.toSet() + deletedChannels.toSet()
        val snapshot = channels.filter { it.key !in excluded }
        val hits = withContext(Dispatchers.Default) {
            ProgrammeSearch.search(snapshot, data, query, now(), limit)
        }
        return if (generation == searchGeneration.get()) hits else emptyList()
    }

    /** 自动检查更新开关：打开当次立即检查一次（静默：无新版不打扰，有新版才提示） */
    fun updateAutoCheckUpdate(enabled: Boolean) {
        autoCheckUpdateEnabled = enabled
        store.autoCheckUpdate = enabled
        if (enabled) checkForUpdate(silent = true)
    }

    /**
     * 检查更新。silent=true 为启动时自动检查：无新版或失败都不写提示文案，
     * 只有发现新版才写 updateInfo/updateMessage；手动检查则始终给出结果文案。
     */
    fun checkForUpdate(silent: Boolean = false) {
        if (updateChecking) return
        updateChecking = true
        if (!silent) updateMessage = null
        updateJob = scope.launch {
            try {
                // 三端点并行查（镜像+GitHub API），取可接受的最高版本，禁降级；
                // 并行总时长约等于最慢一个端点，silent 启动检查也不串行等超时。
                val result = withContext(Dispatchers.IO) {
                    UpdateCheck.checkParallel(CURRENT_VERSION, store.globalUserAgent)
                }
                val release = result.release
                if (release != null) {
                    updateInfo = release
                    updateMessage = "发现新版本，可前往发布页下载更新"
                } else if (result.errors.size < UpdateCheck.endpoints().size) {
                    // 至少一个端点成功返回且无更高版本
                    updateInfo = null
                    if (!silent) updateMessage = "已是最新版本（$CURRENT_VERSION）"
                } else if (!silent) {
                    updateMessage =
                        "检查更新失败：${UpdateCheck.failureMessage(result.errors)}"
                }
            } finally {
                updateChecking = false
            }
        }
    }

    /**
     * 播放指定频道线路。
     * auto=true 为自动切换触发（保留已试线路记录）；
     * keepTried=true 为同线路重连（不重置重连标记）；
     * 其余（换台/手动切线路/刷新）重置自动切换状态，以本次选择为起点。
     * rememberLine=true（手动切线路）立即把这条线记为该频道上次线路：
     * 只靠“稳定 30 秒才记”时，用户手动切线后 30 秒内切走频道、或重启
     * 软件，上次线路就丢了，切回来又回到默认优选——手动选择是明确意图，
     * 先记下来；若这条线随后播失败，自动切线/出声后的记录会再覆盖它。
     */
    fun playLine(
        channelIndex: Int,
        lineIndex: Int,
        auto: Boolean = false,
        keepTried: Boolean = false,
        rememberLine: Boolean = false
    ) {
        val ch = channels.getOrNull(channelIndex) ?: return
        if (ch.lines.isEmpty()) return
        val safeLine = lineIndex.coerceIn(0, ch.lines.lastIndex)
        if (rememberLine) store.savePreferredLine(ch.key, ch.lines[safeLine].url)
        playUrl(channelIndex, safeLine, ch.lines[safeLine].url, null, auto, keepTried)
    }

    /** mime 候选链：首选推断格式，解析失败依次降级（普通流 null 居中或链尾） */
    private fun mimeCandidatesFor(url: String): List<String?> {
        val initial = PlaybackUrls.mimeType(url)
        val chain: List<String?> = when (initial) {
            PlaybackUrls.MIME_HLS -> listOf(PlaybackUrls.MIME_HLS, null, PlaybackUrls.MIME_DASH)
            PlaybackUrls.MIME_DASH -> listOf(PlaybackUrls.MIME_DASH, null, PlaybackUrls.MIME_HLS)
            null -> listOf(null, PlaybackUrls.MIME_HLS, PlaybackUrls.MIME_DASH)
            else -> listOf(initial, null, PlaybackUrls.MIME_HLS)
        }
        return chain.distinct()
    }

    /**
     * 换台落位（预检/DNS 失败或 rtmps 不支持时也落位）：只改“用户选了哪个台”
     * （下标/线路/快照/playEvent），不碰最近/上次频道（失败台不记为上次），
     * 旧频道的无声提示与不支持编码记录一并清掉；新失败原因由调用方随后
     * 写入 playError。落位后失败卡显示的就是新台名 + 新原因。
     */
    private fun landOnFailedSwitch(channelIndex: Int, safeLine: Int, ch: Channel) {
        currentIndex = channelIndex
        currentLine = safeLine
        playingChannelKey = ch.key
        playingLineUrl = ch.lines[safeLine].url
        nowPlayingSnapshot = ch
        hasBeenReady = false
        liveResyncInProgress = false
        noAudioWarning = null
        unsupportedAudioLabels = emptyList()
        playEvent++
    }

    /**
     * 播放中持续缓冲的卡顿计时（回看重连一次、开自动切线按反复缓冲/8 秒
     * 计时走 onStall、关自动切线只超时提示一次）。
     * STATE_BUFFERING 回调里调一次；退后台期间计时到期会因 canAutoAct()
     * 直接作废，onAppForeground 回前台仍在缓冲且计时已空时再调一次重排
     * （给满额 8 秒，不追剩余时间），否则那次缓冲就再无卡顿兜底。
     * 到点仍按 playEvent/canAutoAct/buffering 校验，不唤醒暂停/后台播放。
     */
    private fun armStallTimerForBuffering() {
        when {
            isCatchup -> {
                // 回看持续缓冲：重连一次，再不行提示（不切直播）
                stallJob?.cancel()
                val stallEvent = playEvent
                stallJob = scope.launch {
                    delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                    if (stallEvent == playEvent && buffering && canAutoAct() &&
                        !reconnectCatchup("回看卡顿")
                    ) {
                        catchupStatus = "回看卡顿，可重试或返回直播"
                        notifySwitch("回看卡顿，可重试或返回直播")
                    }
                }
            }
            autoSwitchEnabled -> {
                val t = now()
                bufferStarts += t
                bufferStarts.removeAll {
                    t - it > AutoSwitchPolicy.REPEAT_WINDOW_MS
                }
                if (AutoSwitchPolicy.isRepeatBuffering(bufferStarts, t)) {
                    bufferStarts.clear()
                    onStall()
                } else {
                    stallJob?.cancel()
                    val stallEvent = playEvent
                    stallJob = scope.launch {
                        delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                        if (stallEvent == playEvent && buffering && canAutoAct()) onStall()
                    }
                }
            }
            else -> {
                // 关了自动切线也要有超时提示，不让用户对着转圈干等
                stallJob?.cancel()
                val stallEvent = playEvent
                stallJob = scope.launch {
                    delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                    if (stallEvent == playEvent && buffering && canAutoAct() && !stallNoticeShown) {
                        stallNoticeShown = true
                        notifySwitch(
                            "线路卡顿（已关闭自动切换线路，可手动切线路）"
                        )
                    }
                }
            }
        }
    }

    /**
     * 起播超时计时（直播自动切线/重连、关自动切线则提示、回看重连一次后提示）。
     * playUrl 起播时调一次；退后台期间计时到期会因 canAutoAct() 直接作废，
     * onAppForeground 回前台仍在缓冲且计时已空时再调一次重排（给满额 10 秒，
     * 不追剩余时间），否则那次起播就再无超时兜底、转圈到手动操作。
     * 到点仍按原条件判定（换台/出画面/报错/暂停后台/重同步中都不动作），
     * 重排本身不唤醒播放。
     */
    private fun armStartupTimeout(idx: Int, ln: Int, event: Int, catchup: Programme?) {
        startupJob?.cancel()
        startupJob = scope.launch {
            delay(AutoSwitchPolicy.STARTUP_TIMEOUT_MS)
            if (event != playEvent || currentIndex != idx || currentLine != ln ||
                hasBeenReady || playError != null || !canAutoAct() ||
                liveResyncInProgress
            ) return@launch
            when {
                catchup != null -> {
                    if (!reconnectCatchup("回看加载超时")) {
                        buffering = false
                        catchupStatus = "回看加载超时，可重试或返回直播"
                        playError = "回看加载超时（服务器 " +
                            PlaybackUrls.hostOf(currentPlayUrl) +
                            " 无响应），可重试或返回直播"
                    }
                }
                !autoSwitchEnabled -> {
                    buffering = false
                    playError = "播放失败：加载超时（服务器 " +
                        PlaybackUrls.hostOf(currentPlayUrl) +
                        " 无响应；已关闭自动切换线路，可手动切线路或重试）"
                    notifySwitch("加载超时（已关闭自动切换线路，可手动切线路）")
                }
                !autoSwitchToNext("加载超时") -> {
                    if (!reconnectTried) {
                        reconnectTried = true
                        notifySwitch("加载超时，正在重连…")
                        playLine(idx, ln, auto = true, keepTried = true)
                    } else {
                        buffering = false
                        playError = "播放失败：加载超时（服务器 " +
                            PlaybackUrls.hostOf(currentPlayUrl) + " 无响应）"
                    }
                }
            }
        }
    }

    /**
     * 实际起播：直播（catchup=null）与回看共用播放器设置。
     * mimeChainOverride 非空时沿用已有候选链（解析失败换格式/重连时传），
     * 否则按地址重新推断。回看不自动切线，超时/失败同 URL 重连一次后提示。
     */
    private fun playUrl(
        channelIndex: Int,
        lineIndex: Int,
        url: String,
        catchup: Programme?,
        auto: Boolean = false,
        keepTried: Boolean = false,
        mimeChainOverride: List<String?>? = null,
        mimeChainIndexOverride: Int = 0
    ) {
        val ch = channels.getOrNull(channelIndex) ?: return
        if (ch.lines.isEmpty()) return
        val safeLine = lineIndex.coerceIn(0, ch.lines.lastIndex)
        val line = ch.lines[safeLine]
        // 回看中手动换台：先清旧回看状态再走下面的拦截分支——rtmps 拦截
        // 与预检失败都在 `catchupProgramme = catchup` 赋值之前提前 return，
        // 不先清，旧回看节目会残留：UI 仍显示回看、自动切线被 isCatchup
        // 挡住、重试也会去重播旧回看而非直播。正常起播后面还会再赋值一次。
        if (catchup == null) {
            catchupProgramme = null
            catchupStatus = null
        }
        // rtmps 线路：播放器不支持，解析层已跳过；手动地址/回看拼出的 rtmps
        // 到这里拦截并明示，不静默降级成 rtmp（加密流当明文发既连不上也泄漏意图）
        if (PlaybackUrls.isRtmps(url)) {
            buffering = false
            // 手动换台也要先落位到新频道再报错，否则 currentIndex 仍是旧台、
            // 失败卡上仍是旧台名，看起来就是“换台没反应”（同预检失败分支）。
            if (!auto) landOnFailedSwitch(channelIndex, safeLine, ch)
            playError = "该线路为 rtmps 加密流，当前播放器不支持，请换线路或换源"
            notifySwitch("rtmps 线路播放器不支持，已跳过")
            return
        }
        // 起播前校验播放目标：订阅带来的线路地址只许公网（防 DNS 重绑定/SSRF），
        // 私有/解析到内网的地址拒绝播放并明示。预检失败不直接判死：DNS 解析
        // 失败最常见，同频道还有未试线路时自动切下一条（走自动切线同一条路，
        // 不把个别线路的失败当成整频道失败）；单线路才报错。预检是同步调用，
        // 没有异步任务晚到污染新频道；先取消旧自动任务，防旧起播超时/卡顿
        // 任务误伤这次换台。
        runCatching { Fetcher.validateTargetUrl(url) }.onFailure { e ->
            cancelAutoJobs()
            buffering = false
            if (!auto) {
                triedLines.clear()
                lastStallSwitchAt = 0L
                behindLiveResyncCount = 0
            }
            triedLines += safeLine
            // DNS 报错后换台不跳转的主因：旧版预检失败在这里直接 return，
            // currentIndex/playEvent 都还是旧频道，失败卡上仍是旧台名 +
            // 旧文案，用户每按一次下一台都原地不动——尤其多频道共用一个
            // DNS 坏掉的域名时最明显。先落位到用户选的新频道（只改“选了
            // 哪个台”，不记最近/上次频道），新失败原因随后写入 playError；
            // 自动切线递归（auto=true）时外层手动换台已落位，不重复落位。
            // playEvent++ 还有副作用：旧台残留的起播/卡顿计时按 playEvent
            // 校验，落位后它们到点自动作废，不再误伤新台。
            if (!auto) landOnFailedSwitch(channelIndex, safeLine, ch)
            // 归因分清：没网时解析器同样报 UnknownHostException，先分网络
            // 未连接，别把“没网”说成“域名坏了”；私有地址拒绝沿用校验原文
            val reason = when {
                e is java.net.UnknownHostException && !isNetworkConnected() -> "网络未连接"
                e is java.net.UnknownHostException -> "DNS 解析失败"
                else -> e.message ?: "地址校验未通过"
            }
            if (autoSwitchEnabled && canAutoAct()) {
                if (catchup == null) {
                    // DNS 失败只切不同 host 的线路：同 host 线路在 10 秒
                    // 否定缓存有效期内必定报同一个错，逐条试只会把整频道
                    // 线路一次性烧进 triedLines，报“全部线路均不可用”。
                    // 其余失败（私有地址拒绝等）仍按顺序切下一条。
                    val next = if (e is java.net.UnknownHostException) {
                        AutoSwitchPolicy.nextUntriedLineDifferentHost(
                            safeLine,
                            ch.lines.map { PlaybackUrls.hostOf(it.url) },
                            triedLines
                        )
                    } else {
                        AutoSwitchPolicy.nextUntriedLine(safeLine, ch.lines.size, triedLines)
                    }
                    if (next != null) {
                        notifySwitch("线路 ${safeLine + 1} $reason，已自动切换到线路 ${next + 1}")
                        playUrl(channelIndex, next, ch.lines[next].url, null,
                            auto = true, keepTried = true)
                        return
                    }
                } else {
                    // 回看：下一条线路也要拼回看地址，不能退回直播（直播地址
                    // 与回看节目无关，切过去等于悄悄掐掉回看）；拼不出的线路
                    // 记入已试，继续找下一条，都拼不出才走下面的报错。
                    // DNS 失败时首选也只切不同 host 的线路（与直播同理：
                    // 同 host 线路在否定缓存有效期内必定报同一个错，逐条试
                    // 只会把整频道线路一次性烧进 triedLines）。
                    var next = if (e is java.net.UnknownHostException) {
                        AutoSwitchPolicy.nextUntriedLineDifferentHost(
                            safeLine,
                            ch.lines.map { PlaybackUrls.hostOf(it.url) },
                            triedLines
                        )
                    } else {
                        AutoSwitchPolicy.nextUntriedLine(safeLine, ch.lines.size, triedLines)
                    }
                    while (next != null) {
                        val nextUrl = Catchup.buildUrl(
                            ch.lines[next], catchup.startMs, catchup.stopMs, now()
                        )
                        if (nextUrl != null) {
                            notifySwitch("线路 ${safeLine + 1} $reason，已自动切换到线路 ${next + 1}")
                            playUrl(channelIndex, next, nextUrl, catchup,
                                auto = true, keepTried = true)
                            return
                        }
                        triedLines += next
                        next = AutoSwitchPolicy.nextUntriedLine(next, ch.lines.size, triedLines)
                    }
                }
            }
            playError = "播放失败：$reason（服务器 ${PlaybackUrls.hostOf(url)}），可重试或手动切线路" +
                dnsSourceHint(e)
            notifySwitch("线路 ${safeLine + 1} $reason")
            return
        }
        catchupProgramme = catchup
        if (catchup == null) catchupStatus = null
        cancelAutoJobs()
        bufferStarts.clear()
        stallNoticeShown = false
        noAudioWarning = null
        unsupportedAudioLabels = emptyList()
        if (!auto) {
            triedLines.clear()
            lastStallSwitchAt = 0L
            behindLiveResyncCount = 0
        }
        if (!keepTried) {
            reconnectTried = false
            catchupRetryTried = false
            // 换线路/换台：上条线路的解码试用与掉帧统计清零，试用方向回到用户设置
            decoderTrialDone = false
            decoderOverride = null
            droppedWindowStartMs = 0L
            droppedInWindow = 0
            droppedFramesActionDone = false
        }
        // RTSP 回落状态按地址重置：换到不同地址的线路时从 TCP 重新开始；
        // 同地址重连/格式重试保留回落状态（UDP 是对该地址已验证的回落）。
        // 旧逻辑只按 !auto 重置：自动切线换到同一频道另一条 RTSP 线路时
        // 会沿用上一条线回落的 UDP，新线路本可用 TCP 却先走 UDP
        // （多数家庭 NAT 下 UDP 丢包甚至连不上），表现为“有的线路”
        // 莫名失败、手动换台才恢复。
        if (!auto || url != currentPlayUrl) {
            rtspTransport = RtspPolicy.Transport.TCP
            rtspFallbackTried = false
        }
        triedLines += safeLine
        hasBeenReady = false
        liveResyncInProgress = false
        currentIndex = channelIndex
        currentLine = safeLine
        // 正在播快照：刷新移除频道后仍可显示/恢复下标
        playingChannelKey = ch.key
        playingLineUrl = line.url
        nowPlayingSnapshot = ch
        playError = null
        buffering = true
        videoInfo = null
        playEvent++
        store.lastChannelKey = ch.key
        recent.remove(ch.key)
        recent.add(0, ch.key)
        while (recent.size > 30) recent.removeAt(recent.lastIndex)
        store.saveRecent(recent)

        val ua = line.userAgent?.takeIf { it.isNotBlank() } ?: store.globalUserAgent
        // 线路自带请求头（Cookie/Origin/Referer 等）+ 全局 Referer 同站才带，
        // 组装规则在 StreamLine.requestHeaders；User-Agent 单独走 setUserAgent 不重复
        val headers = line.requestHeaders(store.globalReferer)
            .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            // 死线路连接超时 10 秒→8 秒：起播 fast-fail 已 0 重试，
            // 连接超时是死线路换台慢的主因，8 秒仍够正常线路建连
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(15_000)
            .setDefaultRequestProperties(headers)
        // 明确指定格式：无 .m3u8 后缀的 HLS 地址靠后缀推断会误判（真机播放失败主因之一）；
        // 解析失败沿候选链换格式同线重试
        currentPlayUrl = url
        mimeChain = mimeChainOverride?.takeIf { it.isNotEmpty() } ?: mimeCandidatesFor(url)
        mimeChainIndex = mimeChainIndexOverride.coerceIn(0, mimeChain.lastIndex)
        currentMime = mimeChain[mimeChainIndex]
        // 播放地址中文/空格百分号编码（已有 %XX 不双编），防 ExoPlayer 解析失败
        val mediaItem = MediaItem.Builder().setUri(PlaybackUrls.encodedUrl(url))
            .apply { currentMime?.let { setMimeType(it) } }
            .build()
        // 按协议分发：rtsp 走 RTSP 源并强制 RTP over TCP（UDP 在多数家庭网络/NAT
        // 下丢包花屏甚至连不上）；rtmp/rtmps 走 RTMP 数据源（rtmps 依赖底层
        // rtmp 客户端的 TLS 支持）；其余走带 UA/Referer 的 HTTP 工厂
        val scheme = android.net.Uri.parse(url).scheme?.lowercase()
        val mediaSource = when (scheme) {
            "rtsp", "rtsps" -> RtspMediaSource.Factory()
                // 传输方式按 RtspPolicy：首次 TCP，失败回落后 UDP 再试一次
                .setForceUseRtpTcp(RtspPolicy.forceTcp(rtspTransport))
                .setUserAgent(ua)
                .setTimeoutMs(10_000)
                .setLoadErrorHandlingPolicy(fastFailPolicy)
                .createMediaSource(mediaItem)
            "rtmp", "rtmps" -> DefaultMediaSourceFactory(context)
                .setDataSourceFactory(RtmpDataSource.Factory())
                .setLoadErrorHandlingPolicy(fastFailPolicy)
                .createMediaSource(mediaItem)
            else -> DefaultMediaSourceFactory(context)
                .setDataSourceFactory(httpFactory)
                .setLoadErrorHandlingPolicy(fastFailPolicy)
                .createMediaSource(mediaItem)
        }
        // 清掉上一频道残留的音轨/字幕覆盖：覆盖指向旧频道的轨道组，
        // 新频道无匹配轨道时会没声音；记住的偏好在轨道就绪后重新套用
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        player.setMediaSource(mediaSource)
        player.prepare()
        player.play()
        // 起播超时：直播自动切线/重连（关自动切线则提示）；回看重连一次后提示。
        // 暂停/后台到点不动作，不唤醒播放。
        armStartupTimeout(channelIndex, safeLine, playEvent, catchup)
        // 手动换台后在后台预解析接下来几台与本台其余线路的域名：预检只缓存
        // 通过结论 60 秒，提前解析让下次换台/切线命中缓存，不在主线程等 DNS。
        // 只做 DNS 解析不发播放请求，失败静默（起播时预检还会再判一次）；
        // 自动切线/重连时不重复预热（当时首要任务是把当前台播出来）。
        if (!auto) prewarmDnsForUpcoming()
    }

    /** 后台 DNS 预热：本台其余线路优先（自动切线最可能用到），再取顺序下
     * 3 台的首选线路；去重后最多 6 个地址，IO 线程跑，不阻塞换台 */
    private fun prewarmDnsForUpcoming() {
        val idx = currentIndex
        if (idx < 0) return
        val urls = buildList {
            currentChannel?.lines?.forEach { add(it.url) }
            for (step in 1..3) {
                channels.getOrNull(idx + step)?.lines?.getOrNull(0)?.let { add(it.url) }
            }
        }.distinct().take(6)
        if (urls.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            for (url in urls) runCatching { Fetcher.validateTargetUrl(url) }
        }
    }

    /** 播放频道（优先用记住的好线路）；选台失败记日志并提示，不静默无反应 */
    fun playChannelAt(channelIndex: Int) {
        val ch = channels.getOrNull(channelIndex)
        if (ch == null) {
            notifySwitch("选台失败：频道不存在")
            return
        }
        // 已删除频道不经任何播放入口复活：换台/回切/自动起播/刷新重播走到这里
        // 都直接拒绝，不播也不恢复。恢复只在「已删除」分组点频道时由选台面板
        // 显式调 restoreDeleted 再播（手机 PhoneChannelList、电视 TvChannelPanel）。
        if (isDeleted(ch)) {
            notifySwitch("「${ch.name}」已删除，可在选台「已删除」分组恢复")
            return
        }
        if (ch.lines.isEmpty()) {
            notifySwitch("「${ch.name}」没有可用线路，换个频道试试")
            return
        }
        playLine(channelIndex, preferredLineIndex(ch))
    }

    fun playChannel(channel: Channel) {
        val idx = channels.indexOfFirst { it.key == channel.key }
        if (idx >= 0) playChannelAt(idx)
    }

    /** 左右/上下键顺序换台：跳过隐藏与已删除频道（已删除的不经换台复活） */
    fun stepChannel(delta: Int) {
        if (channels.isEmpty()) return
        val step = if (delta < 0) -1 else 1
        var next = if (currentIndex < 0) (if (step > 0) -1 else 0) else currentIndex
        repeat(channels.size) {
            next = (next + step + channels.size) % channels.size
            val candidate = channels[next]
            if (!isHidden(candidate) && !isDeleted(candidate) && candidate.lines.isNotEmpty()) {
                playChannelAt(next)
                return
            }
        }
        notifySwitch("没有可播放的频道")
    }

    fun nextLine() {
        val ch = currentChannel ?: return
        if (ch.lines.size <= 1) return
        playLine(currentIndex, (currentLine + 1) % ch.lines.size, rememberLine = true)
    }

    fun retryCurrent() {
        val programme = catchupProgramme
        val channel = currentChannel
        if (programme != null && channel != null) {
            // 回看失败重试仍播回看，不跳回直播
            playCatchup(channel, programme)
        } else if (currentIndex >= 0) {
            playLine(currentIndex, currentLine)
        }
    }

    fun togglePlayPause() {
        // 按 playWhenReady 判断：缓冲中 isPlaying 为 false，用它判断会把暂停点成播放
        if (player.playWhenReady) player.pause() else player.play()
    }

    /** 分组列表：全部 / 收藏 / 最近 / 已隐藏 + 订阅分组 */
    /** 借鉴超级直播的地区分类：按频道名/分组识别省份，频道数够多才成组 */
    private val regionNames = listOf(
        "北京","天津","上海","重庆","河北","山西","辽宁","吉林","黑龙江","江苏","浙江",
        "安徽","福建","江西","山东","河南","湖北","湖南","广东","海南","四川","贵州",
        "云南","陕西","甘肃","青海","内蒙古","广西","西藏","宁夏","新疆","香港","澳门","台湾"
    )

    // 地区识别缓存：channels 列表引用变化时整表重算，groups/visibleChannels 不再逐个扫省份表
    private var regionCacheFor: List<Channel>? = null
    private var regionCache: Map<Channel, String?> = emptyMap()

    private fun regionOf(channel: Channel): String? {
        if (regionCacheFor !== channels) {
            regionCacheFor = channels
            regionCache = channels.associateWith { ch ->
                // 优先分组匹配（分组更准），分组无地区再看频道名
                regionNames.firstOrNull { ch.group.contains(it) }
                    ?: regionNames.firstOrNull { ch.name.contains(it) }
            }
        }
        // 用 containsKey 区分「缓存为 null（无地区）」与「未缓存」，null 不再每次重算
        if (regionCache.containsKey(channel)) return regionCache[channel]
        return regionNames.firstOrNull { channel.group.contains(it) }
            ?: regionNames.firstOrNull { channel.name.contains(it) }
    }

    // 分组列表与计数缓存：channels/隐藏/收藏/最近任一变化才重算，
    // UI 每帧调 groups()/groupCount() 不再全表扫描
    private var groupCacheKey: Int? = null
    private var cachedGroups: List<String> = emptyList()

    private fun computeGroupKey(): Int {
        // 内容键：频道 key/分组/名称 + 隐藏/收藏/最近。旧代码用
        // System.identityHashCode(channels)，新列表对象可能复用已回收
        // 旧对象的 identityHash，撞键会返回过期分组与计数；内容键
        // 不依赖对象地址。String.hashCode 有缓存，800 频道扫一遍也便宜
        var h = 17
        channels.forEach { ch ->
            h = 31 * h + ch.key.hashCode()
            h = 31 * h + ch.group.hashCode()
            h = 31 * h + ch.name.hashCode()
        }
        h = 31 * h + hiddenChannels.toList().hashCode()
        h = 31 * h + deletedChannels.toList().hashCode()
        h = 31 * h + favorites.toList().hashCode()
        h = 31 * h + recent.toList().hashCode()
        return h
    }

    fun groups(): List<String> {
        val key = computeGroupKey()
        if (groupCacheKey == key) return cachedGroups
        val snapshot = channels
        val hidden = hiddenChannels.toSet()
        val deleted = deletedChannels.toSet()
        val visible = snapshot.filter { it.key !in hidden && it.key !in deleted }
        // 地区分组只计可见频道：隐藏/删除频道凑数成组会出现点开为空的分组
        val regionCounts = visible.mapNotNull { regionOf(it) }
            .groupingBy { it }.eachCount()
        val regions = regionCounts.filterValues { it >= 3 }.keys.sorted()
            .map { "地区·$it" }
        val result = (listOf("全部", "收藏", "最近", "已隐藏", "已删除") + regions +
            snapshot.map { it.group }).distinct()
        // 同步计数缓存（只在变化时写状态，避免组合期反复触发重组）
        val index = channelIndexByKey()
        val counts = HashMap<String, Int>()
        counts["全部"] = visible.size
        counts["已隐藏"] = snapshot.count { it.key in hidden && it.key !in deleted }
        counts["已删除"] = snapshot.count { it.key in deleted }
        counts["收藏"] = favorites.count { k -> index[k]?.let {
            snapshot.getOrNull(it)?.key !in hidden &&
                snapshot.getOrNull(it)?.key !in deleted } == true }
        counts["最近"] = recent.count { k -> index[k]?.let {
            snapshot.getOrNull(it)?.key !in hidden &&
                snapshot.getOrNull(it)?.key !in deleted } == true }
        regionCounts.forEach { (region, count) ->
            if (count >= 3) counts["地区·$region"] = count
        }
        visible.groupingBy { it.group }.eachCount().forEach { (g, c) -> counts[g] = c }
        if (groupCounts != counts) groupCounts = counts
        groupCacheKey = key
        cachedGroups = result
        return result
    }

    /** 某分组频道数（缓存读，UI 角标用；未知分组返回 0） */
    fun groupCount(group: String): Int {
        groups() // 确保缓存新鲜
        return groupCounts[group] ?: 0
    }

    /**
     * 某分组（或搜索词）下的频道，带全局下标（台号）。
     * 隐藏/删除频道默认不显示（搜索同样过滤），只在「已隐藏」/「已删除」
     * 分组列出；「收藏」按收藏顺序；排序模式只改变顺序，下标值仍是全局台号。
     * 全程用快照集合判断，刷新并发替换不影响本次结果一致性。
     */
    fun visibleChannels(group: String, query: String = ""): List<Pair<Int, Channel>> {
        val snapshot = channels
        val hidden = hiddenChannels.toSet()
        val deleted = deletedChannels.toSet()
        val favoriteSnapshot = favorites.toList()
        val favoriteSet = favoriteSnapshot.toSet()
        val indexed = snapshot.withIndex().map { it.index to it.value }
        val index = channelIndexByKey()
        fun byKeys(keys: List<String>): List<Pair<Int, Channel>> =
            keys.mapNotNull { k -> index[k]?.let { i ->
                snapshot.getOrNull(i)?.let { i to it } } }
                .filter { it.second.key !in hidden && it.second.key !in deleted }
        val base = when {
            query.isNotBlank() -> indexed.filter {
                it.second.key !in hidden && it.second.key !in deleted && (
                    it.second.name.contains(query, ignoreCase = true) ||
                        it.second.group.contains(query, ignoreCase = true)
                    )
            }
            group == "全部" -> indexed.filter {
                it.second.key !in hidden && it.second.key !in deleted
            }
            group == "收藏" -> byKeys(favoriteSnapshot)
            group == "最近" -> byKeys(recent.toList())
            group == "已隐藏" -> indexed.filter {
                it.second.key in hidden && it.second.key !in deleted
            }
            group == "已删除" -> indexed.filter { it.second.key in deleted }
            group.startsWith("地区·") -> indexed.filter {
                regionOf(it.second) == group.removePrefix("地区·") &&
                    it.second.key !in hidden && it.second.key !in deleted
            }
            else -> indexed.filter {
                it.second.group == group && it.second.key !in hidden &&
                    it.second.key !in deleted
            }
        }
        return when (channelSortMode) {
            // 名称排序；收藏组保持手动顺序
            1 -> if (group == "收藏" && query.isBlank()) base
            else base.sortedBy { it.second.name.lowercase() }
            // 收藏优先，其余保持原序（稳定排序）
            2 -> base.sortedByDescending { it.second.key in favoriteSet }
            else -> base
        }
    }

    /** 进行中的订阅加载任务；新刷新取消旧任务 + generation 双保险防旧结果覆盖 */
    private var loadJob: Job? = null
    private val loadGeneration = AtomicInteger(0)

    /** 该 generation 是否仍是最新一次刷新（旧刷新结果一律丢弃） */
    private fun isCurrentGeneration(generation: Int): Boolean =
        generation == loadGeneration.get()

    /**
     * 刷新订阅：取消上一次未完成的加载，只保留最新一次结果。
     * 订阅增删改/启用开关/扫码/导入/备份恢复后都走这里，频道立即刷新，无需重启。
     */
    fun refresh() {
        val generation = loadGeneration.incrementAndGet()
        loadJob?.cancel()
        loading = true
        status = "正在刷新订阅源…"
        loadJob = scope.launch { loadAll(refreshNetwork = true, generation = generation) }
    }

    /**
     * 订阅地址归一化（去重比较用）：直接委托 UpstreamSourcePlan.normalize，
     * 两处共用同一份 java.net.URI 实现，不再各写一份——
     * 旧的 android.net.Uri 版与 java.net.URI 版在非法字符地址上行为不同
     * （前者只把 scheme/host 小写、path/query 原样保留，后者解析失败时
     * 整串小写），同一地址在“是否已入库”和“是否重复”两处会判得不一致。
     * 注意：委托后非法地址的 path/query 也会被小写，只影响去重比较，
     * 原地址入库时仍存用户填写的原串。
     */
    private fun normalizeSourceUrl(url: String): String =
        UpstreamSourcePlan.normalize(url)

    /** 该订阅地址是否已存在（UI 添加前查重，防重复 key/重复拉取） */
    fun isDuplicateSource(url: String): Boolean {
        val target = normalizeSourceUrl(url)
        return store.loadSources().any { normalizeSourceUrl(it.url) == target }
    }

    /** 是否还能添加订阅（未达上限且不重复）；UI 添加前调用并据此提示 */
    fun canAddSource(url: String): Boolean =
        store.loadSources().size < MAX_SOURCES && !isDuplicateSource(url)

    /**
     * 订阅增删改后的统一入口（UI 删除/停用/新增后调这个，替代直接 refresh）：
     * 清理与被删源相关的顺序敏感状态——自动 EPG 来自被删源则作废重选、
     * 已试线路记录清空（线路顺序已变）——再刷新。
     * deletedSourceNames 传被删/停用的源名（与 StreamLine.sourceName 对应）。
     */
    fun onSourcesChanged(deletedSourceNames: Collection<String> = emptyList()) {
        if (deletedSourceNames.isNotEmpty()) {
            val deleted = deletedSourceNames.toSet()
            if (store.epgAutoSource in deleted) {
                store.epgAutoUrl = ""
                store.epgAutoSource = ""
                lastEpgUrl = ""
            }
            // 线路集合/顺序可能已变，旧的已试记录不再对应新线路
            triedLines.clear()
            reconnectTried = false
            decoderTrialDone = false
            decoderOverride = null
        }
        refresh()
    }

    /**
     * 同名频道合并：改调 PlaylistParser.mergeCrossSource（源内合并逻辑，
     * 线性时间、同名补 tvg-id/台标/分组、同 URL 线路合并请求头与回看信息），
     * 不再另维护一份合并实现（两份实现会漂移丢信息）；调用方在后台线程执行。
     */
    private fun mergeChannelsFast(all: List<Channel>): List<Channel> =
        PlaylistParser.mergeCrossSource(all)

    /**
     * 解析实际使用的 EPG 地址列表：手动填写优先；手动为空且自动采用开启时，
     * 用订阅 m3u 头 x-tvg-url/url-tvg（本次解析到的优先，其次上次记住的）。
     * 列表直接存取（Store.epgAutoUrls），不再逗号拼串再 split——地址本身
     * 查询串里可能含逗号，拼串会误切。
     */
    private fun resolveEpgUrl(autoCandidate: Pair<List<String>, String>?): List<String> {
        val manual = store.epgUrl.trim()
        if (manual.isNotBlank()) {
            epgUrlInUse = manual
            epgUrlOrigin = "手动填写"
            return listOf(manual)
        }
        if (store.epgAutoEnabled) {
            val auto = autoCandidate ?: store.epgAutoUrls
                .takeIf { it.isNotEmpty() }?.let { it to store.epgAutoSource }
                ?: store.epgAutoUrl.trim()
                    .takeIf { it.isNotBlank() }?.let { listOf(it) to store.epgAutoSource }
            if (auto != null) {
                epgUrlInUse = auto.first.first()
                epgUrlOrigin = "自动采用自订阅「${auto.second}」"
                return auto.first
            }
        }
        epgUrlInUse = ""
        epgUrlOrigin = if (store.epgAutoEnabled) "未设置（订阅未带 EPG 地址）" else "未设置（自动采用已关闭）"
        return emptyList()
    }

    /** EPG 缓存先行：先解析本地缓存出节目单，再后台拉新版写回缓存；断网保留缓存。 */
    private var lastEpgUrl: String = ""

    private suspend fun loadEpg(
        autoCandidate: Pair<List<String>, String>?,
        refreshNetwork: Boolean,
        generation: Int
    ) {
        if (!isCurrentGeneration(generation)) return
        val urls = resolveEpgUrl(autoCandidate)
        val url = urls.firstOrNull() ?: ""
        if (urls.isEmpty()) {
            epg = null
            lastEpgUrl = ""
            return
        }
        // EPG 地址变了先清旧节目单，新地址拉取失败也不把旧数据当新源展示
        if (url != lastEpgUrl) {
            epg = null
            lastEpgUrl = url
        }
        val cached = runCatching {
            withContext(Dispatchers.IO) { store.readEpgCache(url) }
        }.getOrNull()
        if (cached != null && isCurrentGeneration(generation)) {
            runCatching {
                val parsed = withContext(Dispatchers.Default) { Fetcher.parseEpgText(cached) }
                if (isCurrentGeneration(generation)) epg = parsed
            }
        }
        if (!refreshNetwork) return
        try {
            // 多地址轮试（自动采用可声明多个），原始字节喂解析器按 XML 声明解码；
            // 手动填写的地址允许私有网络，自动采用的拒绝私有 IP
            val isManual = store.epgUrl.trim().isNotBlank()
            val candidates = urls
            var parsed: EpgData? = null
            var anyPrivateBlocked = false
            for (candidateUrl in candidates) {
                try {
                    val bytes = withContext(Dispatchers.IO) {
                        Fetcher.fetchEpgBytes(
                            candidateUrl, store.globalUserAgent, allowPrivate = isManual
                        )
                    }
                    val data = withContext(Dispatchers.Default) {
                        Fetcher.parseEpgBytes(bytes)
                    }
                    if (data.programmeCount > 0) {
                        withContext(Dispatchers.IO) {
                            store.writeEpgCache(
                                candidateUrl,
                                Fetcher.decodeTextBytes(bytes, null)
                            )
                        }
                        if (candidateUrl != url) {
                            epgUrlInUse = candidateUrl
                            lastEpgUrl = candidateUrl
                        }
                        parsed = data
                        break
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 私有地址被拒记下来，设置页提示用户手动填写（手动地址允许私有）
                    if ((e.message ?: "").contains("私有")) anyPrivateBlocked = true
                    // 单个地址失败继续试下一个
                }
            }
            epgPrivateBlocked = anyPrivateBlocked && parsed == null
            // 旧刷新的 EPG 不覆盖新刷新的节目单
            if (parsed != null && isCurrentGeneration(generation)) epg = parsed
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // EPG 拉取失败不影响播放，继续用缓存
        }
    }

    suspend fun loadAll(refreshNetwork: Boolean) {
        loadAll(refreshNetwork, loadGeneration.incrementAndGet())
    }

    private suspend fun loadAll(refreshNetwork: Boolean, generation: Int) {
        try {
            loadAllInner(refreshNetwork, generation)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isCurrentGeneration(generation)) return
            // 缓存损坏/解析异常等兜底：不崩溃、不让 loading 永久转圈
            status = "订阅加载出错：${e.message ?: e.javaClass.simpleName}，请重试或检查订阅源"
            if (channels.isEmpty()) loadFailed = true
        } finally {
            // 只有最新一次刷新才关 loading，旧任务结束不误关新任务的转圈
            if (isCurrentGeneration(generation)) loading = false
        }
    }

    private suspend fun loadAllInner(refreshNetwork: Boolean, generation: Int) {
        val allSources = store.loadSources()
        val droppedLegacy = store.droppedLegacySources
        // 订阅主串损坏时 loadSources 已从备份串恢复，状态里明说，
        // 不让用户误以为订阅是凭空变少的
        val restoredBackup = store.restoredSourcesFromBackup
        // 去重（同地址只拉一次，防重复 key）+ 启用源上限 50
        val enabledSources = allSources
            .filter { it.enabled && it.url.isNotBlank() }
            .distinctBy { normalizeSourceUrl(it.url) }
        val sources = enabledSources.take(MAX_SOURCES)
        val truncatedSources = enabledSources.size - sources.size
        if (sources.isEmpty()) {
            if (!isCurrentGeneration(generation)) return
            // 无启用源：清掉旧频道/EPG，避免删光订阅后还显示旧列表（播放不中断；
            // 正在播快照保留，重新加源后按 key 恢复下标）
            val wasPlaying = (nowPlayingSnapshot ?: currentChannel)?.name
            channels = emptyList()
            epg = null
            currentIndex = -1
            triedLines.clear()
            reconnectTried = false
            skippedScriptTotal = 0
            epgUrlInUse = ""
            epgUrlOrigin = "未设置"
            loading = false
            loadFailed = false
            noSources = true
            if (wasPlaying != null && player.currentMediaItem != null) {
                switchNotice = "订阅源已移除，「$wasPlaying」继续播放，换台前请先添加订阅源"
                noticeEvent++
            }
            status = "还没有订阅源。本应用不提供内容，请到设置「订阅源」添加自己的 M3U/TXT 地址，" +
                "也可以扫码推送或从文件导入。" +
                if (droppedLegacy > 0)
                    "（旧版账号登录订阅已不支持，请改用 m3u 地址重新添加。）" else ""
            return
        }
        noSources = false
        loadFailed = false
        var skipped = 0
        var autoEpg: Pair<List<String>, String>? = null
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())

        // 先用缓存（本地文件源直接读文件）快速出画面；单源缓存损坏只跳过该源。
        // 解析结果先收集、最后在后台一次性线性合并，不在主线程逐源合并。
        val cachedResults = mutableListOf<Pair<SourceConfig, ParseResult>>()
        for (src in sources) {
            if (!isCurrentGeneration(generation)) return
            runCatching {
                val cached = withContext(Dispatchers.IO) {
                    if (store.isLocalSource(src.url)) store.readLocalSource(src.url)
                    else store.readCache(src.url)
                }
                if (cached != null) {
                    val result = withContext(Dispatchers.Default) {
                        PlaylistParser.parse(cached, src.name)
                    }
                    cachedResults += src to result
                }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        }
        var merged: List<Channel> = emptyList()
        var skippedRtmpsTotal = 0
        if (cachedResults.isNotEmpty()) {
            skipped = cachedResults.sumOf { it.second.skippedScript }
            skippedRtmpsTotal = cachedResults.sumOf { it.second.skippedRtmps }
            autoEpg = cachedResults.firstNotNullOfOrNull { (src, result) ->
                result.epgUrls.filter { it.isNotBlank() }
                    .takeIf { it.isNotEmpty() }?.let { it to src.name }
            }
            merged = withContext(Dispatchers.Default) {
                mergeChannelsFast(cachedResults.flatMap { it.second.channels })
            }
        }
        if (merged.isNotEmpty() && isCurrentGeneration(generation)) {
            // 快照恢复：按正在播频道 key 重映射下标（频道曾被移除又回来也能恢复），
            // 线路下标按正在播线路 URL 对齐，顺序变化不指错线
            val playingKeyBeforeCache = playingChannelKey ?: currentChannel?.key
            channels = merged
            if (playingKeyBeforeCache != null && player.currentMediaItem != null) {
                val remapped = merged.indexOfFirst { it.key == playingKeyBeforeCache }
                if (remapped >= 0) {
                    currentIndex = remapped
                    nowPlayingSnapshot = merged[remapped]
                    val lineIdx = merged[remapped].lines
                        .indexOfFirst { it.url == playingLineUrl }
                    if (lineIdx >= 0) currentLine = lineIdx
                    else {
                        // 同名频道还在，但正在播的那条线路 URL 已不在新源里
                        // （删旧源换新源的典型情况）：别让旧源地址继续播，
                        // 立即用新源的优选线路重播，否则用户以为还在用已删的源。
                        // 回看除外：回看地址与订阅列表无关，正在播的回看流
                        // 不受线路删改影响，别把它掐掉换成直播。
                        if (!isCatchup) playChannelAt(remapped)
                    }
                }
            }
            if (!refreshNetwork) loading = false
            status = "已从缓存加载 ${merged.size} 个频道，正在后台更新…"
            if (currentIndex < 0 && player.currentMediaItem == null) {
                // 自动起播跳过隐藏/删除频道：用户隐藏/删除的频道不因刷新/启动
                // 重新显示。上次频道被隐藏/删除了就播第一个可见频道；
                // 全隐藏/全删除了就不自动起播。
                val excluded = hiddenChannels.toSet() + deletedChannels.toSet()
                val lastIdx = if (store.startLastChannel)
                    merged.indexOfFirst { it.key == store.lastChannelKey } else -1
                val startIdx = if (lastIdx >= 0 && merged[lastIdx].key !in excluded) lastIdx
                else merged.indexOfFirst { it.key !in excluded }
                if (startIdx >= 0) playChannelAt(startIdx)
            }
        }
        // EPG 先用缓存出节目单（自动采用的地址在解析订阅时已收集）
        loadEpg(autoEpg, refreshNetwork = false, generation = generation)

        if (!refreshNetwork) return
        if (!isCurrentGeneration(generation)) return

        // 多源并行拉取但限流（最多 4 路并发）：串行太慢、无限并发会打爆
        // 弱网与源站；信号量排队，取消时排队中的直接放弃。
        val fetchSemaphore = Semaphore(MAX_CONCURRENT_FETCH)
        val results = coroutineScope {
            sources.map { src ->
                async {
                    fetchSemaphore.withPermit {
                        try {
                            val text = withContext(Dispatchers.IO) {
                                if (store.isLocalSource(src.url)) {
                                    store.readLocalSource(src.url)
                                        ?: throw IllegalStateException("本地文件不存在")
                                } else {
                                    // 订阅源是用户手动添加的（家里 NAS/局域网源合法），
                                    // 传 allowPrivate=true 放行私有地址；订阅内嵌的
                                    // 线路/EPG/台标仍走严格校验（见 playUrl/loadEpg）
                                    Fetcher.fetchText(
                                        src.url, store.globalUserAgent,
                                        allowPrivate = true
                                    ).also {
                                        store.writeCache(src.url, it)
                                    }
                                }
                            }
                            src to withContext(Dispatchers.Default) {
                                PlaylistParser.parse(text, src.name)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            errors += "${src.name}：${e.message ?: e.javaClass.simpleName}"
                            null
                        }
                    }
                }
            }.awaitAll()
        }
        // 旧刷新结果丢弃，不覆盖新列表/状态
        if (!isCurrentGeneration(generation)) return
        val freshResults = results.filterNotNull()
        val freshSkipped = freshResults.sumOf { it.second.skippedScript }
        skippedRtmpsTotal = freshResults.sumOf { it.second.skippedRtmps }
        val perSourceCounts = freshResults.map { (src, result) ->
            "${src.name} ${result.channels.size} 个"
        }
        val freshAutoEpg = freshResults.firstNotNullOfOrNull { (src, result) ->
            result.epgUrls.filter { it.isNotBlank() }
                .takeIf { it.isNotEmpty() }?.let { it to src.name }
        }
        val fresh = if (freshResults.isEmpty()) emptyList()
        else withContext(Dispatchers.Default) {
            mergeChannelsFast(freshResults.flatMap { it.second.channels })
        }
        if (!isCurrentGeneration(generation)) return
        if (fresh.isNotEmpty()) {
            // 快照 key 优先：当前下标已失效（频道曾被移除）时也能恢复正在播频道
            val playingKey = if (player.currentMediaItem != null)
                (playingChannelKey ?: currentChannel?.key) else currentChannel?.key
            val playingName = (nowPlayingSnapshot ?: currentChannel)?.name
            channels = fresh
            skipped = freshSkipped
            val decision = RefreshPolicy.decide(
                playingKey, fresh.map { it.key }, player.currentMediaItem != null
            )
            currentIndex = decision.index
            if (decision.index >= 0) {
                nowPlayingSnapshot = fresh[decision.index]
                // 线路下标按正在播 URL 对齐（删源/源顺序变化后不指错线）
                val lineIdx = fresh[decision.index].lines
                    .indexOfFirst { it.url == playingLineUrl }
                if (lineIdx >= 0) currentLine = lineIdx
                else if (currentLine > fresh[decision.index].lines.lastIndex) {
                    currentLine = 0
                }
            }
            // 同名频道还在但旧线路 URL 已不在新源线路里：立即重播新源优选线路，
            // 不让已删源的地址继续播（只靠频道名 key 匹配会漏掉这层）
            val lineGone = decision.index >= 0 && player.currentMediaItem != null &&
                fresh[decision.index].lines.none { it.url == playingLineUrl }
            if (lineGone && !isCatchup) {
                // 正在播的频道线路没了：重播同频道新线路（用户隐藏正在播的
                // 频道时不断播，只是不在列表里显示，不在这里动它）。
                // 回看除外：回看地址与订阅列表无关，正在播的回看流不受
                // 线路删改影响，别把它掐掉换成直播。
                playChannelAt(decision.index)
            } else if (decision.autoplay && decision.index >= 0) {
                // 无播放时的自动起播跳过隐藏/删除频道：RefreshPolicy 固定挑第 0 个，
                // 第 0 个被隐藏/删除了就顺延到第一个可见频道，全隐藏/全删除了就不起播
                val excluded = hiddenChannels.toSet() + deletedChannels.toSet()
                val startIdx = if (fresh[decision.index].key !in excluded) decision.index
                else fresh.indexOfFirst { it.key !in excluded }
                if (startIdx >= 0) playChannelAt(startIdx)
            }
            if (decision.playingRemoved) {
                // 正在播频道被移除：清顺序相关状态（已试线路），播放不中断
                triedLines.clear()
                reconnectTried = false
                switchNotice =
                    "当前播放的「${playingName ?: "频道"}」已不在新订阅中，继续播放，换台后按新列表"
                noticeEvent++
            }
            status = buildString {
                append("已加载 ${fresh.size} 个频道（${perSourceCounts.joinToString("、")}，同名频道合并为多线路）")
                if (decision.playingRemoved) append("；原播放频道已不在新订阅中，继续播放不中断")
                if (truncatedSources > 0) {
                    append("；启用订阅超过 $MAX_SOURCES 个，仅加载前 $MAX_SOURCES 个")
                }
                if (skipped > 0) append("，跳过 $skipped 条脚本频道（javascript://）")
                if (skippedRtmpsTotal > 0) append("，跳过 $skippedRtmpsTotal 条 rtmps 线路（播放器不支持）")
                if (errors.isNotEmpty()) append("；部分源失败：${errors.joinToString("；")}")
                if (droppedLegacy > 0) append("；旧版账号登录订阅已不支持，请改用 m3u 地址重新添加")
                if (restoredBackup) append("；订阅数据损坏，已从备份恢复，请检查订阅是否完整")
            }
        } else if (merged.isEmpty()) {
            // 新源全部拉取失败且无缓存：清掉旧列表，不再显示已更换掉的频道
            channels = emptyList()
            currentIndex = -1
            loadFailed = true
            status = "订阅源加载失败：${errors.joinToString("；")}。请检查网络，或到设置修改订阅地址。"
        } else {
            status = "后台更新失败，继续使用缓存。${errors.joinToString("；")}"
        }
        skippedScriptTotal = skipped
        loading = false

        // 记住自动采用的 EPG 地址，下次打开（哪怕订阅缓存未解析出）也能先用
        val candidate = freshAutoEpg ?: autoEpg
        if (candidate != null) {
            // 列表与单地址旧键都写：列表是现行读用方，旧键留作兼容
            store.epgAutoUrls = candidate.first
            store.epgAutoUrl = candidate.first.firstOrNull() ?: ""
            store.epgAutoSource = candidate.second
        } else if (fresh.isNotEmpty()) {
            // 新订阅不带 EPG 地址：清掉旧源记住的自动 EPG，避免节目单还是旧源的
            store.epgAutoUrls = emptyList()
            store.epgAutoUrl = ""
            store.epgAutoSource = ""
        }
        loadEpg(candidate, refreshNetwork = true, generation = generation)
    }
}
