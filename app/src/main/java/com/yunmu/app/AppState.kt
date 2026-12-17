package com.yunmu.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.rtmp.RtmpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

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

    // ---- 回看 ----
    /** 正在回看的节目；null = 直播 */
    var catchupProgramme by mutableStateOf<Programme?>(null)
        private set
    val isCatchup: Boolean get() = catchupProgramme != null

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
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguages("zh", "chi", "zho", "en")
                .build()
        }

    companion object {
        private const val SUBTITLE_OFF = "__off__"
        /** 当前版本号，更新检查与设置页展示共用 */
        const val CURRENT_VERSION = "0.5.18"
    }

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
    private var mimeFallbackTried = false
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
        val ch = currentChannel ?: return
        if (ch.lines.size <= 1) return
        val remain = AutoSwitchPolicy.cooldownRemainingMs(lastStallSwitchAt, now())
        if (remain > 0) {
            // 冷却期内不重复触发；冷却结束若仍在缓冲再判定
            stallJob?.cancel()
            stallJob = scope.launch {
                delay(remain)
                if (buffering && player.playWhenReady) onStall()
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

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            buffering = state == Player.STATE_BUFFERING
            when (state) {
                Player.STATE_READY -> {
                    playError = null
                    hasBeenReady = true
                    startupJob?.cancel(); startupJob = null
                    stallJob?.cancel(); stallJob = null
                }
                Player.STATE_BUFFERING -> {
                    if (!isCatchup && hasBeenReady && autoSwitchEnabled && player.playWhenReady) {
                        val t = now()
                        bufferStarts += t
                        bufferStarts.removeAll { t - it > AutoSwitchPolicy.REPEAT_WINDOW_MS }
                        if (AutoSwitchPolicy.isRepeatBuffering(bufferStarts, t)) {
                            bufferStarts.clear()
                            onStall()
                        } else {
                            stallJob?.cancel()
                            stallJob = scope.launch {
                                delay(AutoSwitchPolicy.STALL_BUFFER_MS)
                                if (buffering && player.playWhenReady) onStall()
                            }
                        }
                    }
                }
                Player.STATE_ENDED -> {
                    stallJob?.cancel(); stallJob = null
                    // 直播断流：自动切线/重连，不黑屏无提示
                    if (!isCatchup && hasBeenReady && playError == null) {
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
                    if (currentIndex == idx && currentLine == line && isPlaying) {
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
            // 格式误判兜底：按 HLS 试播解析失败时，换普通流重试一次（无后缀地址两种都有）
            val parsingError = error.errorCode in setOf(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
            )
            if (!isCatchup && parsingError && !mimeFallbackTried &&
                currentMime == PlaybackUrls.MIME_HLS && currentIndex >= 0
            ) {
                mimeFallbackTried = true
                notifySwitch("线路 ${currentLine + 1} 格式识别失败，换一种方式重试…")
                playUrl(currentIndex, currentLine, currentPlayUrl, null,
                    auto = true, keepTried = true, forceProgressive = true)
                return
            }
            if (!isCatchup && autoSwitchEnabled && autoSwitchToNext("播放失败")) return
            // 单线路频道：自动重连一次再报失败（多线路已在上面换线）
            val ch = currentChannel
            if (!isCatchup && autoSwitchEnabled && ch != null && ch.lines.size <= 1 && !reconnectTried) {
                reconnectTried = true
                notifySwitch("播放失败，正在重连…")
                playLine(currentIndex, currentLine, auto = true, keepTried = true)
                return
            }
            buffering = false
            playError = "播放失败：$reason（服务器 $host）"
        }
    }

    init {
        player.addListener(listener)
        if (store.autoCheckUpdate) checkForUpdate(silent = true)
    }

    fun release() {
        cancelAutoJobs()
        loadJob?.cancel(); loadJob = null
        updateJob?.cancel(); updateJob = null
        reminderJob?.cancel(); reminderJob = null
        player.removeListener(listener)
        player.release()
    }

    var preferSoftwareDecoder by mutableStateOf(store.preferSoftwareDecoder)
        private set

    fun updatePreferSoftwareDecoder(enabled: Boolean) {
        preferSoftwareDecoder = enabled
        store.preferSoftwareDecoder = enabled
        // 切换后重播当前频道使新解码方式立即生效
        if (currentIndex >= 0 && !isCatchup) playLine(currentIndex, currentLine, auto = true, keepTried = true)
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

    /** 未来节目确认键预约/取消；到点前 1 分钟弹提示 */
    fun toggleReminder(channel: Channel, programme: Programme): Boolean {
        val exists = isReminded(channel, programme)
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
        reminders = store.loadReminders()
            .map { Reminder(it.channelKey, it.channelName, it.title, it.startMs) }
            .filter { it.startMs > now - 60_000 }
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
        if (!enabled) {
            startupJob?.cancel(); startupJob = null
            stallJob?.cancel(); stallJob = null
        }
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

    /** 选择音轨/字幕轨并按频道记住（字幕传 null 表示关闭字幕） */
    fun selectTrack(isAudio: Boolean, option: TrackOption?) {
        val type = if (isAudio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        val builder = player.trackSelectionParameters.buildUpon()
        if (option == null) {
            builder.setTrackTypeDisabled(type, true)
        } else {
            val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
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
                player.currentTracks.groups.getOrNull(opt.groupIndex)?.let { group ->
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
                player.currentTracks.groups.getOrNull(opt.groupIndex)?.let { group ->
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

    /** 备份恢复后：重读收藏/隐藏/锁定/排序/开关等并刷新订阅 */
    fun applyRestoredBackup() {
        val storedFavorites = store.loadStringSet("favorites")
        val restoredOrder = store.loadFavoriteOrder()
        favorites.clear()
        favorites.addAll(restoredOrder.distinct().filter { it in storedFavorites })
        favorites.addAll(storedFavorites.filter { it !in favorites })
        favoriteOrder.clear()
        favoriteOrder.addAll(favorites)
        recent.clear()
        recent.addAll(store.loadRecent().distinct())
        hiddenChannels.clear()
        hiddenChannels.addAll(store.loadHiddenChannels())
        lockedGroups.clear()
        lockedGroups.addAll(store.loadLockedGroups())
        lockedChannels.clear()
        lockedChannels.addAll(store.loadLockedChannels())
        channelSortMode = store.channelSortMode
        pinEnabled = store.pinHash.isNotBlank()
        lockSettingsEnabled = store.lockSettings
        autoCheckUpdateEnabled = store.autoCheckUpdate
        autoSwitchEnabled = store.autoSwitchLine
        // 同步解码方式与预约提醒；恢复后本次解锁作废，家长锁重新生效
        preferSoftwareDecoder = store.preferSoftwareDecoder
        loadReminders()
        sessionUnlocked = false
        if (!pinEnabled && (lockedGroups.isNotEmpty() || lockedChannels.isNotEmpty())) {
            // 备份不含 PIN：有锁定记录但本机没设 PIN 时锁不生效，提醒重设
            notifySwitch("已恢复锁定记录，请在设置里重新设置家长锁 PIN")
        }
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

    /** 按收藏顺序返回收藏频道（隐藏的收藏不在此列出） */
    fun favoriteChannels(): List<Channel> =
        favorites.mapNotNull { key -> channels.firstOrNull { it.key == key } }
            .filter { !isHidden(it) }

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
        return true
    }

    /** 清除 PIN 与锁定状态（锁定的分组/频道记录保留，重新设置 PIN 后继续生效） */
    fun clearPin() {
        store.clearPin() // 原子清除
        pinEnabled = false
        sessionUnlocked = false
        pendingLockChannel = null
        pendingLockProgramme = null
    }

    // PIN 尝试冷却：连续错 5 次锁定 60 秒（双端共用，存 Store 防重启绕过）
    /** 剩余锁定秒数，0 表示未锁定 */
    fun pinLockRemainingSec(): Int {
        val remain = store.pinLockUntilMs - System.currentTimeMillis()
        return if (remain > 0) ((remain + 999) / 1000).toInt() else 0
    }

    /** 校验 PIN；正确则本次运行解锁。锁定期间直接返回 false。 */
    fun verifyPin(pin: String): Boolean {
        if (!pinEnabled) return false
        if (pinLockRemainingSec() > 0) return false
        val ok = PinLock.verify(pin, store.pinSalt, store.pinHash)
        if (ok) {
            sessionUnlocked = true
            store.pinFailCount = 0
            store.pinLockUntilMs = 0
        } else {
            val fails = store.pinFailCount + 1
            if (fails >= 5) {
                store.pinFailCount = 0
                store.pinLockUntilMs = System.currentTimeMillis() + 60_000
            } else {
                store.pinFailCount = fails
            }
        }
        return ok
    }

    fun updateLockSettingsEnabled(enabled: Boolean) {
        lockSettingsEnabled = enabled
        store.lockSettings = enabled
    }

    fun toggleLockedGroup(group: String) {
        if (lockedGroups.contains(group)) lockedGroups.remove(group)
        else lockedGroups.add(group)
        store.saveLockedGroups(lockedGroups.toSet())
    }

    fun toggleLockedChannel(channel: Channel) {
        if (lockedChannels.contains(channel.key)) lockedChannels.remove(channel.key)
        else lockedChannels.add(channel.key)
        store.saveLockedChannels(lockedChannels.toSet())
    }

    fun isLockedGroup(group: String): Boolean = lockedGroups.contains(group)

    fun isLockedChannel(channel: Channel): Boolean = lockedChannels.contains(channel.key)

    /** 该频道当前是否被家长锁拦住（已设置 PIN、未解锁、且频道或其分组被锁定） */
    fun isLocked(channel: Channel): Boolean =
        pinEnabled && !sessionUnlocked &&
            (lockedChannels.contains(channel.key) || lockedGroups.contains(channel.group))

    /**
     * 家长锁拦截：目标被锁时记下待播频道/节目并通知 UI 弹 PIN，返回 true 表示已拦截。
     * 自动切线（auto）不走这里，避免已在播的频道中途被拦。
     */
    private fun interceptIfLocked(channel: Channel, programme: Programme? = null): Boolean {
        if (!isLocked(channel)) return false
        pendingLockChannel = channel
        pendingLockProgramme = programme
        lockRequestEvent++
        return true
    }

    /** PIN 校验通过后调用：解锁并播放被拦截的频道（或回看节目） */
    fun unlockAndPlayPending() {
        sessionUnlocked = true
        val channel = pendingLockChannel
        val programme = pendingLockProgramme
        pendingLockChannel = null
        pendingLockProgramme = null
        if (channel == null) return
        if (programme != null) playCatchup(channel, programme)
        else playChannel(channel)
    }

    /** UI 取消 PIN 输入时调用：清掉待播记录 */
    fun cancelPendingLock() {
        pendingLockChannel = null
        pendingLockProgramme = null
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
        if (currentIndex >= 0) playChannelAt(currentIndex)
    }

    // ---- 节目搜索 / 更新检查 ----

    /** 在 EPG 中搜索节目（隐藏频道不参与） */
    fun searchProgrammes(query: String): List<ProgrammeHit> {
        val data = epg ?: return emptyList()
        if (query.isBlank()) return emptyList()
        return ProgrammeSearch.search(
            channels.filter { !isHidden(it) }, data, query, now(), 50
        )
    }

    fun updateAutoCheckUpdate(enabled: Boolean) {
        autoCheckUpdateEnabled = enabled
        store.autoCheckUpdate = enabled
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
                // 多端点兜底：version.json 国内镜像优先，GitHub API 最后。
                // 手动检查三端点都查取最高版本（镜像缓存可能陈旧）；
                // silent 启动检查首个端点成功即停，少打请求、快进快出。
                var release: UpdateCheck.Release? = null
                val errors = mutableListOf<String>()
                for (url in UpdateCheck.endpoints()) {
                    try {
                        val json = withContext(Dispatchers.IO) {
                            Fetcher.fetchTextWithHeaders(
                                url,
                                store.globalUserAgent,
                                mapOf("Accept" to "application/vnd.github+json")
                            )
                        }
                        val found = UpdateCheck.parseEndpoint(url, json, CURRENT_VERSION)
                        if (found == null) {
                            errors += "HTTP 404（无版本信息）"
                        } else if (release == null ||
                            UpdateCheck.isNewerVersion(found.tag, release.tag)
                        ) {
                            release = found
                        }
                        if (silent && found != null) break
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        errors += FetchErrors.describe(e)
                    }
                }
                if (release != null && release.isNewer) {
                    updateInfo = release
                    updateMessage = "发现新版本，可前往发布页下载更新"
                } else if (release != null) {
                    updateInfo = null
                    if (!silent) updateMessage = "已是最新版本（$CURRENT_VERSION）"
                } else if (!silent) {
                    updateMessage = "检查更新失败：${UpdateCheck.failureMessage(errors)}"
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

    /**
     * 实际起播：直播（catchup=null）与回看共用播放器设置。
     * 回看时不启用起播超时自动切线，失败只显示错误。
     */
    private fun playUrl(
        channelIndex: Int,
        lineIndex: Int,
        url: String,
        catchup: Programme?,
        auto: Boolean = false,
        keepTried: Boolean = false,
        forceProgressive: Boolean = false
    ) {
        val ch = channels.getOrNull(channelIndex) ?: return
        if (ch.lines.isEmpty()) return
        val safeLine = lineIndex.coerceIn(0, ch.lines.lastIndex)
        val line = ch.lines[safeLine]
        catchupProgramme = catchup
        cancelAutoJobs()
        bufferStarts.clear()
        if (!auto) {
            triedLines.clear()
            lastStallSwitchAt = 0L
        }
        if (!keepTried) { reconnectTried = false; mimeFallbackTried = false }
        triedLines += safeLine
        hasBeenReady = false
        currentIndex = channelIndex
        currentLine = safeLine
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
        val referer = line.referer?.takeIf { it.isNotBlank() }
            ?: store.globalReferer.takeIf { it.isNotBlank() }
        val headers = mutableMapOf<String, String>()
        if (referer != null) headers["Referer"] = referer
        val dataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setDefaultRequestProperties(headers)
        // 按协议分发数据源：rtmp 走 RTMP 数据源（此前只有 HTTP 工厂，
        // rtmp 线路直接报不支持），其余走带 UA/Referer 的 HTTP 工厂
        val schemeFactory = DataSource.Factory {
            val uri = android.net.Uri.parse(url)
            if (uri.scheme.equals("rtmp", ignoreCase = true)) {
                RtmpDataSource.Factory().createDataSource()
            } else {
                dataSourceFactory.createDataSource()
            }
        }
        val mediaSourceFactory =
            DefaultMediaSourceFactory(context).setDataSourceFactory(schemeFactory)
        // 明确指定格式：无 .m3u8 后缀的 HLS 地址靠后缀推断会误判（真机播放失败主因之一）
        currentPlayUrl = url
        currentMime = if (forceProgressive) null else PlaybackUrls.mimeType(url)
        val mediaItem = MediaItem.Builder().setUri(url)
            .apply { currentMime?.let { setMimeType(it) } }
            .build()
        // 清掉上一频道残留的音轨/字幕覆盖：覆盖指向旧频道的轨道组，
        // 新频道无匹配轨道时会没声音；记住的偏好在轨道就绪后重新套用
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        player.setMediaSource(mediaSourceFactory.createMediaSource(mediaItem))
        player.prepare()
        player.play()
        // 起播超时：10 秒未出画面自动换下一线路；单线路则重连一次后报具体原因
        if (catchup == null && autoSwitchEnabled) {
            val idx = channelIndex
            val ln = safeLine
            startupJob = scope.launch {
                delay(AutoSwitchPolicy.STARTUP_TIMEOUT_MS)
                if (currentIndex == idx && currentLine == ln && !hasBeenReady &&
                    playError == null && player.playWhenReady
                ) {
                    if (!autoSwitchToNext("加载超时")) {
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

    fun groups(): List<String> {
        // 地区分组只计可见频道：隐藏频道凑数成组会出现点开为空的分组
        val regions = channels.filter { !isHidden(it) }
            .mapNotNull { regionOf(it) }.groupingBy { it }.eachCount()
            .filterValues { it >= 3 }.keys.sorted()
            .map { "地区·$it" }
        return (listOf("全部", "收藏", "最近", "已隐藏") + regions +
            channels.map { it.group }).distinct()
    }

    /**
     * 某分组（或搜索词）下的频道，带全局下标（台号）。
     * 隐藏频道默认不显示（搜索同样过滤），只在「已隐藏」分组列出；
     * 「收藏」按收藏顺序；排序模式只改变顺序，下标值仍是全局台号。
     */
    fun visibleChannels(group: String, query: String = ""): List<Pair<Int, Channel>> {
        val indexed = channels.withIndex().map { it.index to it.value }
        val base = when {
            query.isNotBlank() -> indexed.filter {
                !isHidden(it.second) && (
                    it.second.name.contains(query, ignoreCase = true) ||
                        it.second.group.contains(query, ignoreCase = true)
                    )
            }
            group == "全部" -> indexed.filter { !isHidden(it.second) }
            group == "收藏" -> favorites.mapNotNull { key ->
                indexed.firstOrNull { it.second.key == key }
            }.filter { !isHidden(it.second) }
            group == "最近" -> recent.mapNotNull { key ->
                indexed.firstOrNull { it.second.key == key }
            }.filter { !isHidden(it.second) }
            group == "已隐藏" -> indexed.filter { isHidden(it.second) }
            group.startsWith("地区·") -> indexed.filter {
                regionOf(it.second) == group.removePrefix("地区·") && !isHidden(it.second)
            }
            else -> indexed.filter { it.second.group == group && !isHidden(it.second) }
        }
        return when (channelSortMode) {
            // 名称排序；收藏组保持手动顺序
            1 -> if (group == "收藏" && query.isBlank()) base
            else base.sortedBy { it.second.name.lowercase() }
            // 收藏优先，其余保持原序（稳定排序）
            2 -> base.sortedByDescending { favorites.contains(it.second.key) }
            else -> base
        }
    }

    /** 进行中的订阅加载任务；新刷新取消旧任务，防止旧结果覆盖新列表 */
    private var loadJob: Job? = null

    /**
     * 刷新订阅：取消上一次未完成的加载，只保留最新一次结果。
     * 订阅增删改/启用开关/扫码/导入/备份恢复后都走这里，频道立即刷新，无需重启。
     */
    fun refresh() {
        loadJob?.cancel()
        loading = true
        status = "正在刷新订阅源…"
        loadJob = scope.launch { loadAll(refreshNetwork = true) }
    }

    /**
     * 解析实际使用的 EPG 地址：手动填写优先；手动为空且自动采用开启时，
     * 用订阅 m3u 头 x-tvg-url/url-tvg（本次解析到的优先，其次上次记住的）。
     */
    private fun resolveEpgUrl(autoCandidate: Pair<String, String>?): String {
        val manual = store.epgUrl.trim()
        if (manual.isNotBlank()) {
            epgUrlInUse = manual
            epgUrlOrigin = "手动填写"
            return manual
        }
        if (store.epgAutoEnabled) {
            val auto = autoCandidate ?: store.epgAutoUrl.trim()
                .takeIf { it.isNotBlank() }?.let { it to store.epgAutoSource }
            if (auto != null) {
                epgUrlInUse = auto.first
                epgUrlOrigin = "自动采用自订阅「${auto.second}」"
                return auto.first
            }
        }
        epgUrlInUse = ""
        epgUrlOrigin = if (store.epgAutoEnabled) "未设置（订阅未带 EPG 地址）" else "未设置（自动采用已关闭）"
        return ""
    }

    /** EPG 缓存先行：先解析本地缓存出节目单，再后台拉新版写回缓存；断网保留缓存。 */
    private var lastEpgUrl: String = ""

    private suspend fun loadEpg(autoCandidate: Pair<String, String>?, refreshNetwork: Boolean) {
        val url = resolveEpgUrl(autoCandidate)
        if (url.isBlank()) {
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
        if (cached != null) {
            runCatching {
                epg = withContext(Dispatchers.Default) { Fetcher.parseEpgText(cached) }
            }
        }
        if (!refreshNetwork) return
        try {
            val text = withContext(Dispatchers.IO) {
                Fetcher.fetchEpgText(url, store.globalUserAgent)
            }
            withContext(Dispatchers.IO) { store.writeEpgCache(url, text) }
            epg = withContext(Dispatchers.Default) { Fetcher.parseEpgText(text) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // EPG 拉取失败不影响播放，继续用缓存
        }
    }

    suspend fun loadAll(refreshNetwork: Boolean) {
        try {
            loadAllInner(refreshNetwork)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 缓存损坏/解析异常等兜底：不崩溃、不让 loading 永久转圈
            status = "订阅加载出错：${e.message ?: e.javaClass.simpleName}，请重试或检查订阅源"
            if (channels.isEmpty()) loadFailed = true
        } finally {
            loading = false
        }
    }

    private suspend fun loadAllInner(refreshNetwork: Boolean) {
        val allSources = store.loadSources()
        val droppedLegacy = store.droppedLegacySources
        val sources = allSources.filter { it.enabled && it.url.isNotBlank() }
        if (sources.isEmpty()) {
            // 无启用源：清掉旧频道/EPG，避免删光订阅后还显示旧列表（播放不中断）
            val wasPlaying = currentChannel?.name
            channels = emptyList()
            epg = null
            currentIndex = -1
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
        var merged: List<Channel> = emptyList()
        var skipped = 0
        var autoEpg: Pair<String, String>? = null
        val errors = mutableListOf<String>()

        // 先用缓存（本地文件源直接读文件）快速出画面；单源缓存损坏只跳过该源
        for (src in sources) {
            runCatching {
                val cached = withContext(Dispatchers.IO) {
                    if (store.isLocalSource(src.url)) store.readLocalSource(src.url)
                    else store.readCache(src.url)
                }
                if (cached != null) {
                    val result = withContext(Dispatchers.Default) {
                        PlaylistParser.parse(cached, src.name)
                    }
                    merged = PlaylistParser.merge(merged + result.channels)
                    skipped += result.skippedScript
                    if (autoEpg == null) {
                        result.epgUrl?.takeIf { it.isNotBlank() }
                            ?.let { autoEpg = it to src.name }
                    }
                }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        }
        if (merged.isNotEmpty()) {
            val playingKeyBeforeCache = currentChannel?.key
            channels = merged
            // 缓存列表赋入后按频道 key 重映射下标，避免 currentIndex 指向错频道
            if (playingKeyBeforeCache != null) {
                val remapped = merged.indexOfFirst { it.key == playingKeyBeforeCache }
                if (remapped >= 0) currentIndex = remapped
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
        loadEpg(autoEpg, refreshNetwork = false)

        if (!refreshNetwork) return

        var fresh: List<Channel> = emptyList()
        var freshSkipped = 0
        var freshAutoEpg: Pair<String, String>? = null
        // 多源并行拉取：串行时后一个源要等前面全部完成（慢源/镜像重试可达数十秒），
        // 期间界面只有缓存里第一个源的频道，看起来像只有第一个源生效。
        val perSourceCounts = mutableListOf<String>()
        val results = coroutineScope {
            sources.map { src ->
                async {
                    try {
                        val text = withContext(Dispatchers.IO) {
                            if (store.isLocalSource(src.url)) {
                                store.readLocalSource(src.url)
                                    ?: throw IllegalStateException("本地文件不存在")
                            } else {
                                Fetcher.fetchText(src.url, store.globalUserAgent).also {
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
                        synchronized(errors) {
                            errors += "${src.name}：${e.message ?: e.javaClass.simpleName}"
                        }
                        null
                    }
                }
            }.awaitAll()
        }
        for ((src, result) in results.filterNotNull()) {
            fresh = PlaylistParser.merge(fresh + result.channels)
            freshSkipped += result.skippedScript
            perSourceCounts += "${src.name} ${result.channels.size} 个"
            if (freshAutoEpg == null) {
                result.epgUrl?.takeIf { it.isNotBlank() }
                    ?.let { freshAutoEpg = it to src.name }
            }
        }
        if (fresh.isNotEmpty()) {
            val playingKey = currentChannel?.key
            val playingName = currentChannel?.name
            channels = fresh
            skipped = freshSkipped
            val decision = RefreshPolicy.decide(
                playingKey, fresh.map { it.key }, player.currentMediaItem != null
            )
            currentIndex = decision.index
            if (decision.autoplay && decision.index >= 0) {
                playChannelAt(decision.index)
            }
            if (decision.playingRemoved) {
                switchNotice =
                    "当前播放的「${playingName ?: "频道"}」已不在新订阅中，继续播放，换台后按新列表"
                noticeEvent++
            }
            status = buildString {
                append("已加载 ${fresh.size} 个频道（${perSourceCounts.joinToString("、")}，同名频道合并为多线路）")
                if (decision.playingRemoved) append("；原播放频道已不在新订阅中，继续播放不中断")
                if (skipped > 0) append("，跳过 $skipped 条脚本频道（javascript://）")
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
            store.epgAutoUrl = candidate.first
            store.epgAutoSource = candidate.second
        } else if (fresh.isNotEmpty()) {
            // 新订阅不带 EPG 地址：清掉旧源记住的自动 EPG，避免节目单还是旧源的
            store.epgAutoUrl = ""
            store.epgAutoSource = ""
        }
        loadEpg(candidate, refreshNetwork = true)
    }
}
