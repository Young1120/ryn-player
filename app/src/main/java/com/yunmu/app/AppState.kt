package com.yunmu.app

import android.content.Context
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
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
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
    /** 频道排序模式：0 默认 / 1 名称 / 2 收藏优先 */
    var channelSortMode by mutableIntStateOf(store.channelSortMode)
        private set

    // ---- 家长锁 ----
    /** 是否已设置 PIN */
    var pinEnabled by mutableStateOf(store.pinHash.isNotBlank())
        private set
    /** 进入设置页是否需要 PIN */
    var lockSettingsEnabled by mutableStateOf(store.lockSettings)
        private set
    /** 被锁定的分组名 */
    val lockedGroups = mutableStateListOf<String>().apply { addAll(store.loadLockedGroups()) }
    /** 被锁定的频道 key */
    val lockedChannels = mutableStateListOf<String>().apply { addAll(store.loadLockedChannels()) }
    /** 本次运行是否已通过 PIN 解锁（重启失效） */
    var sessionUnlocked by mutableStateOf(false)
        private set
    /** 被家长锁拦截、等待解锁后播放的频道（及回看节目） */
    var pendingLockChannel by mutableStateOf<Channel?>(null)
        private set
    var pendingLockProgramme by mutableStateOf<Programme?>(null)
        private set
    /** 每次拦截自增，UI 监听它弹出 PIN 输入 */
    var lockRequestEvent by mutableIntStateOf(0)
        private set
    /** 设置页当前是否被锁（UI 据此决定是否先弹 PIN） */
    val isSettingsLocked: Boolean
        get() = pinEnabled && lockSettingsEnabled && !sessionUnlocked
    /** 通用解锁动作的说明文案（如「进入设置」），UI 弹 PIN 时展示；无待解锁动作时为 null */
    var pendingUnlockLabel by mutableStateOf<String?>(null)
        private set
    /** 通用解锁动作（requestUnlock 登记，验 PIN 成功后执行一次）；频道拦截也走同一通道 */
    private var pendingUnlockAction: (() -> Unit)? = null
    /** 退后台时刻（elapsedRealtime）；0 = 未在后台。超时回前台重新上锁 */
    private var backgroundedAtElapsed = 0L
    /** 系统选择器/分享/浏览器等外跳前置位：本次退后台不计家长锁重锁计时（见 markExternalUiOpened） */
    @Volatile private var suppressRelockOnce = false
    /** 当前是否在前台：后台不自动切线/切解码/重连，避免后台唤醒播放 */
    @Volatile private var inForeground = true
    /** PIN 冷却截止（elapsedRealtime 口径，改系统时间绕不过；落盘见 Store.pinLockUntilMs，
     *  进程重启后 init 按剩余墙钟恢复，见 restorePinCooldown） */
    @Volatile private var pinLockUntilElapsed = 0L

    // ---- 回看 ----
    /** 正在回看的节目；null = 直播 */
    var catchupProgramme by mutableStateOf<Programme?>(null)
        private set
    val isCatchup: Boolean get() = catchupProgramme != null
    /** 回看状态文案（重连中/已播完/加载超时等），UI 直接展示；直播时为 null */
    var catchupStatus by mutableStateOf<String?>(null)
        private set
    /** 无声风险提示（无音轨/音轨未选中），UI 展示；正常有声时为 null */
    var noAudioWarning by mutableStateOf<String?>(null)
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
        .setRenderersFactory(
            DefaultRenderersFactory(context).setEnableDecoderFallback(true)
                .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    // 个别设备查询解码器会抛异常，兜底空表让渲染器走默认/兜底逻辑，不崩溃
                    val all = runCatching {
                        MediaCodecUtil.getDecoderInfos(
                            mimeType, requiresSecureDecoder, requiresTunnelingDecoder
                        )
                    }.getOrDefault(emptyList())
                    if (store.preferSoftwareDecoder) {
                        // 兼容优先：系统软件解码器排前（治硬解花屏/没声音），硬件兜底
                        all.sortedByDescending { info ->
                            val n = info.name.lowercase()
                            n.startsWith("omx.google") || n.startsWith("c2.android")
                        }
                    } else all
                }
        )
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 2_500, 5_000)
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
                // 音轨偏好 AAC 优先（兼容性最好），其次 MP3；治多音轨源默认选到
                // 设备解不了的 AC3/DTS 导致有画面没声音
                .setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG)
                .setMaxVideoSize(
                    if (screenW > 0) minOf(screenW, 1920) else 1920,
                    if (screenH > 0) minOf(screenH, 1080) else 1080
                )
                .build()
        }

    companion object {
        private const val SUBTITLE_OFF = "__off__"
        /** 当前版本号，更新检查与设置页展示共用 */
        const val CURRENT_VERSION = "1.0.0"
        /** 启用订阅源上限：超过只加载前 50 个（防误导入海量源拖垮刷新） */
        const val MAX_SOURCES = 50
        /** 节目预约上限 */
        const val MAX_REMINDERS = 100
        /** PIN 连续输错几次进入冷却 */
        const val PIN_MAX_FAILS = 5
        /** PIN 冷却时长 */
        const val PIN_COOLDOWN_MS = 60_000L
        /** 退后台超过此时长回前台，家长锁重新上锁 */
        const val RELOCK_AFTER_BACKGROUND_MS = 5 * 60_000L
        /** 画面冻结判定：位置连续这么久不推进视为卡顿 */
        const val FREEZE_TIMEOUT_MS = 6_000L
        /** 多源并发拉取上限 */
        private const val MAX_CONCURRENT_FETCH = 4
    }

    /** 加载错误策略接线 LoadErrorPolicy：起播（hasBeenReady=false）0 次重试
     * 立刻报错走自动切线；播放中分片刷新最多 3 次、指数退避封顶 5 秒。
     * 注意：DefaultLoadErrorHandlingPolicy 的最小重试次数由基类决定，
     * getRetryDelayMsFor 按 hasBeenReady 区分延迟，起播返回 0 不等待。 */
    private val fastFailPolicy = object : DefaultLoadErrorHandlingPolicy(
        LoadErrorPolicy.IN_PLAY_MAX_RETRIES
    ) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            LoadErrorPolicy.retryDelayMsFor(
                loadErrorInfo.errorCount, hasBeenReady
            )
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

    /** 画面冻结处理：回看重连一次；直播按卡顿切线；关自动切线只提示 */
    private fun onFrozen() {
        if (!canAutoAct() || playError != null) return
        if (isCatchup) {
            if (!reconnectCatchup("回看画面冻结")) {
                catchupStatus = "回看画面长时间未更新，可重试或返回直播"
                notifySwitch("回看画面长时间未更新，可重试或返回直播")
            }
            return
        }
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
                        when {
                            isCatchup -> {
                                // 回看持续缓冲：重连一次，再不行提示（不切直播）
                                stallJob?.cancel()
                                stallJob = scope.launch {
                                    delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                                    if (buffering && canAutoAct() &&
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
                                    stallJob = scope.launch {
                                        delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                                        if (buffering && canAutoAct()) onStall()
                                    }
                                }
                            }
                            else -> {
                                // 关了自动切线也要有超时提示，不让用户对着转圈干等
                                stallJob?.cancel()
                                stallJob = scope.launch {
                                    delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                                    if (buffering && canAutoAct() && !stallNoticeShown) {
                                        stallNoticeShown = true
                                        notifySwitch(
                                            "线路卡顿（已关闭自动切换线路，可手动切线路）"
                                        )
                                    }
                                }
                            }
                        }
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
                // 稳定播放满 30 秒才记住这条好线路（回看 URL 不记）
                val idx = currentIndex
                val line = currentLine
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

        override fun onPlayerError(error: PlaybackException) {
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
            playError = "播放失败：$reason（服务器 $host）"
        }
    }

    /**
     * 无声检测：出画面 3 秒后查音轨——无音轨或音轨未被选中时提示切线路，
     * 不再让用户对着有画面没声音干猜。暂停/后台不检测。
     */
    private fun scheduleNoAudioCheck() {
        audioCheckJob?.cancel()
        val event = playEvent
        audioCheckJob = scope.launch {
            delay(3_000)
            if (event != playEvent || !canAutoAct() || playError != null) return@launch
            val warning = when {
                audioTracks.isEmpty() ->
                    "当前线路没有音轨，可能无声，可切线路试试"
                audioTracks.none { it.selected } ->
                    "当前线路音轨未选中，可能无声，可在音轨菜单选择或切线路"
                else -> null
            }
            if (warning != null && noAudioWarning != warning) {
                noAudioWarning = warning
                notifySwitch(warning)
            } else if (warning == null) {
                noAudioWarning = null
            }
        }
    }

    init {
        restorePinCooldown()
        player.addListener(listener)
        if (store.autoCheckUpdate) checkForUpdate(silent = true)
    }

    fun release() {
        cancelAutoJobs()
        pendingUnlockAction = null
        loadJob?.cancel(); loadJob = null
        updateJob?.cancel(); updateJob = null
        reminderJob?.cancel(); reminderJob = null
        player.removeListener(listener)
        player.release()
    }

    var preferSoftwareDecoder by mutableStateOf(store.preferSoftwareDecoder)
        private set

    fun updatePreferSoftwareDecoder(enabled: Boolean) {
        if (preferSoftwareDecoder == enabled) return
        preferSoftwareDecoder = enabled
        store.preferSoftwareDecoder = enabled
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

    /** 该频道记住的好线路下标（无记录或线路已不在订阅中返回 0） */
    fun preferredLineIndex(channel: Channel): Int {
        val url = store.preferredLineUrl(channel.key) ?: return 0
        val idx = channel.lines.indexOfFirst { it.url == url }
        return if (idx >= 0) idx else 0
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
     * 覆盖：收藏/最近/隐藏/锁定/排序/自动切线/解码方式/预约/PIN 状态/更新检查开关；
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
        lockedGroups.clear()
        lockedGroups.addAll(store.loadLockedGroups().distinct())
        lockedChannels.clear()
        lockedChannels.addAll(store.loadLockedChannels().distinct())
        channelSortMode = store.channelSortMode.coerceIn(0, 2)
        pinEnabled = store.pinHash.isNotBlank()
        lockSettingsEnabled = store.lockSettings
        autoCheckUpdateEnabled = store.autoCheckUpdate
        autoSwitchEnabled = store.autoSwitchLine
        loadReminders()
        // 恢复后本次解锁与待解锁动作作废，家长锁按恢复后的锁定记录重新生效
        sessionUnlocked = false
        pendingUnlockAction = null
        pendingUnlockLabel = null
        pendingLockChannel = null
        pendingLockProgramme = null
        // EPG 重新解析：清掉旧源自动采用记录的展示状态，刷新时按恢复后的设置重选
        lastEpgUrl = ""
        epg = null
        // 解码方式立即生效：变了且正在播（非暂停/后台）重播当前节目
        val restoredDecoder = store.preferSoftwareDecoder
        if (restoredDecoder != preferSoftwareDecoder) {
            preferSoftwareDecoder = restoredDecoder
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
        if (!pinEnabled && (lockedGroups.isNotEmpty() || lockedChannels.isNotEmpty())) {
            // 备份不含 PIN：有锁定记录但本机没设 PIN 时锁不生效，提醒重设
            notifySwitch("已恢复锁定记录，请在设置里重新设置家长锁 PIN")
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

    /** 按收藏顺序返回收藏频道（隐藏的收藏不在此列出） */
    fun favoriteChannels(): List<Channel> {
        val snapshot = channels
        val index = channelIndexByKey()
        val hidden = hiddenChannels.toSet()
        return favorites.toList().mapNotNull { key ->
            index[key]?.let { snapshot.getOrNull(it) }
        }.filter { it.key !in hidden }
    }

    fun isHidden(channel: Channel): Boolean = hiddenChannels.contains(channel.key)

    /** 隐藏/取消隐藏频道；隐藏正在播放的频道不中断播放 */
    fun toggleHidden(channel: Channel) {
        if (hiddenChannels.contains(channel.key)) hiddenChannels.remove(channel.key)
        else hiddenChannels.add(channel.key)
        store.saveHiddenChannels(hiddenChannels.toSet())
    }

    /** 设置频道排序模式：0 默认 / 1 名称 / 2 收藏优先 */
    fun updateChannelSortMode(mode: Int) {
        channelSortMode = mode.coerceIn(0, 2)
        store.channelSortMode = channelSortMode
    }

    // ---- 家长锁 ----

    /** 设置/修改 PIN（只存加盐哈希）；格式不合法返回 false。设置成功后本次运行视为已解锁 */
    fun setPin(pin: String): Boolean {
        if (!PinLock.isValidPin(pin)) return false
        val salt = PinLock.newSalt()
        store.savePin(salt, PinLock.hash(pin, salt)) // salt+hash 原子同写
        pinEnabled = true
        sessionUnlocked = true
        store.pinFailCount = 0
        store.pinLockUntilMs = 0
        pinLockUntilElapsed = 0L
        return true
    }

    /** 清除 PIN 与锁定状态（锁定的分组/频道记录保留，重新设置 PIN 后继续生效） */
    fun clearPin() {
        store.clearPin() // 原子清除
        pinEnabled = false
        sessionUnlocked = false
        pendingLockChannel = null
        pendingLockProgramme = null
        pendingUnlockAction = null
        pendingUnlockLabel = null
        pinLockUntilElapsed = 0L
        store.pinFailCount = 0
        store.pinLockUntilMs = 0
    }

    // PIN 尝试冷却：连续错 PIN_MAX_FAILS 次锁定 PIN_COOLDOWN_MS。
    // 冷却截止双份记：内存用 elapsedRealtime（改系统时间绕不过），同时落盘到
    // Store.pinLockUntilMs（墙钟，进程被杀/重启后 init 按剩余墙钟恢复冷却）；
    // 墙钟本身可被改系统时间绕过，这是落盘恢复的已知代价，进程活着时以 elapsed 为准。
    // 失败次数存 Store，触发冷却时不清零：冷却结束后下次再错立即重新冷却。
    /** 启动/重建时从 Store 恢复未过期的冷却（已过期则清掉落盘的截止时间） */
    private fun restorePinCooldown() {
        val untilWall = store.pinLockUntilMs
        if (untilWall <= 0L) return
        val remainWall = untilWall - System.currentTimeMillis()
        if (remainWall > 0) {
            pinLockUntilElapsed = SystemClock.elapsedRealtime() + remainWall
        } else {
            store.pinLockUntilMs = 0
            pinLockUntilElapsed = 0L
        }
    }

    /** 剩余锁定秒数，0 表示未锁定 */
    fun pinLockRemainingSec(): Int {
        val remain = pinLockUntilElapsed - SystemClock.elapsedRealtime()
        return if (remain > 0) ((remain + 999) / 1000).toInt() else 0
    }

    /** 校验 PIN；正确则本次运行解锁（不自动执行待解锁动作，见 verifyPinAndRun）。
     *  锁定期间直接返回 false。 */
    fun verifyPin(pin: String): Boolean {
        if (!pinEnabled) return false
        if (pinLockRemainingSec() > 0) return false
        val ok = PinLock.verify(pin, store.pinSalt, store.pinHash)
        if (ok) {
            sessionUnlocked = true
            store.pinFailCount = 0
            store.pinLockUntilMs = 0
            pinLockUntilElapsed = 0L
            // 旧版单轮哈希：验证通过后就地升级为 v2 慢哈希（同盐重算，升级失败不影响本次解锁）
            if (!store.pinHash.startsWith("v2:")) {
                runCatching { store.savePin(store.pinSalt, PinLock.hash(pin, store.pinSalt)) }
            }
        } else {
            val fails = store.pinFailCount + 1
            if (fails >= PIN_MAX_FAILS) {
                // 触发冷却不清零失败次数：冷却结束后下次再错立即重新冷却，不给 5 次新额度
                store.pinFailCount = fails
                pinLockUntilElapsed = SystemClock.elapsedRealtime() + PIN_COOLDOWN_MS
                store.pinLockUntilMs = System.currentTimeMillis() + PIN_COOLDOWN_MS
            } else {
                store.pinFailCount = fails
            }
        }
        return ok
    }

    /**
     * 统一解锁入口：未设 PIN 或已解锁时立即执行 action 返回 true；
     * 否则登记待解锁动作并通知 UI 弹 PIN（监听 lockRequestEvent，
     * 文案读 pendingUnlockLabel），返回 false。
     * 例：state.requestUnlock("进入设置") { showSettings = true }
     */
    fun requestUnlock(label: String, action: () -> Unit): Boolean {
        if (!pinEnabled || sessionUnlocked) {
            action()
            return true
        }
        // 单槽位待解锁请求：已有请求在等 PIN 时不覆盖，先到的优先（后到的丢弃，不弹新 PIN 框）
        if (pendingUnlockAction != null) return false
        pendingUnlockLabel = label
        pendingUnlockAction = action
        lockRequestEvent++
        return false
    }

    /** 验 PIN 并执行待解锁动作（频道拦截/通用动作统一走这里）；PIN 错返回 false 不执行 */
    fun verifyPinAndRun(pin: String): Boolean {
        if (!verifyPin(pin)) return false
        runPendingUnlock()
        return true
    }

    /** 执行并清除待解锁动作（已解锁状态下调用；无待动作时无操作） */
    fun runPendingUnlock() {
        val action = pendingUnlockAction
        pendingUnlockAction = null
        pendingUnlockLabel = null
        pendingLockChannel = null
        pendingLockProgramme = null
        action?.invoke()
    }

    /** 取消待解锁动作（UI 取消 PIN 输入时调用） */
    fun cancelPendingUnlock() {
        pendingUnlockAction = null
        pendingUnlockLabel = null
        pendingLockChannel = null
        pendingLockProgramme = null
    }

    /** 立即重新上锁（清本次解锁与待解锁动作）；正在播被锁频道则暂停并提示 */
    fun relock() {
        sessionUnlocked = false
        cancelPendingUnlock()
        interruptIfPlayingLocked("家长锁已重新锁定")
    }

    /**
     * 打开系统选择器/分享面板/浏览器等外部界面前调用（MainActivity onStop 的 suppressPip
     * 处、或设置页 suppressPip() 处顺带调用）：标记本次离开是外跳，下一次 onAppBackground
     * 不计家长锁重锁超时；回前台时标记自动清除，只生效一次。
     * 注意：只改 AppState.kt 的本次任务未动调用点，接线见上——不接线时本标记永不置位，
     * 退后台仍按原有 5 分钟规则重锁。
     */
    fun markExternalUiOpened() {
        suppressRelockOnce = true
    }

    /**
     * 退后台记录（MainActivity onStop 调用）：停看门狗，后台不自动动作。
     * recordRelockTimer=false 用于画中画（仍在看，不计家长锁超时）。
     * markExternalUiOpened 置位时同样不计超时：用户只是在挑文件/分享/看下载页，
     * 不是离开 App，不应回来就被重锁。
     */
    fun onAppBackground(recordRelockTimer: Boolean = true) {
        inForeground = false
        if (suppressRelockOnce) {
            suppressRelockOnce = false
        } else if (recordRelockTimer) {
            backgroundedAtElapsed = SystemClock.elapsedRealtime()
        }
        freezeJob?.cancel(); freezeJob = null
        audioCheckJob?.cancel(); audioCheckJob = null
    }

    /**
     * 回前台检查（MainActivity onStart 调用）：退后台超 5 分钟则重新上锁，
     * 正在播被锁频道时暂停并弹 PIN（解锁后恢复播放）。
     * 返回 true 表示播放因重新上锁被中断（MainActivity 不要自动恢复播放）；
     * 仅重新上锁但播的不是被锁内容时返回 false，可正常恢复。
     */
    fun onAppForeground(): Boolean {
        inForeground = true
        suppressRelockOnce = false
        val awayMs = if (backgroundedAtElapsed > 0)
            SystemClock.elapsedRealtime() - backgroundedAtElapsed else 0L
        backgroundedAtElapsed = 0L
        var interruptedForLock = false
        if (awayMs >= RELOCK_AFTER_BACKGROUND_MS && pinEnabled && sessionUnlocked) {
            sessionUnlocked = false
            val playing = nowPlayingSnapshot ?: currentChannel
            if (playing != null && isLocked(playing) && player.playWhenReady) {
                player.pause()
                interruptedForLock = true
                requestUnlock("继续播放「${playing.name}」") { player.play() }
            } else {
                notifySwitch("家长锁已重新锁定")
            }
        }
        if (player.playbackState == Player.STATE_READY && player.playWhenReady) {
            startFreezeWatchdog()
        }
        return interruptedForLock
    }

    /** 耳机拔出/音频变嘈杂（MainActivity 广播调用）：暂停并提示，不自动恢复 */
    fun onAudioBecomingNoisy() {
        if (player.playWhenReady) {
            player.pause()
            notifySwitch("耳机已断开，播放已暂停")
        }
    }

    /** 正在播的频道被锁定时中断播放并提示（加锁/重新上锁共用） */
    private fun interruptIfPlayingLocked(reason: String) {
        val playing = nowPlayingSnapshot ?: currentChannel ?: return
        if (!pinEnabled) return
        val lockedNow = lockedChannels.contains(playing.key) ||
            lockedGroups.contains(playing.group)
        if (lockedNow && player.playWhenReady) {
            player.pause()
            notifySwitch("$reason：「${playing.name}」播放已暂停，解锁后可继续")
        }
    }

    fun updateLockSettingsEnabled(enabled: Boolean) {
        lockSettingsEnabled = enabled
        store.lockSettings = enabled
    }

    fun toggleLockedGroup(group: String) {
        if (lockedGroups.contains(group)) {
            lockedGroups.remove(group)
        } else {
            lockedGroups.add(group)
            // 正在播的频道属于刚加锁的分组：立即中断并提示，不等下次选台
            if ((nowPlayingSnapshot ?: currentChannel)?.group == group) {
                interruptIfPlayingLocked("当前频道所在分组已加锁")
            }
        }
        store.saveLockedGroups(lockedGroups.toSet())
    }

    fun toggleLockedChannel(channel: Channel) {
        if (lockedChannels.contains(channel.key)) {
            lockedChannels.remove(channel.key)
        } else {
            lockedChannels.add(channel.key)
            // 正在播的频道被加锁：立即中断并提示
            if ((nowPlayingSnapshot ?: currentChannel)?.key == channel.key) {
                interruptIfPlayingLocked("当前频道已加锁")
            }
        }
        store.saveLockedChannels(lockedChannels.toSet())
    }

    fun isLockedGroup(group: String): Boolean = lockedGroups.contains(group)

    fun isLockedChannel(channel: Channel): Boolean = lockedChannels.contains(channel.key)

    /** 该频道当前是否被家长锁拦住（已设置 PIN、未解锁、且频道或其分组被锁定） */
    fun isLocked(channel: Channel): Boolean =
        pinEnabled && !sessionUnlocked &&
            (lockedChannels.contains(channel.key) || lockedGroups.contains(channel.group))

    /**
     * 家长锁拦截：目标被锁时登记待播动作并通知 UI 弹 PIN，返回 true 表示已拦截。
     * 自动切线（auto）不走这里，避免已在播的频道中途被拦。
     * UI 验 PIN 统一调 verifyPinAndRun(pin)，成功自动续播；旧的
     * verifyPin + unlockAndPlayPending 两步调用仍兼容。
     */
    private fun interceptIfLocked(channel: Channel, programme: Programme? = null): Boolean {
        if (!isLocked(channel)) return false
        // 单槽位待解锁请求：已有请求在等 PIN 时不覆盖，先到的优先；本次拦截仍返回 true
        if (pendingUnlockAction != null) return true
        pendingLockChannel = channel
        pendingLockProgramme = programme
        pendingUnlockLabel = if (programme != null)
            "回看「${channel.name}」" else "播放「${channel.name}」"
        pendingUnlockAction = {
            if (programme != null) playCatchup(channel, programme)
            else playChannel(channel)
        }
        lockRequestEvent++
        return true
    }

    /** 兼容旧 UI：PIN 校验通过后调用，解锁并播放被拦截的频道（或回看节目）。
     *  只认已验过 PIN 的状态：verifyPin 通过后 sessionUnlocked 为 true 才执行；
     *  未验 PIN 直接调这里不再自动解锁（旧实现无条件置 sessionUnlocked=true 是绕过）。
     *  新 UI 请直接用 verifyPinAndRun(pin) 或 unlockAndPlayPending(pin) 一步完成。
     *  返回是否执行了待解锁动作。 */
    fun unlockAndPlayPending(): Boolean {
        if (!sessionUnlocked) return false
        runPendingUnlock()
        return true
    }

    /** 一步完成：验 PIN，成功则执行待解锁动作；PIN 错或冷却中返回 false 不执行 */
    fun unlockAndPlayPending(pin: String): Boolean = verifyPinAndRun(pin)

    /** 兼容旧 UI：取消 PIN 输入时调用，清掉待播记录 */
    fun cancelPendingLock() {
        cancelPendingUnlock()
    }

    // ---- 回看 ----

    fun canCatchup(channel: Channel): Boolean =
        channel.lines.any { Catchup.isSupported(it) }

    /**
     * 回看指定节目：找第一条能拼出回看 URL 的线路播放。
     * 被家长锁拦截或无可用回看线路时返回 false。
     * 回看期间禁用自动切线，失败只显示错误，不会切回直播。
     */
    fun playCatchup(channel: Channel, programme: Programme): Boolean {
        val channelIndex = channels.indexOfFirst { it.key == channel.key }
        if (channelIndex < 0) return false
        if (interceptIfLocked(channel, programme)) return false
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
     * 在 EPG 中搜索节目（隐藏频道不参与）。
     * 并发安全：先快照 channels/epg/隐藏集合再搜索，刷新并发替换列表
     * 不会让搜索看到一半新一半旧的数据。
     */
    fun searchProgrammes(query: String): List<ProgrammeHit> {
        val data = epg ?: return emptyList()
        if (query.isBlank()) return emptyList()
        val hidden = hiddenChannels.toSet()
        val snapshot = channels.filter { it.key !in hidden }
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
        val hidden = hiddenChannels.toSet()
        val snapshot = channels.filter { it.key !in hidden }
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
     */
    fun playLine(
        channelIndex: Int,
        lineIndex: Int,
        auto: Boolean = false,
        keepTried: Boolean = false
    ) {
        val ch = channels.getOrNull(channelIndex) ?: return
        if (ch.lines.isEmpty()) return
        // 家长锁：手动播放被锁频道先拦截弹 PIN（自动切线不拦截）
        if (!auto && interceptIfLocked(ch)) return
        val safeLine = lineIndex.coerceIn(0, ch.lines.lastIndex)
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
        // rtmps 线路：播放器不支持，解析层已跳过；手动地址/回看拼出的 rtmps
        // 到这里拦截并明示，不静默降级成 rtmp（加密流当明文发既连不上也泄漏意图）
        if (PlaybackUrls.isRtmps(url)) {
            buffering = false
            playError = "该线路为 rtmps 加密流，当前播放器不支持，请换线路或换源"
            notifySwitch("rtmps 线路播放器不支持，已跳过")
            return
        }
        // 起播前校验播放目标：订阅带来的线路地址只许公网（防 DNS 重绑定/SSRF），
        // 私有/解析到内网的地址拒绝播放并明示；校验失败不建播放器
        runCatching { Fetcher.validateTargetUrl(url) }.onFailure { e ->
            buffering = false
            playError = "播放失败：${e.message ?: "地址校验未通过"}"
            notifySwitch("该线路地址被拒绝：${e.message ?: "校验未通过"}")
            return
        }
        catchupProgramme = catchup
        if (catchup == null) catchupStatus = null
        cancelAutoJobs()
        bufferStarts.clear()
        stallNoticeShown = false
        noAudioWarning = null
        if (!auto) {
            triedLines.clear()
            lastStallSwitchAt = 0L
            behindLiveResyncCount = 0
        }
        if (!keepTried) {
            reconnectTried = false
            catchupRetryTried = false
        }
        // 新起播（换台/手动切线）重置 RTSP 回落状态，从 TCP 重新开始
        if (!auto) {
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
            .setConnectTimeoutMs(10_000)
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
        val idx = channelIndex
        val ln = safeLine
        val event = playEvent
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

    /** 播放频道（优先用记住的好线路）；选台失败记日志并提示，不静默无反应 */
    fun playChannelAt(channelIndex: Int) {
        val ch = channels.getOrNull(channelIndex)
        if (ch == null) {
            notifySwitch("选台失败：频道不存在")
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

    /**
     * 左右/上下键顺序换台：跳过隐藏与被家长锁锁定的频道
     * （锁定频道只能在选台列表里明确选择后输 PIN，避免连按换台被 PIN 打断）。
     */
    fun stepChannel(delta: Int) {
        if (channels.isEmpty()) return
        val step = if (delta < 0) -1 else 1
        var next = if (currentIndex < 0) (if (step > 0) -1 else 0) else currentIndex
        repeat(channels.size) {
            next = (next + step + channels.size) % channels.size
            val candidate = channels[next]
            if (!isHidden(candidate) && !isLocked(candidate) && candidate.lines.isNotEmpty()) {
                playChannelAt(next)
                return
            }
        }
        notifySwitch("没有可播放的频道")
    }

    fun nextLine() {
        val ch = currentChannel ?: return
        if (ch.lines.size <= 1) return
        playLine(currentIndex, (currentLine + 1) % ch.lines.size)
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
        var h = System.identityHashCode(channels)
        h = 31 * h + hiddenChannels.toList().hashCode()
        h = 31 * h + favorites.toList().hashCode()
        h = 31 * h + recent.toList().hashCode()
        return h
    }

    fun groups(): List<String> {
        val key = computeGroupKey()
        if (groupCacheKey == key) return cachedGroups
        val snapshot = channels
        val hidden = hiddenChannels.toSet()
        val visible = snapshot.filter { it.key !in hidden }
        // 地区分组只计可见频道：隐藏频道凑数成组会出现点开为空的分组
        val regionCounts = visible.mapNotNull { regionOf(it) }
            .groupingBy { it }.eachCount()
        val regions = regionCounts.filterValues { it >= 3 }.keys.sorted()
            .map { "地区·$it" }
        val result = (listOf("全部", "收藏", "最近", "已隐藏") + regions +
            snapshot.map { it.group }).distinct()
        // 同步计数缓存（只在变化时写状态，避免组合期反复触发重组）
        val index = channelIndexByKey()
        val counts = HashMap<String, Int>()
        counts["全部"] = visible.size
        counts["已隐藏"] = snapshot.size - visible.size
        counts["收藏"] = favorites.count { k -> index[k]?.let {
            snapshot.getOrNull(it)?.key !in hidden } == true }
        counts["最近"] = recent.count { k -> index[k]?.let {
            snapshot.getOrNull(it)?.key !in hidden } == true }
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
     * 隐藏频道默认不显示（搜索同样过滤），只在「已隐藏」分组列出；
     * 「收藏」按收藏顺序；排序模式只改变顺序，下标值仍是全局台号。
     * 全程用快照集合判断，刷新并发替换不影响本次结果一致性。
     */
    fun visibleChannels(group: String, query: String = ""): List<Pair<Int, Channel>> {
        val snapshot = channels
        val hidden = hiddenChannels.toSet()
        val favoriteSnapshot = favorites.toList()
        val favoriteSet = favoriteSnapshot.toSet()
        val indexed = snapshot.withIndex().map { it.index to it.value }
        val index = channelIndexByKey()
        fun byKeys(keys: List<String>): List<Pair<Int, Channel>> =
            keys.mapNotNull { k -> index[k]?.let { i ->
                snapshot.getOrNull(i)?.let { i to it } } }
                .filter { it.second.key !in hidden }
        val base = when {
            query.isNotBlank() -> indexed.filter {
                it.second.key !in hidden && (
                    it.second.name.contains(query, ignoreCase = true) ||
                        it.second.group.contains(query, ignoreCase = true)
                    )
            }
            group == "全部" -> indexed.filter { it.second.key !in hidden }
            group == "收藏" -> byKeys(favoriteSnapshot)
            group == "最近" -> byKeys(recent.toList())
            group == "已隐藏" -> indexed.filter { it.second.key in hidden }
            group.startsWith("地区·") -> indexed.filter {
                regionOf(it.second) == group.removePrefix("地区·") &&
                    it.second.key !in hidden
            }
            else -> indexed.filter { it.second.group == group && it.second.key !in hidden }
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

    /** 订阅地址归一化（去重比较用）：去空白、scheme/host 小写 */
    private fun normalizeSourceUrl(url: String): String {
        val trimmed = url.trim()
        val uri = runCatching { android.net.Uri.parse(trimmed) }.getOrNull()
            ?: return trimmed.lowercase()
        val scheme = uri.scheme?.lowercase() ?: return trimmed.lowercase()
        val host = uri.host?.lowercase() ?: return trimmed.lowercase()
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.path.orEmpty().trimEnd('/')
        val query = uri.query?.let { "?$it" } ?: ""
        return "$scheme://$host$port$path$query"
    }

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
     * 清理与被删源相关的顺序敏感状态——待解锁频道只来自被删源则取消待解锁、
     * 自动 EPG 来自被删源则作废重选、已试线路记录清空（线路顺序已变）——再刷新。
     * deletedSourceNames 传被删/停用的源名（与 StreamLine.sourceName 对应）。
     */
    fun onSourcesChanged(deletedSourceNames: Collection<String> = emptyList()) {
        if (deletedSourceNames.isNotEmpty()) {
            val deleted = deletedSourceNames.toSet()
            pendingLockChannel?.let { pending ->
                if (pending.lines.isNotEmpty() &&
                    pending.lines.all { it.sourceName in deleted }
                ) {
                    cancelPendingUnlock()
                }
            }
            if (store.epgAutoSource in deleted) {
                store.epgAutoUrl = ""
                store.epgAutoSource = ""
                lastEpgUrl = ""
            }
            // 线路集合/顺序可能已变，旧的已试记录不再对应新线路
            triedLines.clear()
            reconnectTried = false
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
            cancelPendingUnlock()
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
                }
            }
            if (!refreshNetwork) loading = false
            status = "已从缓存加载 ${merged.size} 个频道，正在后台更新…"
            if (currentIndex < 0 && player.currentMediaItem == null) {
                val idx = if (store.startLastChannel)
                    merged.indexOfFirst { it.key == store.lastChannelKey } else -1
                playChannelAt(if (idx >= 0) idx else 0)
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
            if (decision.autoplay && decision.index >= 0) {
                playChannelAt(decision.index)
            }
            if (decision.playingRemoved) {
                // 正在播频道被移除：清顺序相关状态（已试线路/待解锁），播放不中断
                triedLines.clear()
                reconnectTried = false
                if (pendingLockChannel?.key == playingKey) cancelPendingUnlock()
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
