@file:OptIn(
    androidx.compose.ui.ExperimentalComposeUiApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)

package com.ryn.app

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * TV 端 UI（创维 75X12F Pro / 遥控器）v0.5.7
 * 播放操作逻辑（参考国内主流 TV 直播 App 的播放 OSD）：
 *  - 播放中：↓ 呼出底部快捷工具条（节目指南/收藏/回切/刷新/比例/静音/
 *    切线路/设置/更多），在播放画面上直接操作，执行不离开画面；
 *  - 确认键：选台覆盖层（左侧分组|频道两栏 + 右侧画面预览，纯选台无工具行）；
 *  - ←/→ 换台（↑ 也可以上一台），菜单键直达设置，返回逐层关闭。
 * 低频功能（刷新订阅源/音轨字幕/详情/排序/隐藏/收藏移动/返回直播）
 * 收进工具条「更多」，每个功能只保留一个入口。
 */
@Composable
fun TvApp(state: AppState, activity: MainActivity) {
    // 关键覆盖层状态用 rememberSaveable：配置变化/进程恢复后不丢位置
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showPanel by rememberSaveable { mutableStateOf(false) }
    var showToolbar by rememberSaveable { mutableStateOf(false) }
    var showMoreTools by rememberSaveable { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showDetail by rememberSaveable { mutableStateOf(false) }
    var showTracks by rememberSaveable { mutableStateOf(false) }
    var showExit by remember { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    var toastTick by remember { mutableIntStateOf(0) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var aspectMode by remember { mutableIntStateOf(state.store.tvAspectMode) }
    var panelTimeoutSec by remember { mutableIntStateOf(state.store.tvPanelTimeoutSec) }
    // 回切记频道 key 不记下标，刷新重排后按 key 重新找位置
    var previousChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    // 焦点恢复：工具条初始焦点下标（0 指南/7 设置/8 更多）、设置来源
    var toolbarInitialFocusIndex by rememberSaveable { mutableIntStateOf(0) }
    var settingsReturn by rememberSaveable { mutableStateOf("none") }
    var moreRestoreTick by remember { mutableIntStateOf(0) }
    // 回看进度（轮询播放器）与播完提示
    var catchupPosMs by remember { mutableLongStateOf(0L) }
    var catchupDurationMs by remember { mutableLongStateOf(0L) }
    var showCatchupEnded by remember { mutableStateOf(false) }
    var catchupEndedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val emptyStateFocus = remember { FocusRequester() }
    val failureFocus = remember { FocusRequester() }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var panelDialogOpen by remember { mutableStateOf(false) }
    var panelDialogCloseTick by remember { mutableIntStateOf(0) }

    fun touch() { lastInteraction = System.currentTimeMillis() }
    fun showToast(text: String) { toast = text; toastTick++ }
    fun aspectLabel(mode: Int) = when (mode) {
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "铺满"
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "裁剪"
        else -> "适应"
    }
    fun cycleAspect() {
        aspectMode = when (aspectMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        state.store.tvAspectMode = aspectMode
        showToast("画面比例：${aspectLabel(aspectMode)}")
    }
    fun toggleMute() {
        muted = !muted
        state.player.volume = if (muted) 0f else 1f
        showToast(if (muted) "已静音" else "已恢复声音")
    }
    fun recallPrevious() {
        val key = previousChannelKey
        if (key == null) {
            showToast("还没有上一频道")
            return
        }
        val idx = state.channels.indexOfFirst { it.key == key }
        when {
            idx < 0 -> showToast("上一频道已不在当前订阅源中")
            idx == state.currentIndex -> showToast("还没有上一频道")
            else -> state.playChannelAt(idx)
        }
    }
    // source 记录来源（toolbar/empty/none），关闭后焦点恢复到来源处。
    fun requestSettings(source: String = "none") {
        settingsReturn = source
        showPanel = false
        showToolbar = false
        showMoreTools = false
        showSettings = true
    }
    fun openGuide() {
        if (state.epg == null) {
            showToast("暂无节目单数据，无法打开节目指南")
        } else {
            showToolbar = false
            showMoreTools = false
            showGuide = true
        }
    }
    // 覆盖层关闭后若失败卡/无订阅卡在画面上，把焦点还给卡片按钮，
    // 否则遥控器焦点丢失、确认键无处落点
    fun restoreCardFocus() {
        scope.launch {
            delay(100)
            val overlayOpen = showPanel || showToolbar || showSettings || showDetail ||
                showExit || showTracks || showGuide || showCatchupEnded
            if (overlayOpen) return@launch
            when {
                (state.noSources || state.loadFailed) && state.channels.isEmpty() &&
                    !state.loading ->
                    runCatching { emptyStateFocus.requestFocus() }
                state.playError != null ->
                    runCatching { failureFocus.requestFocus() }
            }
        }
    }
    fun closePanel() {
        // 同步复位 panelDialogOpen：只关面板不复位时，媒体键换台会一直被拦
        panelDialogOpen = false
        showPanel = false
        restoreCardFocus()
    }
    fun closeToolbar() { showMoreTools = false; showToolbar = false; restoreCardFocus() }
    // 指南/设置/详情/音轨都从工具条进入：关闭后回到工具条并聚焦入口按钮
    fun closeGuide() {
        showGuide = false
        toolbarInitialFocusIndex = 0
        showToolbar = true
    }
    fun closeSettings() {
        showSettings = false
        when (settingsReturn) {
            "toolbar" -> {
                toolbarInitialFocusIndex = 7
                showToolbar = true
            }
            else -> restoreCardFocus()
        }
        settingsReturn = "none"
    }
    fun closeDetailOrTracks() {
        showDetail = false
        showTracks = false
        toolbarInitialFocusIndex = 8
        showToolbar = true
        showMoreTools = true
    }
    // 回看拖动/快进退：直接 seek 播放器（AppState 无 seek API，player 为公开属性）。
    // 时长未知（HLS 回看窗）时用节目时长兜底钳制；播完后 seek 回去自动续播。
    fun seekCatchupTo(targetMs: Long) {
        val programme = state.catchupProgramme ?: return
        val duration = catchupDurationMs.takeIf { it > 0 }
            ?: (programme.stopMs - programme.startMs)
        val target = targetMs.coerceIn(0L, duration.coerceAtLeast(0L))
        state.player.seekTo(target)
        catchupPosMs = target
        if (state.player.playbackState == Player.STATE_ENDED) {
            catchupEndedKey = null
            state.player.play()
        }
    }
    fun seekCatchupBy(deltaMs: Long) {
        // 快进/快退也是操作：刷新工具条 8 秒计时，不在中途自动关闭
        touch()
        seekCatchupTo(state.player.currentPosition.coerceAtLeast(0L) + deltaMs)
        showToast(
            if (deltaMs < 0) "快退 ${-deltaMs / 1000} 秒" else "快进 ${deltaMs / 1000} 秒"
        )
    }
    fun refreshChannel() {
        if (state.currentIndex >= 0) {
            state.retryCurrent()
            showToast("正在刷新当前频道…")
        }
    }
    val anyOverlay = showPanel || showToolbar || showSettings || showDetail ||
        showExit || showTracks || showGuide || showCatchupEnded

    // 覆盖层状态登记给 MainActivity：媒体键换台前查它（设置/搜索/
    // 选台面板/工具条/弹窗打开时不换台；panelDialogOpen 含面板内搜索弹窗）
    DisposableEffect(showPanel, showToolbar, showSettings, showDetail, showExit,
        showTracks, showGuide, showCatchupEnded,
        panelDialogOpen
    ) {
        activity.overlayOpenProvider = { anyOverlay || panelDialogOpen }
        onDispose { activity.overlayOpenProvider = null }
    }

    // 设置页返回分层：子弹窗（设置内 Dialog/内联确认）的 BackHandler
    // 比本页的后注册、先触发；无子弹窗时才由本页关设置页。
    // keyHandler 里返回键不再直接关设置（见下），否则子弹窗永远抢不到返回键。
    BackHandler(enabled = showSettings) { closeSettings() }

    // 静音状态恢复（rememberSaveable）后同步到播放器音量
    LaunchedEffect(Unit) {
        if (muted) state.player.volume = 0f
    }
    // 记录上一频道（回切用，按 key 记录）
    LaunchedEffect(state.currentChannel?.key) {
        val curKey = state.currentChannel?.key
        if (curKey != null && curKey != lastChannelKey) {
            if (lastChannelKey != null) previousChannelKey = lastChannelKey
            lastChannelKey = curKey
        }
    }
    // 无订阅/加载失败卡出现时初始聚焦其按钮，遥控器确认键可直接操作
    val showEmptyCard = (state.noSources || state.loadFailed) &&
        state.channels.isEmpty() && !state.loading && !showSettings
    LaunchedEffect(showEmptyCard) {
        if (showEmptyCard) {
            delay(80)
            runCatching { emptyStateFocus.requestFocus() }
        }
    }
    // 播放失败卡出现（且无覆盖层遮挡）时初始聚焦「选台」：确认键直接打开
    // 选台页，不再只能重试同一条死线路
    LaunchedEffect(state.playError, anyOverlay) {
        if (state.playError != null && !anyOverlay) {
            delay(80)
            runCatching { failureFocus.requestFocus() }
        }
    }
    // Toast 自动消失
    LaunchedEffect(toastTick) {
        if (toast != null) {
            delay(2200)
            toast = null
        }
    }
    // 自动切换线路提示
    LaunchedEffect(state.noticeEvent) {
        if (state.noticeEvent > 0) state.switchNotice?.let { showToast(it) }
    }
    // 换台/切线路 -> 显示信息条，4.5 秒后自动消失
    LaunchedEffect(state.playEvent) {
        if (state.playEvent > 0 && !anyOverlay) {
            showInfo = true
            delay(4500)
            showInfo = false
        }
    }
    // 回看进度轮询：更新进度条位置；播完（STATE_ENDED 且仍在回看）弹提示，
    // 同一节目只弹一次，seek 回去或换节目后才可再弹
    LaunchedEffect(state.isCatchup, state.catchupProgramme?.startMs, state.currentChannel?.key) {
        if (!state.isCatchup) {
            catchupPosMs = 0L
            catchupDurationMs = 0L
            showCatchupEnded = false
            return@LaunchedEffect
        }
        val programme = state.catchupProgramme ?: return@LaunchedEffect
        val endedKey = "${state.currentChannel?.key}#${programme.startMs}"
        while (state.isCatchup) {
            catchupPosMs = state.player.currentPosition.coerceAtLeast(0L)
            val playerDuration = state.player.duration
            catchupDurationMs = if (playerDuration > 0) playerDuration
            else (programme.stopMs - programme.startMs).coerceAtLeast(0L)
            if (state.player.playbackState == Player.STATE_ENDED) {
                if (catchupEndedKey != endedKey) {
                    catchupEndedKey = endedKey
                    showCatchupEnded = true
                    showToast("回看已播完")
                }
            } else if (catchupEndedKey == endedKey) {
                catchupEndedKey = null
            }
            delay(500)
        }
    }
    // 面板无操作自动关闭（时长可在设置里调，0 = 不自动关闭；
    // 节目指南或搜索弹窗打开/有搜索词时暂停，搜索中不被自动关掉）
    // 超时关闭也走 closePanel()：有关闭后焦点恢复（失败卡/无订阅卡），
    // 不直接改 showPanel，否则遥控器焦点丢在半空
    LaunchedEffect(showPanel, lastInteraction, panelTimeoutSec, showGuide, panelDialogOpen) {
        if (showPanel && !showGuide && !panelDialogOpen && panelTimeoutSec > 0) {
            delay(panelTimeoutSec * 1000L)
            if (System.currentTimeMillis() - lastInteraction >= panelTimeoutSec * 1000L) {
                closePanel()
            }
        }
    }
    // 播放工具条 8 秒无操作自动关闭（「更多」弹窗打开时不关），
    // 同样走 closeToolbar() 恢复焦点，不直接改 showToolbar
    LaunchedEffect(showToolbar, lastInteraction, showMoreTools) {
        if (showToolbar && !showMoreTools) {
            delay(8000)
            if (System.currentTimeMillis() - lastInteraction >= 8000) {
                closeToolbar()
            }
        }
    }
    // 从设置返回后同步偏好（比例/面板超时可能在设置里改过）
    LaunchedEffect(showSettings) {
        if (!showSettings) {
            aspectMode = state.store.tvAspectMode
            panelTimeoutSec = state.store.tvPanelTimeoutSec
        }
    }

    DisposableEffect(Unit) {
        activity.keyHandler = handler@{ event ->
            touch()
            // 注意：媒体键到不了这里——MainActivity.dispatchKeyEvent 先调
            // handleMediaKey 才调 keyHandler；覆盖层打开时换台/快进快退键
            // 已在 MainActivity.handleMediaKey 里放行给焦点系统（见该函数
            // 开头的 overlayOpenProvider 判断），下面只是兜底。
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
                KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_RECORD ->
                    return@handler false
            }
            if (showCatchupEnded) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    showCatchupEnded = false
                    restoreCardFocus()
                    return@handler true
                }
                return@handler false
            }
            if (showGuide) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    closeGuide()
                    return@handler true
                }
                return@handler false
            }
            if (showSettings) {
                // 返回键不直接关设置页：放行给返回键分发链，设置内子弹窗
                // （Dialog 自带窗口/内联弹窗的 BackHandler）先关自己，
                // 无子弹窗时 TvApp 的 BackHandler 再关设置页。
                // 菜单键不是弹窗关闭键，仍直接关设置。
                if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                    closeSettings()
                    return@handler true
                }
                return@handler false
            }
            // 详情/退出/音轨弹窗打开时只处理返回，其余交给焦点系统选按钮。
            if (showExit || showDetail || showTracks) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    when {
                        showExit -> { showExit = false; restoreCardFocus() }
                        else -> closeDetailOrTracks()
                    }
                    return@handler true
                }
                return@handler false
            }
            // 播放工具条打开时：←→ 移焦点、确认执行（焦点系统处理），
            // ↑/↓ 关闭工具条回全屏（回看时放行，焦点进进度条行），
            // 返回先关「更多」弹窗（焦点回「更多」按钮）再关工具条。
            if (showToolbar) {
                return@handler when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        if (showMoreTools) {
                            showMoreTools = false
                            moreRestoreTick++
                        } else {
                            closeToolbar()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (showMoreTools || state.isCatchup) false
                        else { closeToolbar(); true }
                    }
                    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                        if (showMoreTools) false
                        else { requestSettings("toolbar"); true }
                    }
                    else -> false
                }
            }
            // 失败卡显示时：↑/↓ 直接换台（卡上按钮的上下是 Cancel，方向键
            // 交给焦点系统会换不了台、只能干看着失败卡，真机反馈的根因），
            // ←/→ 交给焦点系统在卡上按钮间移动（选台/重试/切换线路），
            // 确认键执行聚焦的按钮（初始聚焦「选台」，确认键直接打开选台页，
            // 不再只能重试同一条死线路）。无订阅卡仍全部放行焦点系统。
            // 注意：这里按当前状态现算，不用组合期的 val 快照（闭包会捕获旧值）。
            val emptyCardVisible = (state.noSources || state.loadFailed) &&
                state.channels.isEmpty() && !state.loading && !showSettings
            val failureCardVisible = state.playError != null && !showPanel &&
                !showToolbar && !showSettings && !showDetail && !showExit &&
                !showTracks && !showGuide && !showCatchupEnded
            if (failureCardVisible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        state.stepChannel(-1); return@handler true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        state.stepChannel(1); return@handler true
                    }
                    // ←/→ 不劫持：放行给焦点系统在卡上按钮间移动
                    // （选台/重试/切换线路）；频道键在失败卡下也直接换台
                    // （旧版靠落到通用分支才生效，与面板/工具条状态耦合；
                    // 这里显式处理，失败态换台不依赖后面的通用分支）。
                    // 媒体键上下台走 MainActivity.handleMediaKey → stepChannel，
                    // 同样不被 playError 拦截。
                    KeyEvent.KEYCODE_CHANNEL_UP -> {
                        state.stepChannel(1); return@handler true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        state.stepChannel(-1); return@handler true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> return@handler false
                }
            }
            if (emptyCardVisible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> return@handler false
                }
            }
            when (event.keyCode) {
                // 菜单键直达设置（工具条里也有「设置」按钮，菜单键只是便利入口）
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> {
                    requestSettings(
                        if (emptyCardVisible) "empty" else "none"
                    ); true
                }
                // 播放中 ↓ 呼出快捷工具条；选台面板打开时交给焦点系统
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (showPanel) false
                    else {
                        toolbarInitialFocusIndex = 0
                        showToolbar = true; showInfo = false; true
                    }
                }
                // ↑ 上一台；←/→ 直播换台、回看快退/快进 30 秒
                // （面板打开时交给焦点系统移动；频道键始终换台）
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (showPanel) false else { state.stepChannel(-1); true }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    when {
                        showPanel -> false
                        state.isCatchup -> { seekCatchupBy(-30_000L); true }
                        else -> { state.stepChannel(-1); true }
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    when {
                        showPanel -> false
                        state.isCatchup -> { seekCatchupBy(30_000L); true }
                        else -> { state.stepChannel(1); true }
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    if (showPanel) false else { state.stepChannel(1); true }
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    if (showPanel) false else { state.stepChannel(-1); true }
                }
                // 确认键打开选台覆盖层（纯选台）
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!showPanel) { showPanel = true; showInfo = false; true } else false
                }
                KeyEvent.KEYCODE_BACK -> {
                    when {
                        showPanel && panelDialogOpen -> { panelDialogCloseTick++; true }
                        showPanel -> { closePanel(); true }
                        showInfo -> { showInfo = false; true }
                        else -> { showExit = true; true }
                    }
                }
                else -> false
            }
        }
        onDispose { activity.keyHandler = null }
    }

    Box(Modifier.fillMaxSize().background(Yt.Bg)) {
        PlayerSurface(state.player, Modifier.fillMaxSize(), resizeMode = aspectMode)

        // 底部渐变（信息条/面板唤出时）
        AnimatedVisibility(
            visible = showInfo || showPanel || showToolbar,
            enter = fadeIn(), exit = fadeOut()
        ) {
            Box(Modifier.fillMaxSize().background(Yt.ScrimGradient))
        }

        // 右上状态簇（v1.0.6 方案 B，照抄 OwnTV 的状态区）：LIVE 角标 + 分辨率 +
        // 日期星期时间；回看时不显示 LIVE，照抄 OwnTV 只在直播态亮角标的做法
        AnimatedVisibility(
            visible = showInfo || showPanel || showToolbar,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopEnd)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 48.dp, vertical = 30.dp)
            ) {
                if (state.isPlaying && !state.isCatchup) {
                    Box(
                        Modifier.clip(RoundedCornerShape(6.dp))
                            .background(Yt.Live.copy(alpha = 0.92f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            "LIVE", color = Yt.OnAccent,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    }
                }
                state.videoInfo?.let {
                    Text(
                        it, color = Yt.TextMain, fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(
                            shadow = Shadow(
                                color = Color(0x99000000),
                                offset = Offset(0f, 2f), blurRadius = 6f
                            )
                        )
                    )
                }
                // 右上角日期星期时间（2026-12-18）：底色改透明，只留文字阴影保可读
                Text(
                    rememberClockText(),
                    color = Yt.TextMain, fontSize = 27.sp, fontWeight = FontWeight.SemiBold,
                    style = TextStyle(
                        shadow = Shadow(
                            color = Color(0x99000000),
                            offset = Offset(0f, 2f), blurRadius = 6f
                        )
                    )
                )
            }
        }

        // 操作提示 Toast（顶部居中）
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Text(
                toast ?: "",
                color = Yt.TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 32.dp)
                    .clip(RoundedCornerShape(12.dp)).background(Yt.OverlayCard)
                    .border(1.dp, Yt.Accent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }

        // 加载中
        if (state.loading && state.channels.isEmpty()) {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Ryn Player", color = Yt.TextMain, fontSize = 46.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("精简 · 安全 · 直播", color = Yt.Accent, fontSize = 17.sp)
                Spacer(Modifier.height(24.dp))
                CircularProgressIndicator(color = Yt.Accent, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(14.dp))
                Text(state.status, color = Yt.TextSub, fontSize = 17.sp)
            }
        }

        // 无订阅源引导 / 订阅加载失败（内联卡片：按钮可挂初始焦点请求器）
        if (showEmptyCard) {
            Column(
                Modifier.align(Alignment.Center).width(480.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                    .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Icon(
                    if (state.noSources) YtIcons.Layers else Icons.Filled.Warning,
                    contentDescription = null, tint = Yt.Accent,
                    modifier = Modifier.size(40.dp)
                )
                Text(
                    if (state.noSources) "还没有订阅源" else "订阅源加载失败",
                    color = Yt.TextMain, fontSize = 21.sp, fontWeight = FontWeight.Bold
                )
                Text(
                    if (state.noSources)
                        "本应用不提供内容。请点下方按钮进入设置「订阅源」，添加自己的 M3U/TXT 地址，" +
                            "例如 https://example.com/iptv.m3u，保存后即可观看。"
                    else state.status + "\n方向键移动、确认键重试；也可按菜单键进「设置」修改订阅地址。",
                    color = Yt.TextSub, fontSize = 16.sp
                )
                Spacer(Modifier.height(4.dp))
                YtPrimaryButton(
                    onClick = { if (state.noSources) requestSettings("empty") else state.refresh() },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.focusRequester(emptyStateFocus)
                        .focusProperties {
                            // 单按钮卡：四向不逃逸到画面其他可聚焦项
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            up = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                        }
                ) {
                    Text(
                        if (state.noSources) "去添加订阅源" else "重试",
                        fontSize = 17.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // 缓冲指示（带频道名，不是黑屏无字）
        if (state.buffering && state.channels.isNotEmpty() && state.playError == null) {
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                    .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                    .padding(horizontal = 28.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = Yt.Accent, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    "正在加载 ${state.currentChannel?.name ?: ""} · 线路 ${state.currentLine + 1}",
                    color = Yt.TextMain, fontSize = 17.sp
                )
            }
        }

        // 播放失败卡片
        state.playError?.let { err ->
            if (!anyOverlay) {
                Column(
                    Modifier.align(Alignment.Center).width(460.dp)
                        .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                        .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Filled.Warning, contentDescription = null,
                        tint = Yt.Warning, modifier = Modifier.size(40.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "${state.currentChannel?.name ?: "当前频道"} $err",
                        color = Yt.TextMain, fontSize = 21.sp, fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "↑/↓ 换台，←/→ 选下方按钮（选台/重试/切换线路），确认键执行；频道键换台、菜单键进设置。",
                        color = Yt.TextSub, fontSize = 15.sp
                    )
                    Spacer(Modifier.height(18.dp))
                    val hasMultiLines = (state.currentChannel?.lines?.size ?: 0) > 1
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        // 「选台」放首位并初始聚焦：失败卡上确认键直接打开选台页
                        // （与播放中按确认键选台一致），不再只能重试同一条死线路；
                        // ←/→ 在三个按钮间移动，↑/↓ 与频道键照常换台
                        YtPrimaryButton(
                            onClick = { showPanel = true; showInfo = false },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.focusRequester(failureFocus)
                                .focusProperties {
                                    left = FocusRequester.Cancel
                                    up = FocusRequester.Cancel
                                    down = FocusRequester.Cancel
                                }
                        ) {
                            Text("选台", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        YtSecondaryButton(
                            onClick = { state.retryCurrent() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.focusProperties {
                                up = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                                if (!hasMultiLines) right = FocusRequester.Cancel
                            }
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("重试本线路", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        }
                        if (hasMultiLines) {
                            YtSecondaryButton(
                                onClick = { state.nextLine() },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.focusProperties {
                                    right = FocusRequester.Cancel
                                    up = FocusRequester.Cancel
                                    down = FocusRequester.Cancel
                                }
                            ) {
                                Text("切换线路", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // 换台信息卡（左下）
        val ch = state.currentChannel
        AnimatedVisibility(
            visible = showInfo && ch != null && !anyOverlay,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 },
            modifier = Modifier.align(Alignment.BottomStart)
        ) {
            if (ch != null) TvInfoCard(state, ch, muted, aspectLabel(aspectMode), catchupPosMs, catchupDurationMs)
        }

        // 播放页选台覆盖层（左侧两栏 + 右侧画面预览）
        AnimatedVisibility(
            visible = showPanel && !showSettings,
            enter = fadeIn() + slideInHorizontally { -it / 3 },
            exit = fadeOut() + slideOutHorizontally { -it / 3 }
        ) {
            TvChannelPanel(
                state = state,
                onInteraction = { touch() },
                onPlay = { idx ->
                    panelDialogOpen = false
                    showPanel = false
                    state.playChannelAt(idx)
                },
                onClose = { closePanel() },
                onToast = { showToast(it) },
                dialogCloseTick = panelDialogCloseTick,
                onDialogOpenChange = { panelDialogOpen = it }
            )
        }

        // 播放快捷工具条（↓ 呼出，底部 OSD，执行不离开播放画面）
        AnimatedVisibility(
            visible = showToolbar && !showSettings && !showGuide,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            TvPlaybackToolbar(
                state = state,
                initialFocusIndex = toolbarInitialFocusIndex,
                moreRestoreTick = moreRestoreTick,
                catchupPosMs = catchupPosMs,
                catchupDurationMs = catchupDurationMs,
                onSeekCatchupBy = { seekCatchupBy(it) },
                onSeekCatchupFraction = { fraction ->
                    val duration = catchupDurationMs.takeIf { it > 0 }
                        ?: ((state.catchupProgramme?.stopMs ?: 0L) -
                            (state.catchupProgramme?.startMs ?: 0L))
                    if (duration > 0) seekCatchupTo((duration * fraction).toLong())
                },
                muted = muted,
                aspectLabel = aspectLabel(aspectMode),
                prevName = state.channels.firstOrNull { it.key == previousChannelKey }?.name,
                showMore = showMoreTools,
                onMoreChange = { showMoreTools = it },
                onMoreActionClosed = { moreRestoreTick++ },
                onInteraction = { touch() },
                onGuide = { openGuide() },
                onRecall = {
                    recallPrevious()
                    closeToolbar()
                },
                onRefreshChannel = { refreshChannel() },
                onRefreshSources = {
                    closeToolbar()
                    state.refresh(); showToast("正在刷新订阅源…")
                },
                onCycleAspect = { cycleAspect() },
                onToggleMute = { toggleMute() },
                onNextLine = {
                    val lines = state.currentChannel?.lines?.size ?: 0
                    if (lines <= 1) {
                        showToast("当前频道只有一条线路")
                    } else {
                        state.nextLine()
                        showToast("已切换到线路 ${state.currentLine + 1}/$lines")
                    }
                },
                onDetail = { showMoreTools = false; showToolbar = false; showDetail = true },
                onTracks = { showMoreTools = false; showToolbar = false; showTracks = true },
                onSettings = { requestSettings("toolbar") },
                onToast = { showToast(it) }
            )
        }

        // 音轨/字幕选择（工具条「更多」进入）
        if (showTracks) {
            TvTrackDialog(state) { closeDetailOrTracks() }
        }

        // 频道详情（工具条「更多」进入）
        if (showDetail && ch != null) {
            TvChannelDetail(state, ch, muted, aspectLabel(aspectMode)) { closeDetailOrTracks() }
        }

        // 退出确认
        if (showExit) {
            TvExitDialog(
                onExit = { activity.finish() },
                onCancel = { showExit = false; restoreCardFocus() }
            )
        }

        if (showSettings) {
            // 设置页本体在 SettingsUi.kt（不在 TvUi 内）：分类切换滚动重置需改那边
            TvSettings(
                state = state,
                onSaveRefresh = { closeSettings(); state.refresh() },
                onBack = { closeSettings() }
            )
        }

        // 全屏节目指南网格（工具条进入，返回回播放画面）
        if (showGuide) {
            TvEpgGuide(
                state = state,
                onClose = { closeGuide() },
                onToast = { showToast(it) },
                onPlayed = { showGuide = false; showPanel = false; showToolbar = false }
            )
        }

        // 回看播完提示：返回直播 / 重新播放 / 关闭，初始焦点「返回直播」
        if (showCatchupEnded) {
            TvCatchupEndedDialog(
                programmeTitle = state.catchupProgramme?.title ?: "",
                onBackToLive = {
                    showCatchupEnded = false
                    state.backToLive()
                    showToast("已返回直播")
                },
                onReplay = {
                    showCatchupEnded = false
                    catchupEndedKey = null
                    seekCatchupTo(0L)
                    state.player.play()
                },
                onClose = { showCatchupEnded = false; restoreCardFocus() }
            )
        }

    }
}

/** 回看时长格式化：m:ss / h:mm:ss */
private fun fmtDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val sec = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec)
    else "%d:%02d".format(m, sec)
}

/**
 * 回看进度条：interactive 时可聚焦，←→ 快退/快进 30 秒、确认播放/暂停，
 * 鼠标/触摸可点按与横向拖动定位；非 interactive 只读展示（信息卡用）。
 */
@Composable
private fun TvCatchupProgressBar(
    posMs: Long,
    durationMs: Long,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    onSeekFraction: (Float) -> Unit,
    onSeekBy: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    // 进度条上的任何操作都刷新工具条 8 秒计时（否则连续快进中途被关）
    onInteraction: () -> Unit = {}
) {
    var focused by remember { mutableStateOf(false) }
    val fraction = if (durationMs > 0) {
        (posMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    BoxWithConstraints(
        modifier
            .height(if (interactive) 40.dp else 14.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (interactive && focused) Yt.BtnBg else Color.Transparent)
            .border(
                if (interactive && focused) 2.dp else 0.dp,
                if (interactive && focused) Yt.Cream else Color.Transparent,
                RoundedCornerShape(10.dp)
            )
            .then(
                if (interactive) {
                    Modifier
                        .onFocusChanged { focused = it.isFocused }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) {
                                false
                            } else {
                                when (event.nativeKeyEvent.keyCode) {
                                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                                        onInteraction()
                                        onSeekBy(-30_000L); true
                                    }
                                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                        onInteraction()
                                        onSeekBy(30_000L); true
                                    }
                                    KeyEvent.KEYCODE_DPAD_CENTER,
                                    KeyEvent.KEYCODE_ENTER,
                                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                        onInteraction()
                                        onTogglePlay(); true
                                    }
                                    else -> false
                                }
                            }
                        }
                        .focusable()
                        .pointerInput(durationMs) {
                            detectTapGestures { offset ->
                                if (size.width > 0) {
                                    onInteraction()
                                    onSeekFraction(
                                        (offset.x / size.width).coerceIn(0f, 1f)
                                    )
                                }
                            }
                        }
                        .pointerInput(durationMs) {
                            detectHorizontalDragGestures { change, _ ->
                                if (size.width > 0) {
                                    onInteraction()
                                    onSeekFraction(
                                        (change.position.x / size.width)
                                            .coerceIn(0f, 1f)
                                    )
                                }
                                change.consume()
                            }
                        }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val trackWidth = maxWidth
        Box(
            Modifier.fillMaxWidth().height(8.dp)
                .clip(RoundedCornerShape(4.dp)).background(Yt.Outline)
        )
        Box(
            Modifier.width(trackWidth * fraction).height(8.dp)
                .clip(RoundedCornerShape(4.dp)).background(Yt.Accent)
        )
        if (interactive) {
            Box(
                Modifier.offset(x = (trackWidth * fraction - 9.dp).coerceAtLeast(0.dp))
                    .size(18.dp).clip(RoundedCornerShape(9.dp))
                    .background(if (focused) Yt.Selected else Yt.Accent)
                    .border(2.dp, Yt.Cream, RoundedCornerShape(9.dp))
            )
        }
    }
}

/** 回看播完提示弹窗：初始焦点「返回直播」，返回键关闭 */
@Composable
private fun TvCatchupEndedDialog(
    programmeTitle: String,
    onBackToLive: () -> Unit,
    onReplay: () -> Unit,
    onClose: () -> Unit
) {
    val liveFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { liveFocus.requestFocus() }
    }
    Box(
        Modifier.fillMaxSize().background(Yt.OverlayScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(440.dp)
                .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text("回看已播完", color = Yt.TextMain, fontSize = 20.sp,
                fontWeight = FontWeight.Bold)
            if (programmeTitle.isNotBlank()) {
                Text(
                    programmeTitle, color = Yt.TextSub, fontSize = 15.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                YtPrimaryButton(
                    onClick = onBackToLive,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.focusRequester(liveFocus)
                ) { Text("返回直播", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                YtSecondaryButton(onClick = onReplay, shape = RoundedCornerShape(12.dp)) {
                    Text("重新播放", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
                YtSecondaryButton(onClick = onClose, shape = RoundedCornerShape(12.dp)) {
                    Text("关闭", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun TvInfoCard(
    state: AppState,
    channel: Channel,
    muted: Boolean,
    aspectLabel: String,
    catchupPosMs: Long = 0L,
    catchupDurationMs: Long = 0L
) {
    // 左下换台信息卡（2026-12-18 缩小变浅）：宽 640→480dp，Panel 实色底改
    // 40% 黑纱 OverlayCard，字号/图标同步缩约 25%，少遮画面主体
    Row(
        Modifier.padding(start = 24.dp, bottom = 20.dp).width(480.dp)
            .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
            .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                "${state.currentIndex + 1}",
                color = Yt.Accent, fontSize = 34.sp, fontWeight = FontWeight.Bold
            )
            Text(channel.group, color = Yt.TextSub, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(18.dp))
        ChannelLogo(channel, 48.dp)
        Spacer(Modifier.width(18.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 换台信息卡频道名同步改两行换行，不用跑马灯（同选台页修复）
                Text(
                    channel.name, color = Yt.TextMain, fontSize = 20.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (state.isFavorite(channel)) {
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Filled.Star, contentDescription = "已收藏",
                        tint = Yt.Warning, modifier = Modifier.size(18.dp))
                }
            }
            if (state.isCatchup) {
                Text(
                    "回看：${state.catchupProgramme?.title ?: ""}",
                    color = Yt.Accent, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                // 回看进度（只读展示；拖动在 ↓ 工具条的进度条上）
                TvCatchupProgressBar(
                    posMs = catchupPosMs, durationMs = catchupDurationMs,
                    interactive = false, onSeekFraction = {}, onSeekBy = {},
                    onTogglePlay = {}
                )
                Text(
                    "${fmtDurationMs(catchupPosMs)} / ${fmtDurationMs(catchupDurationMs)}" +
                        " · ←→ 快退/快进 30 秒 · ↓ 工具条可拖动/返回直播",
                    color = Yt.TextSub, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            } else {
                NowNextText(state.epg, channel, nowSize = 15, nextSize = 13)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(Yt.Accent.copy(alpha = 0.16f))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    "线路 ${state.currentLine + 1}/${channel.lines.size}",
                    color = Yt.Accent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold
                )
            }
            state.videoInfo?.let {
                Text(it, color = Yt.TextSub, fontSize = 14.sp)
            }
            Text(
                "比例 $aspectLabel" + if (muted) " · 已静音" else "",
                color = if (muted) Yt.Warning else Yt.TextSub, fontSize = 14.sp
            )
            Text(
                if (state.isCatchup) "↓ 工具 · 确认选台 · ←→ 快退/快进"
                else "↓ 工具 · 确认选台 · ←→ 换台",
                color = Yt.TextSub, fontSize = 13.sp
            )
        }
    }
}

/** 频道详情：分辨率/码率/线路/节目 */
@Composable
private fun TvChannelDetail(
    state: AppState,
    channel: Channel,
    muted: Boolean,
    aspectLabel: String,
    onClose: () -> Unit
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { closeFocus.requestFocus() } }
    val (now, next) = remember(channel.key, state.epg) {
        state.epg?.nowNext(channel) ?: (null to null)
    }
    Box(
        Modifier.fillMaxSize().background(Yt.OverlayScrim)
            .clickable { onClose() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(480.dp)
                .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                .clickable { }
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(channel, 40.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "${state.currentIndex + 1} · ${channel.name}",
                        color = Yt.TextMain, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(channel.group, color = Yt.TextSub, fontSize = 15.sp)
                }
                if (state.isFavorite(channel)) {
                    Icon(Icons.Filled.Star, contentDescription = "已收藏",
                        tint = Yt.Warning, modifier = Modifier.size(34.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Yt.Outline))
            DetailRow("当前节目", now?.let {
                "${fmtTime(it.startMs)}–${fmtTime(it.stopMs)}  ${it.title}"
            } ?: "暂无节目单信息")
            if (now != null) ProgrammeProgress(now, Modifier.fillMaxWidth(), height = 6.dp)
            DetailRow("下一节目", next?.let {
                "${fmtTime(it.startMs)}  ${it.title}"
            } ?: "—")
            DetailRow("画面", (state.videoInfo ?: "等待视频信息") + " · 比例 $aspectLabel")
            DetailRow(
                "线路",
                "第 ${state.currentLine + 1} / ${channel.lines.size} 条" +
                    channel.lines.getOrNull(state.currentLine)
                        ?.let { resolutionLabel(it.resolution) }
                        ?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() +
                    if (channel.lines.size > 1) "（按 ↓ 工具条点「切线路」）" else ""
            )
            DetailRow("声音", if (muted) "已静音（按 ↓ 工具条点「取消静音」可恢复）" else "正常")
            Spacer(Modifier.height(6.dp))
            YtPrimaryButton(
                onClick = onClose,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.focusRequester(closeFocus)
                    .focusProperties {
                        // 详情是 Box 覆盖层不是 Dialog：外层遮罩与内层卡片
                        // 都是可聚焦的空点击节点，不拦会逃到上面（落卡片上
                        // 按确认无反应，落遮罩上按确认直接关闭）；与退出
                        // 弹窗同款做法，四向拦住
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        up = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                    }
            ) { Text("关闭（返回键）", fontSize = 16.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Yt.TextSub, fontSize = 16.sp, modifier = Modifier.width(120.dp))
        Text(value, color = Yt.TextMain, fontSize = 17.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** 音轨/字幕选择弹窗：方向键移动、确认选择、返回关闭，选择按频道记住。
 * 轨道可能很多，列表用 LazyColumn 只组合可见项。 */
@Composable
private fun TvTrackDialog(state: AppState, onClose: () -> Unit) {
    // 初始焦点：第一个音轨选项；无音轨则字幕首项，再无则关闭按钮
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { initialFocus.requestFocus() }
    }
    val hasAudio = state.audioTracks.isNotEmpty()
    val hasSubtitles = state.subtitleTracks.isNotEmpty()
    Box(
        Modifier.fillMaxSize().background(Yt.OverlayScrim),
        contentAlignment = Alignment.Center
    ) {
        LazyColumn(
            Modifier.width(440.dp)
                // 轨道多时限高滚动，弹窗不超出电视画面、末项可达
                .heightIn(max = 400.dp)
                .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("音轨 / 字幕", color = Yt.TextMain, fontSize = 24.sp,
                        fontWeight = FontWeight.Bold)
                    Text("方向键移动、确认选择、返回关闭；选择会按频道记住。",
                        color = Yt.TextSub, fontSize = 18.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("音轨", color = Yt.Accent, fontSize = 22.sp,
                        fontWeight = FontWeight.Bold)
                    if (state.audioTracks.isEmpty()) {
                        Text("当前频道没有可选音轨（或还没加载出来）。",
                            color = Yt.TextSub, fontSize = 19.sp)
                    }
                }
            }
            itemsIndexed(
                state.audioTracks,
                key = { _, opt -> "audio-" + opt.id }
            ) { idx, opt ->
                TvTrackOption(
                    opt.label, opt.selected,
                    modifier = if (idx == 0) {
                        Modifier.focusRequester(initialFocus)
                    } else {
                        Modifier
                    },
                    cancelUp = idx == 0
                ) {
                    state.selectTrack(isAudio = true, option = opt)
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Spacer(Modifier.height(6.dp))
                    Text("字幕", color = Yt.Accent, fontSize = 22.sp,
                        fontWeight = FontWeight.Bold)
                    if (state.subtitleTracks.isEmpty()) {
                        Text("当前频道没有字幕轨。", color = Yt.TextSub, fontSize = 19.sp)
                    }
                }
            }
            if (hasSubtitles) {
                item {
                    TvTrackOption(
                        "关闭字幕", state.subtitlesOff,
                        modifier = if (!hasAudio) {
                            Modifier.focusRequester(initialFocus)
                        } else {
                            Modifier
                        },
                        cancelUp = !hasAudio
                    ) {
                        state.selectTrack(isAudio = false, option = null)
                    }
                }
                itemsIndexed(
                    state.subtitleTracks,
                    key = { _, opt -> "subtitle-" + opt.id }
                ) { _, opt ->
                    TvTrackOption(opt.label, opt.selected && !state.subtitlesOff) {
                        state.selectTrack(isAudio = false, option = opt)
                    }
                }
            }
            item {
                Column {
                    Spacer(Modifier.height(8.dp))
                    YtSecondaryButton(
                        onClick = onClose,
                        shape = RoundedCornerShape(12.dp),
                        modifier = (if (!hasAudio && !hasSubtitles) {
                            Modifier.focusRequester(initialFocus)
                        } else {
                            Modifier
                        }).focusProperties {
                            // 关闭在最底部：左/右/下不逃逸，上回选项列
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                            if (!hasAudio && !hasSubtitles) up = FocusRequester.Cancel
                        }
                    ) {
                        Text("关闭", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun TvTrackOption(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    cancelUp: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth()
            .focusProperties {
                // 单列选项：左/右不逃逸到弹窗外，首项上键留在原地
                left = FocusRequester.Cancel
                right = FocusRequester.Cancel
                if (cancelUp) up = FocusRequester.Cancel
            }
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused || selected) Yt.Selected else Yt.BtnBg)
            .border(
                if (focused) 2.dp else if (selected) 2.dp else 1.dp,
                if (focused || selected) Yt.Cream else Yt.BtnBorder,
                RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = if (focused || selected) Yt.OnSelected else Yt.BtnText,
            fontSize = 21.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(Icons.Filled.Star, contentDescription = "当前",
                tint = Yt.OnSelected, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun TvExitDialog(onExit: () -> Unit, onCancel: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { cancelFocus.requestFocus() } }
    Box(
        Modifier.fillMaxSize().background(Yt.OverlayScrim),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.width(380.dp)
                .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            Text("退出 Ryn Player？", color = Yt.TextMain, fontSize = 20.sp,
                fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                YtPrimaryButton(
                    onClick = onCancel,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.focusRequester(cancelFocus)
                        .focusProperties {
                            // 弹窗不是 Dialog、只是 Box 覆盖层：背后无订阅卡的
                            // 按钮仍在组合里可聚焦，左/上/下不拦会逃到背后
                            // （无订阅时按 ← 确认会打开设置，退出弹窗还开着）；
                            // 右留给「退出」按钮
                            left = FocusRequester.Cancel
                            up = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                        }
                ) { Text("继续观看", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                YtSecondaryButton(
                    onClick = onExit,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.focusProperties {
                        // 右/上/下不逃逸到背后，左回「继续观看」
                        right = FocusRequester.Cancel
                        up = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                    }
                ) {
                    Text("退出", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/**
 * 播放快捷工具条（v0.5.7）：播放中按 ↓ 呼出的底部 OSD，参考国内主流
 * TV 直播 App。节目指南/收藏/回切/刷新/比例/静音/切线路/设置/更多
 * 一排等宽按钮完整显示；←→ 移焦点、确认执行、返回或 8 秒无操作关闭。
 * 比例/静音/收藏/刷新/切线路即时生效不离开画面；节目指南/设置全屏页
 * 从这里进入、返回回播放画面；低频功能收进「更多」网格（作用于当前频道）。
 */
@Composable
private fun TvPlaybackToolbar(
    state: AppState,
    initialFocusIndex: Int = 0,
    moreRestoreTick: Int = 0,
    catchupPosMs: Long = 0L,
    catchupDurationMs: Long = 0L,
    onSeekCatchupBy: (Long) -> Unit = {},
    onSeekCatchupFraction: (Float) -> Unit = {},
    muted: Boolean,
    aspectLabel: String,
    prevName: String?,
    showMore: Boolean,
    onMoreChange: (Boolean) -> Unit,
    // 「更多」里有关闭弹窗但留在工具条的操作（删除当前频道/返回直播）：
    // 只关弹窗不恢复焦点，焦点会停在已销毁的弹窗条目上；调用方用它
    // 把焦点还给工具条「更多」按钮（与返回键关弹窗走同一条恢复路径）
    onMoreActionClosed: () -> Unit = {},
    onInteraction: () -> Unit,
    onGuide: () -> Unit,
    onRecall: () -> Unit,
    onRefreshChannel: () -> Unit,
    onRefreshSources: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleMute: () -> Unit,
    onNextLine: () -> Unit,
    onDetail: () -> Unit,
    onTracks: () -> Unit,
    onSettings: () -> Unit,
    onToast: (String) -> Unit
) {
    val channel = state.currentChannel
    val scope = rememberCoroutineScope()
    // 9 个工具按钮各有焦点请求器：打开时聚焦入口按钮（指南/设置/更多），
    // 「更多」关闭后也能把焦点准确还回去
    val toolFocusRequesters = remember { List(9) { FocusRequester() } }
    val moreFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // 「更多」同时打开时焦点归更多菜单，工具条不抢
        if (showMore) return@LaunchedEffect
        // 等入场动画组合完成再聚焦入口按钮
        delay(120)
        runCatching {
            toolFocusRequesters[initialFocusIndex.coerceIn(0, 8)].requestFocus()
        }
    }
    // 返回键关「更多」后焦点回「更多」按钮
    LaunchedEffect(moreRestoreTick) {
        if (moreRestoreTick > 0 && !showMore) {
            delay(80)
            runCatching { toolFocusRequesters[8].requestFocus() }
        }
    }
    Box(Modifier.fillMaxSize()) {
        // 快捷工具条（2026-12-18 缩小改浅）：容器由 94% 深棕 Panel 改 40% 黑纱
        // ScrimLight，内外边距与字号同步缩小约 25%，少遮画面主体
        Column(
            Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = 32.dp, vertical = 16.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp)).background(Yt.ScrimLight)
                .border(1.dp, Yt.Outline.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (channel != null) {
                    ChannelLogo(channel, 30.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${state.currentIndex + 1} · ${channel.name}",
                                color = Yt.TextMain, fontSize = 19.sp,
                                fontWeight = FontWeight.Bold, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (state.isFavorite(channel)) {
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    Icons.Filled.Star, contentDescription = "已收藏",
                                    tint = Yt.Warning, modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "线路 ${state.currentLine + 1}/${channel.lines.size}",
                                color = Yt.Accent, fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (state.isCatchup) {
                            Text(
                                "回看：${state.catchupProgramme?.title ?: ""}",
                                color = Yt.Accent, fontSize = 15.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            NowNextText(state.epg, channel, nowSize = 14, nextSize = 13)
                        }
                    }
                } else {
                    Text(
                        "还没有正在播放的频道",
                        color = Yt.TextMain, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.width(16.dp))
                Text(
                    "←→ 移动 · 确认执行 · 返回关闭",
                    color = Yt.TextSub, fontSize = 13.sp
                )
            }
            // 回看进度行：播放/暂停 + 可聚焦拖动进度条 + 时间 + 返回直播。
            // ↑↓ 在按钮行与进度行之间移动（全局按键已对回开放行）。
            if (state.isCatchup) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    YtSecondaryButton(
                        onClick = { state.togglePlayPause() },
                        // 获得焦点也刷新工具条计时：焦点在回看行内移动不重置计时
                        // 时，工具条会在用户还在操作时自动关闭
                        modifier = Modifier.onFocusChanged {
                            if (it.isFocused) onInteraction()
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(
                            if (state.isPlaying) YtIcons.Pause
                            else Icons.Filled.PlayArrow,
                            contentDescription = if (state.isPlaying) "暂停" else "播放"
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (state.isPlaying) "暂停" else "播放",
                            fontSize = 18.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    TvCatchupProgressBar(
                        posMs = catchupPosMs,
                        durationMs = catchupDurationMs,
                        interactive = true,
                        modifier = Modifier.weight(1f),
                        onSeekFraction = onSeekCatchupFraction,
                        onSeekBy = onSeekCatchupBy,
                        onTogglePlay = { state.togglePlayPause() },
                        onInteraction = onInteraction
                    )
                    Text(
                        "${fmtDurationMs(catchupPosMs)} / " +
                            fmtDurationMs(catchupDurationMs),
                        color = Yt.TextSub, fontSize = 17.sp, maxLines = 1
                    )
                    YtSecondaryButton(
                        onClick = {
                            state.backToLive()
                            onToast("已返回直播")
                        },
                        modifier = Modifier.onFocusChanged {
                            if (it.isFocused) onInteraction()
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("返回直播", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvToolButton(
                    icon = Icons.Filled.DateRange, label = "节目指南",
                    modifier = Modifier.weight(1f)
                        .focusRequester(toolFocusRequesters[0]),
                    cancelLeft = true,
                    onFocus = onInteraction, onClick = onGuide
                )
                TvToolButton(
                    icon = if (channel != null && state.isFavorite(channel)) {
                        Icons.Filled.Star
                    } else {
                        Icons.Filled.FavoriteBorder
                    },
                    label = if (channel != null && state.isFavorite(channel)) {
                        "取消收藏"
                    } else {
                        "收藏"
                    },
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction,
                    onClick = {
                        if (channel == null) {
                            onToast("还没有正在播放的频道")
                        } else {
                            state.toggleFavorite(channel)
                            onToast(
                                if (state.isFavorite(channel)) "已收藏 ${channel.name}"
                                else "已取消收藏 ${channel.name}"
                            )
                        }
                    }
                )
                TvToolButton(
                    icon = YtIcons.SwapBack, label = "回切",
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction, onClick = onRecall
                )
                TvToolButton(
                    icon = Icons.Filled.Refresh, label = "刷新",
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction, onClick = onRefreshChannel
                )
                TvToolButton(
                    icon = YtIcons.AspectRatio, label = "比例", value = aspectLabel,
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction, onClick = onCycleAspect
                )
                TvToolButton(
                    icon = if (muted) YtIcons.VolumeOff else YtIcons.Volume,
                    label = if (muted) "取消静音" else "静音",
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction, onClick = onToggleMute
                )
                TvToolButton(
                    icon = YtIcons.Layers, label = "切线路",
                    modifier = Modifier.weight(1f),
                    onFocus = onInteraction, onClick = onNextLine
                )
                TvToolButton(
                    icon = Icons.Filled.Settings, label = "设置",
                    modifier = Modifier.weight(1f)
                        .focusRequester(toolFocusRequesters[7]),
                    onFocus = onInteraction, onClick = onSettings
                )
                TvToolButton(
                    icon = Icons.Filled.List, label = "更多",
                    modifier = Modifier.weight(1f)
                        .focusRequester(toolFocusRequesters[8]),
                    cancelRight = true,
                    onFocus = onInteraction, onClick = { onMoreChange(true) }
                )
            }
            // 底部按键提示行（v1.0.6 方案 B，照抄 OwnTV 底部提示行位置与字号）
            // 注意：工具条打开时 ↑↓ 并不换台——非回看态按 ↑↓ 直接关闭工具条，
            // 回看态按 ↑↓ 只在按钮行与进度行之间移焦点；别写成「换台」
            Text(
                "↑↓ 关闭/移行 · ←→ 选按钮 · 确认 执行 · 返回 关闭",
                color = Yt.TextMuted, fontSize = Yt.TypeLabel.sp
            )
            if (!prevName.isNullOrBlank()) {
                Text(
                    "回切到上一频道：$prevName",
                    color = Yt.TextSub, fontSize = 13.sp
                )
            }
        }

        // 「更多」弹窗：低频功能收纳（作用于当前频道），3 列网格，返回先关弹窗
        if (showMore) {
            LaunchedEffect(Unit) {
                delay(80)
                runCatching { moreFocus.requestFocus() }
            }
            Box(
                Modifier.fillMaxSize().background(Yt.OverlayScrim),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.width(440.dp).clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                        .border(1.dp, Yt.OverlayBorder, RoundedCornerShape(16.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text("更多功能", color = Yt.TextMain, fontSize = 19.sp,
                        fontWeight = FontWeight.Bold)
                    val moreItems: List<Triple<ImageVector, String, () -> Unit>> = buildList {
                        add(Triple(YtIcons.Layers, "刷新订阅源") { onRefreshSources() })
                        add(Triple(YtIcons.Tracks, "音轨/字幕") { onTracks() })
                        add(Triple(Icons.Filled.Info, "频道详情") { onDetail() })
                        add(Triple(
                            Icons.Filled.List,
                            "排序：${sortModeLabel(state.channelSortMode)}"
                        ) {
                            val next = (state.channelSortMode + 1) % 3
                            state.updateChannelSortMode(next)
                            onToast("频道排序：${sortModeLabel(next)}")
                        })
                        add(Triple(
                            if (channel != null && state.isHidden(channel)) {
                                Icons.Filled.Check
                            } else {
                                Icons.Filled.Close
                            },
                            if (channel != null && state.isHidden(channel)) {
                                "恢复显示"
                            } else {
                                "隐藏当前频道"
                            }
                        ) {
                            channel?.let { ch ->
                                state.toggleHidden(ch)
                                onToast(
                                    if (state.isHidden(ch)) {
                                        "已隐藏 ${ch.name}，可在选台「已隐藏」分组恢复"
                                    } else {
                                        "已恢复显示 ${ch.name}"
                                    }
                                )
                            }
                        })
                        // 删除当前频道：点即删，不弹二次确认；删后自动切下一台，
                        // 弹窗随之关闭（正在播的已经不是这个频道了）。
                        // 误删在选台「已删除」分组点一下恢复。
                        if (channel != null) {
                            add(Triple(Icons.Filled.Delete, "删除当前频道") {
                                channel.let { ch ->
                                    state.deleteChannel(ch)
                                    onMoreChange(false)
                                    onMoreActionClosed()
                                    onToast("已删除 ${ch.name}，可在选台「已删除」分组恢复")
                                }
                            })
                        }
                        if (channel != null && state.isFavorite(channel)) {
                            add(Triple(Icons.Filled.KeyboardArrowUp, "收藏上移") {
                                state.moveFavorite(channel, -1)
                                onToast("已上移 ${channel.name}")
                            })
                            add(Triple(Icons.Filled.KeyboardArrowDown, "收藏下移") {
                                state.moveFavorite(channel, 1)
                                onToast("已下移 ${channel.name}")
                            })
                        }
                        if (state.isCatchup) {
                            add(Triple(Icons.Filled.PlayArrow, "返回直播") {
                                state.backToLive()
                                onMoreChange(false)
                                onMoreActionClosed()
                                onToast("已返回直播")
                            })
                        }
                    }
                    // 末行网格项向下也要拦：否则焦点可能越过「关闭」按钮，
                    // 落到被遮罩盖住的工具条按钮上
                    val moreRows = moreItems.chunked(3)
                    moreRows.forEachIndexed { rowIdx, rowItems ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowItems.forEachIndexed { colIdx, (icon, label, action) ->
                                TvToolButton(
                                    icon = icon, label = label,
                                    cancelLeft = colIdx == 0,
                                    // 末行不满 3 个时行尾右键同样不逃逸
                                    cancelRight = colIdx == rowItems.lastIndex,
                                    cancelUp = rowIdx == 0,
                                    cancelDown = rowIdx == moreRows.lastIndex,
                                    modifier = Modifier.weight(1f)
                                        .then(
                                            if (rowIdx == 0 && colIdx == 0) {
                                                Modifier.focusRequester(moreFocus)
                                            } else {
                                                Modifier
                                            }
                                        ),
                                    onFocus = onInteraction, onClick = action
                                )
                            }
                            repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    YtSecondaryButton(
                        onClick = {
                            onMoreChange(false)
                            scope.launch {
                                delay(80)
                                runCatching { toolFocusRequesters[8].requestFocus() }
                            }
                        },
                        modifier = Modifier.focusProperties {
                            // 关闭在网格下方：左/右/下不逃逸到工具条，上回网格
                            left = FocusRequester.Cancel
                            right = FocusRequester.Cancel
                            down = FocusRequester.Cancel
                        }
                    ) {
                        Text("关闭", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

    }
}

/**
 * 播放页选台覆盖层（v0.5.7 回归纯选台）：左侧半透明两栏（分组 | 频道），
 * 右侧保留播放画面 + 焦点频道节目预览；工具功能全部移到播放工具条
 * （播放中按 ↓），面板内不再放工具行。上下移动、确认换台、返回关闭。
 */
@Composable
private fun TvChannelPanel(
    state: AppState,
    onInteraction: () -> Unit,
    onPlay: (Int) -> Unit,
    onClose: () -> Unit,
    onToast: (String) -> Unit,
    dialogCloseTick: Int = 0,
    onDialogOpenChange: (Boolean) -> Unit = {}
) {
    val groups = remember(
        state.channels, state.hiddenChannels.toList(),
        state.deletedChannels.toList()
    ) { state.groups() }
    // 分组/搜索词/焦点频道 rememberSaveable：配置变化后恢复选台位置
    var selectedGroup by rememberSaveable { mutableStateOf("全部") }
    var query by rememberSaveable { mutableStateOf("") }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var focusedIndex by rememberSaveable { mutableIntStateOf(state.currentIndex) }
    // 搜索弹窗打开或有搜索词时上报：返回键先关弹窗/清搜索，
    // 面板自动关闭计时也暂停
    LaunchedEffect(showSearch, query) {
        onDialogOpenChange(showSearch || query.isNotBlank())
    }
    // 面板离开组合时复位上报：onPlay/closePanel 之外还有超时自动关闭等
    // 路径，任何一条漏复位都会让 panelDialogOpen 残留、媒体键一直被拦
    DisposableEffect(Unit) { onDispose { onDialogOpenChange(false) } }
    // 恢复的分组已不存在时回「全部」
    LaunchedEffect(groups) {
        if (selectedGroup !in groups) {
            selectedGroup = "全部"
        }
    }

    val visible = remember(
        state.channels, selectedGroup, query,
        state.favorites.toList(), state.recent.toList(),
        state.hiddenChannels.toList(), state.deletedChannels.toList(),
        state.channelSortMode
    ) {
        state.visibleChannels(selectedGroup, query)
    }
    val focusedChannel = state.channels.getOrNull(focusedIndex) ?: state.currentChannel

    // ---- 显式焦点路径（v0.5.7 修焦点跳错）----
    // 分组栏内 ↑↓ 只切分组、焦点留在分组栏；→ 才进频道栏；← 回分组栏；
    // 分组栏确认键只选定分组不跳栏。不依赖 Compose 几何焦点搜索，
    // 避免频道栏自动聚焦/列表重组时焦点被抢走。
    val scope = rememberCoroutineScope()
    val groupListState = rememberLazyListState()
    val channelListState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    // 分组 FocusRequester 按分组名持有：订阅源增减/重排只影响变动的分组，
    // 不随整个 groups 列表重建（旧代码 remember(groups) 会整组换新，
    // 已组合分组的焦点节点被丢，遥控器焦点凭空消失）。
    // 分组名唯一（groups() 已 distinct），可直接当 key；已删分组的旧项
    // 只是闲置的小对象，随面板关闭丢弃，不单独清理。
    val groupFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    fun groupFocusRequester(group: String): FocusRequester =
        groupFocusRequesters.getOrPut(group) { FocusRequester() }
    val channelTargetFocus = remember { FocusRequester() }
    // 频道栏目标：当前频道在列表里就定位它，否则定位第一条（保证打开必有焦点）
    val channelTargetPos = visible.indexOfFirst { it.first == state.currentIndex }
        .takeIf { it >= 0 } ?: 0

    fun focusGroup(index: Int) {
        onInteraction()
        val requester = if (index < 0) searchFocus
        else groups.getOrNull(index)?.let { groupFocusRequester(it) }
        // requestFocus 返回 false（节点尚未组合/暂不可聚焦）与抛异常一样
        // 都算没拿到焦点：先滚动再延迟重试一次。注意 runCatching 块的值
        // 必须是 requestFocus() 本身的返回值——旧代码写成
        // runCatching { requestFocus(); true } 时块值恒为 true，
        // 返回 false 也被当成功，重试分支永不执行，焦点直接丢了。
        // 本版 Compose requestFocus() 返回 Unit、无成败返回值：只判异常
        val gotFocus = runCatching { requester?.requestFocus() }.isSuccess
        if (requester == null || !gotFocus) {
            scope.launch {
                if (index >= 0) groupListState.scrollToItem(index)
                delay(60)
                runCatching { requester?.requestFocus() }
            }
        }
    }
    LaunchedEffect(dialogCloseTick) {
        if (dialogCloseTick > 0) {
            if (showSearch) {
                showSearch = false
                // 返回关搜索弹窗后焦点恢复到搜索项，不丢焦点
                delay(80)
                focusGroup(-1)
            } else {
                query = ""
                // 只清搜索词时焦点同样可能悬空（正落在随 query 清空
                // 而消失的节目结果行上）：与关弹窗分支对称，恢复到
                // 分组栏「搜索」项，不丢焦点
                delay(80)
                focusGroup(-1)
            }
        }
    }
    fun focusChannelList() {
        onInteraction()
        if (visible.isEmpty()) {
            onToast("这个分组没有频道，已停留在分组栏")
            return
        }
        // 同 focusGroup：返回 false 也算没拿到焦点，先滚动再延迟重试一次
        //（块值取 requestFocus() 返回值，不写成 { requestFocus(); true }，
        // 后者恒为 true 会让重试分支死掉）
        if (runCatching { channelTargetFocus.requestFocus() }.isFailure) {
            scope.launch {
                channelListState.scrollToItem(channelTargetPos)
                delay(60)
                // 定位失败也要有反馈，不静默无反应
                if (runCatching { channelTargetFocus.requestFocus() }.isFailure) {
                    onToast("定位频道失败，请用方向键移动选择")
                }
            }
        }
    }
    fun selectGroup(group: String) {
        selectedGroup = group
        query = ""
        // 预览卡跟随新分组第一条，频道栏滚动回顶部，避免残留旧位置
        focusedIndex = state.visibleChannels(group).firstOrNull()?.first
            ?: state.currentIndex
        scope.launch { runCatching { channelListState.scrollToItem(0) } }
    }
    fun groupKeyHandler(index: Int, group: String?): (KeyEvent) -> Boolean = { event ->
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (index < groups.lastIndex) focusGroup(index + 1)
                true // 最后一组再按↓留在原地，不跳频道栏
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (index >= 0) focusGroup(index - 1)
                true // 搜索项再按↑留在原地
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { focusChannelList(); true }
            KeyEvent.KEYCODE_DPAD_LEFT -> true
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (group == null) showSearch = true else selectGroup(group)
                true // 确认只选定分组/打开搜索，不跳栏
            }
            else -> false
        }
    }
    // 打开面板：定位并聚焦当前频道（不在列表则第一条；列表为空聚焦搜索）。
    // 定位不到当前频道时明确提示，不静默跳到第一条让人摸不着头脑。
    LaunchedEffect(Unit) {
        when {
            state.channels.isEmpty() ->
                onToast("还没有频道，请进设置添加订阅源")
            state.currentIndex >= 0 &&
                visible.none { it.first == state.currentIndex } ->
                onToast("当前频道不在此分组，已定位到第一条")
        }
        if (visible.isNotEmpty()) {
            channelListState.scrollToItem(channelTargetPos)
            focusedIndex = visible[channelTargetPos].first
            delay(120)
            // 返回 false（目标行尚未组合）也延迟重试一次，不只判异常
            //（块值取 requestFocus() 返回值，不写成 { requestFocus(); true }）
            if (runCatching { channelTargetFocus.requestFocus() }.isFailure) {
                delay(120)
                runCatching { channelTargetFocus.requestFocus() }
            }
        } else {
            delay(120)
            if (runCatching { searchFocus.requestFocus() }.isFailure) {
                delay(120)
                runCatching { searchFocus.requestFocus() }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            // 左侧选台面板（半透明，播放画面在右侧继续可见）
            // 去色块（第2项）：不用 Yt.Panel 实色底与描边框，只留一层中性
            // 半透明黑纱（ScrimMedium）衬在播放画面上，文字靠自身颜色保证可读，
            // 不靠色块衬底；黑纱无色相，TV 深色与手机浅色主题下都只是压暗画面。
            Column(
                // 选台面板加宽（频道名一行显示，2026-12-18）：0.34f 时分组栏 148dp 占去大半，
                // 频道栏只剩约 110dp，序号+台标再一挤，频道名只能省略号；
                // 改 0.52f 后频道栏约 320dp，常见长频道名一行放得下
                Modifier.padding(start = 20.dp, top = 20.dp, bottom = 20.dp)
                    .fillMaxWidth(0.52f).fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Yt.OverlayCard)
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(YtIcons.LiveTv, contentDescription = null, tint = Yt.Accent,
                        modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (query.isNotBlank()) "搜索：$query" else selectedGroup,
                        color = Yt.TextMain, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text("${visible.size} 个频道", color = Yt.TextSub, fontSize = 14.sp)
                    Spacer(Modifier.width(18.dp))
                    Text("确认播放",
                        color = Yt.TextSub, fontSize = 13.sp)
                }
                Spacer(Modifier.height(10.dp))

                Row(Modifier.weight(1f)) {
                    // 分组栏（↑↓ 切分组焦点不离栏，→ 进频道栏，确认只选定）
                    // 频道名一行显示：分组栏 124→112dp、字 19→17sp，把宽度让给频道栏；
                    // 分组名最长约 6 字（地区·黑龙江），112dp 在 17sp 下刚好放下
                    Column(Modifier.width(112.dp).fillMaxHeight()) {
                        TvGroupItem(
                            label = "搜索",
                            icon = { Icon(Icons.Filled.Search, contentDescription = null,
                                tint = Yt.Accent, modifier = Modifier.size(19.dp)) },
                            selected = query.isNotBlank(),
                            focusRequester = searchFocus,
                            onPreviewKey = groupKeyHandler(-1, null),
                            onFocus = { onInteraction() },
                            onClick = { showSearch = true }
                        )
                        Spacer(Modifier.height(8.dp))
                        LazyColumn(
                            state = groupListState,
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            // key 只用分组名：重排/增减时条目身份不随下标变，
                            // 否则整列重组连带焦点节点一起丢
                            itemsIndexed(groups, key = { _, group -> group }) { index, group ->
                                TvGroupItem(
                                    label = group,
                                    count = state.visibleChannels(group).size,
                                    selected = group == selectedGroup && query.isBlank(),
                                    focusRequester = groupFocusRequester(group),
                                    onPreviewKey = groupKeyHandler(index, group),
                                    onFocus = {
                                        onInteraction()
                                        if (group != selectedGroup || query.isNotBlank()) {
                                            selectGroup(group)
                                        }
                                    },
                                    onClick = { selectGroup(group) }
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Yt.Outline))
                    Spacer(Modifier.width(12.dp))

                    // 频道栏（打开自动定位当前频道并聚焦）
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        if (visible.isEmpty()) {
                            EmptyState(
                                icon = YtIcons.LiveTv,
                                title = when {
                                    query.isNotBlank() -> "没有匹配的频道"
                                    selectedGroup == "收藏" -> "还没有收藏"
                                    selectedGroup == "最近" -> "还没有观看记录"
                                    else -> "这个分组没有频道"
                                },
                                message = when {
                                    query.isNotBlank() -> "换个关键词试试，或清除搜索。"
                                    selectedGroup == "收藏" -> "播放频道后按 ↓ 打开工具条，点「收藏」即可。"
                                    else -> "返回播放后按 ↓ 打开工具条，进「设置」添加订阅源。"
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            LazyColumn(
                                state = channelListState,
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                itemsIndexed(
                                    visible,
                                    key = { _, item -> item.second.key + "#" + item.first }
                                ) { pos, (idx, ch) ->
                                    TvChannelItem(
                                        state = state,
                                        index = idx,
                                        channel = ch,
                                        focusRequester = if (pos == channelTargetPos) {
                                            channelTargetFocus
                                        } else {
                                            null
                                        },
                                        onPreviewKey = { event ->
                                            when (event.keyCode) {
                                                // ← 回分组栏（当前分组），→ 留在原地
                                                KeyEvent.KEYCODE_DPAD_LEFT -> {
                                                    focusGroup(
                                                        groups.indexOf(selectedGroup)
                                                            .takeIf { it >= 0 } ?: 0
                                                    )
                                                    true
                                                }
                                                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                                                // 首尾不跳出频道栏（搜索时↓可进节目结果）
                                                KeyEvent.KEYCODE_DPAD_UP -> pos == 0
                                                KeyEvent.KEYCODE_DPAD_DOWN ->
                                                    pos == visible.lastIndex &&
                                                        query.isBlank()
                                                else -> false
                                            }
                                        },
                                        onFocused = { focusedIndex = idx; onInteraction() },
                                        onPlay = {
                                            // 「已删除」分组点频道是显式恢复：先恢复再播；
                                            // 其他入口点已删除频道会被 playChannelAt 直接拒绝
                                            if (selectedGroup == "已删除") {
                                                state.restoreDeleted(ch)
                                                onToast("已恢复频道 ${ch.name}")
                                            }
                                            onPlay(idx)
                                        }
                                    )
                                }
                            }
                        }
                        // 搜索时节目结果占频道栏下半部（平时不显示，保持选台界面干净）
                        if (query.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Yt.Outline))
                            Spacer(Modifier.height(10.dp))
                            Box(Modifier.fillMaxWidth().height(170.dp)) {
                                TvProgrammeResults(
                                    state = state,
                                    query = query,
                                    onToast = onToast,
                                    onPlayed = onClose
                                )
                            }
                        }
                    }
                }

            }

            // 右侧：播放画面继续可见，右下焦点频道节目预览（只显示当前/下一节目）
            Box(Modifier.weight(1f).fillMaxHeight()) {
                focusedChannel?.let { ch ->
                    Column(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(end = 20.dp, bottom = 20.dp)
                            .width(240.dp)
                            // 预览卡同步去色块（第2项）：与选台面板同一层黑纱，无描边框
                            .clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChannelLogo(ch, 28.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                // 预览卡频道名同步改两行换行，不用跑马灯（同选台页修复）
                                ch.name, color = Yt.TextMain, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold, maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            QualityBadge(ch.name, fontSize = 14)
                        }
                        NowNextText(state.epg, ch, nowSize = 15, nextSize = 13)
                        Text(
                            when {
                                ch == state.currentChannel -> "正在播放"
                                else -> "确认键切换到此频道"
                            },
                            color = if (ch == state.currentChannel) Yt.Live else Yt.TextSub,
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }


        // 搜索弹窗
        if (showSearch) {
            val fieldFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { delay(80); runCatching { fieldFocus.requestFocus() } }
            Box(
                Modifier.fillMaxSize().background(Yt.OverlayScrim),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    // 搜索弹窗同步去色块（第2项）：与选台面板同一层黑纱，无描边框；
                    // 外层遮罩（Bg 60%）仍保留，弹窗与播放画面分层才看得清
                    Modifier.width(440.dp).clip(RoundedCornerShape(16.dp)).background(Yt.OverlayCard)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    Text("搜索频道与节目", color = Yt.TextMain, fontSize = 19.sp,
                        fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("频道名、分组或节目名", fontSize = 19.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Yt.Accent,
                            unfocusedBorderColor = Yt.Outline,
                            focusedLabelColor = Yt.Accent,
                            unfocusedLabelColor = Yt.TextSub,
                            focusedTextColor = Yt.TextMain,
                            unfocusedTextColor = Yt.TextMain,
                            cursorColor = Yt.Accent,
                            // 输入框底同步透明（第2项）：只留描边，不铺卡片底色
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent
                        ),
                        modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus)
                            .focusProperties {
                                // 焦点只在弹窗内：左/右/上不逃逸，下到按钮行
                                left = FocusRequester.Cancel
                                right = FocusRequester.Cancel
                                up = FocusRequester.Cancel
                            }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        // 弹窗按钮同步透明（第2项）：不用实色主/次按钮，聚焦只描边+主色字
                        YtGhostButton(
                            onClick = {
                                showSearch = false
                                focusedIndex = visible.firstOrNull()?.first ?: focusedIndex
                                scope.launch {
                                    delay(80)
                                    // 无结果时焦点回搜索项并提示，不丢焦点
                                    if (visible.isEmpty()) {
                                        onToast("没有匹配的频道，已回到搜索")
                                        focusGroup(-1)
                                    } else {
                                        focusChannelList()
                                    }
                                }
                            },
                            modifier = Modifier.focusProperties {
                                left = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            }
                        ) {
                            Text("查看结果", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                        YtGhostButton(
                            onClick = {
                                query = ""; showSearch = false
                                scope.launch { delay(80); focusGroup(-1) }
                            },
                            modifier = Modifier.focusProperties {
                                right = FocusRequester.Cancel
                                down = FocusRequester.Cancel
                            }
                        ) {
                            Text("清除搜索", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

    }
}

/**
 * 选台工具按钮（v0.5.5 统一配色规范）：未选中次按钮底+浅字+弱描边；
 * 聚焦主色底+深色字+2dp 描边+放大。图标与文字同色随状态切换，不写死颜色。
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvToolButton(
    icon: ImageVector,
    label: String,
    value: String? = null,
    modifier: Modifier = Modifier,
    cancelLeft: Boolean = false,
    cancelRight: Boolean = false,
    cancelUp: Boolean = false,
    cancelDown: Boolean = false,
    onFocus: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "toolScale")
    val content = if (focused) Yt.OnSelected else Yt.BtnText
    // 工具条按钮（2026-12-18 缩小改浅）：高 68→52dp、图标 22→18dp、字 15→13sp，
    // 未选中去实色底（透明，只留 1dp 浅描边），聚焦仍主色底+主色描边，仍可点
    Column(
        modifier
            .focusProperties {
                if (cancelLeft) left = FocusRequester.Cancel
                if (cancelRight) right = FocusRequester.Cancel
                if (cancelUp) up = FocusRequester.Cancel
                if (cancelDown) down = FocusRequester.Cancel
            }
            .height(52.dp)
            .graphicsLayer {
                scaleX = scale; scaleY = scale
                shadowElevation = if (focused) 3f else 0f
            }
            .clip(RoundedCornerShape(12.dp))
            .background(if (focused) Yt.Selected else Color.Transparent)
            .border(
                if (focused) 2.dp else 1.dp,
                if (focused) Yt.FocusBorder else Yt.BorderSoft.copy(alpha = 0.6f),
                RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .clickable { onClick() }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = content, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(2.dp))
        Text(
            if (value.isNullOrBlank()) label else "$label·$value",
            color = content, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvGroupItem(
    label: String,
    count: Int? = null,
    selected: Boolean,
    icon: (@Composable () -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    onPreviewKey: ((KeyEvent) -> Boolean)? = null,
    onFocus: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "groupScale")
    Row(
        Modifier.fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            // 分组行透明（第2项）：无底；聚焦 2dp 主色描边、选中 1dp 主色描边，
            // 其余无描边；聚焦/选中只用主色文字区分，不铺主色底
            .background(Color.Transparent)
            .border(
                if (focused) 2.dp else if (selected) 1.dp else 0.dp,
                if (focused || selected) Yt.Accent else Color.Transparent,
                RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocus() }
            .then(
                if (focusRequester != null) Modifier.focusRequester(focusRequester)
                else Modifier
            )
            .onPreviewKeyEvent { event ->
                event.type == KeyEventType.KeyDown &&
                    (onPreviewKey?.invoke(event.nativeKeyEvent) ?: false)
            }
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            icon()
            Spacer(Modifier.width(12.dp))
        }
        Text(
            label,
            color = if (focused || selected) Yt.Accent else Yt.BtnText,
            fontSize = 17.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 2,
            // 分组名取消滚动显示（2026-12-18）：静态两行换行，超出省略
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (count != null) {
            Text("$count", color = if (focused || selected) Yt.Accent else Yt.TextSub, fontSize = 15.sp)
        }
    }
}

@Composable
private fun TvChannelItem(
    state: AppState,
    index: Int,
    channel: Channel,
    focusRequester: FocusRequester?,
    onPreviewKey: ((KeyEvent) -> Boolean)? = null,
    onFocused: () -> Unit,
    onPlay: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "channelScale")
    val isCurrent = index == state.currentIndex
    val (now, _) = remember(channel.key, state.epg) {
        state.epg?.nowNext(channel) ?: (null to null)
    }
    Row(
        Modifier.fillMaxWidth()
            .graphicsLayer {
                scaleX = scale; scaleY = scale
                shadowElevation = if (focused) 6f else 0f
            }
            .clip(RoundedCornerShape(16.dp))
            // 频道行透明（第2项）：无底；聚焦只加 2dp 主色描边，
            // 未聚焦无描边；聚焦只用主色文字区分，不铺主色底
            .background(Color.Transparent)
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Yt.Accent else Color.Transparent,
                RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onPreviewKeyEvent { event ->
                event.type == KeyEventType.KeyDown &&
                    (onPreviewKey?.invoke(event.nativeKeyEvent) ?: false)
            }
            .clickable { onPlay() }
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${index + 1}",
            color = if (focused) Yt.Accent else if (isCurrent) Yt.Live else Yt.TextSub,
            fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.width(24.dp)
        )
        ChannelLogo(channel, 30.dp)
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            // 频道名一行显示（2026-12-18）：频道名独占一整行（不再与画质徽标/星标/
            // 「播放中」挤同一行），单行完整显示，不换行、不滚动、不省略号；
            // 面板已加宽到 0.52f、字号收到 17sp，常见长频道名一行放得下；
            // 超过一行的极长名会在行尾直接裁掉（Clip，无省略号），见汇报说明
            Text(
                channel.name,
                color = if (focused) Yt.Accent else Yt.BtnText,
                fontSize = Yt.TypeBody.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Clip
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    now?.title ?: channel.group,
                    color = if (focused) Yt.Accent else Yt.TextSub, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                QualityBadge(channel.name, fontSize = 11)
                if (state.isFavorite(channel)) {
                    Spacer(Modifier.width(5.dp))
                    Icon(Icons.Filled.Star, contentDescription = "已收藏",
                        tint = Yt.Warning, modifier = Modifier.size(16.dp))
                }
                if (isCurrent) {
                    Spacer(Modifier.width(6.dp))
                    // 「播放中」只留绿色粗字，不铺底色块（第2项）
                    Text("播放中", color = Yt.Live, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold)
                }
                if (channel.lines.size > 1) {
                    Spacer(Modifier.width(6.dp))
                    Text("${channel.lines.size} 线路",
                        color = if (focused) Yt.Accent else Yt.TextSub, fontSize = 12.sp)
                }
            }
            // v1.0.6 方案 B：每行都显示节目进度条 + 剩余时间，不只聚焦/正在播行
            if (now != null) {
                ProgrammeProgressWithRemaining(now, Modifier.fillMaxWidth(), height = 4.dp)
            }
        }
    }
}

@Composable
private fun TvProgrammeResults(
    state: AppState,
    query: String,
    onToast: (String) -> Unit,
    onPlayed: () -> Unit
) {
    var hits by remember { mutableStateOf<List<ProgrammeHit>>(emptyList()) }
    var searching by remember { mutableStateOf(true) }
    LaunchedEffect(query, state.epg) {
        searching = true // 防抖期间显示搜索中，不拿旧结果/空结果误报
        hits = emptyList()
        delay(300) // 防抖：逐字输入不逐字全量搜索
        hits = withContext(Dispatchers.Default) {
            runCatching { state.searchProgrammes(query) }.getOrDefault(emptyList()).take(60)
        }
        searching = false
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.DateRange, contentDescription = null, tint = Yt.Accent,
                modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Text("节目结果", color = Yt.Accent, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            Text(
                if (searching) "搜索中…" else "${hits.size} 个节目",
                color = Yt.TextSub, fontSize = 17.sp
            )
        }
        Spacer(Modifier.height(12.dp))
        if (searching) {
            EmptyState(
                icon = Icons.Filled.Search,
                title = "搜索中…",
                message = "正在节目单里查找「$query」。",
                modifier = Modifier.fillMaxSize()
            )
        } else if (hits.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.Search,
                title = "没有匹配的节目",
                message = "节目单里没搜到「$query」，频道结果在中间栏。",
                modifier = Modifier.fillMaxSize()
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                itemsIndexed(
                    hits,
                    key = { i, hit -> hit.channel.key + "#" + hit.programme.startMs + "#" + i }
                ) { _, hit ->
                    val badge = programmeBadge(state, hit.channel, hit.programme)
                    var focused by remember { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            // 节目结果行同步透明（第2项）：无底；聚焦 2dp 主色描边，
                            // 未聚焦无描边；聚焦只用主色文字区分
                            .background(Color.Transparent)
                            .border(
                                if (focused) 2.dp else 0.dp,
                                if (focused) Yt.Accent else Color.Transparent,
                                RoundedCornerShape(16.dp)
                            )
                            .onFocusChanged { focused = it.isFocused }
                            .clickable {
                                if (handleProgrammeAction(
                                        state, hit.channel, hit.programme, onToast
                                    )
                                ) onPlayed()
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(hit.programme.title, color = if (focused) Yt.Accent else Yt.BtnText, fontSize = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${hit.channel.name} · ${programmeWhenLabel(hit.programme)}" +
                                    "–${fmtTime(hit.programme.stopMs)}",
                                color = if (focused) Yt.Accent else Yt.TextSub, fontSize = 17.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        if (state.isReminded(hit.channel, hit.programme)) {
                            // 「已预约」只留主色粗字，不铺底色块（第2项）
                            Text(
                                "已预约", color = Yt.Accent, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        val badgeColor = when (badge) {
                            "正在播" -> Yt.Live
                            "可回看" -> Yt.Accent
                            else -> Yt.TextSub
                        }
                        // 状态标记只留彩色粗字，不铺底色块（第2项）
                        Text(
                            badge, color = badgeColor, fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvGuideChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    YtChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier.padding(horizontal = 0.dp)
    ) {
        Text(
            label,
            color = ytChipContentColor(selected),
            fontSize = 20.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 11.dp)
        )
    }
}

/**
 * 全屏 EPG 网格指南：左侧频道列固定，右侧时间轴节目块（3dp/分钟），
 * 焦点移动自动横向滚动，当前时间竖线，正在播高亮并自动定位。
 * 节目块确认：正在播→直播，已播可回看→回看，其余提示。
 */
@Composable
private fun TvEpgGuide(
    state: AppState,
    onClose: () -> Unit,
    onToast: (String) -> Unit,
    onPlayed: () -> Unit
) {
    // 日期校验：availableDayOffsets 恒含今天（0），即使今天无数据，
    // 这里再用 hasDataOn 过滤出真正有节目的日期；今天无数据时选最近日期
    // （距离相同优先未来），完全无数据则 offsets 为空走空状态。
    val offsets = remember(state.epg) {
        val epg = state.epg ?: return@remember emptyList()
        epg.availableDayOffsets().filter { epg.hasDataOn(it) }
    }
    fun nearestOffset(): Int = offsets.minWithOrNull(
        compareBy<Int> { kotlin.math.abs(it) }.thenByDescending { it }
    ) ?: 0
    var selectedOffset by rememberSaveable {
        mutableIntStateOf(if (0 in offsets) 0 else nearestOffset())
    }
    // EPG 刷新/恢复的日期失效时重新校验并定位最近日期，今天缺失时提示
    LaunchedEffect(offsets) {
        if (offsets.isNotEmpty() && selectedOffset !in offsets) {
            selectedOffset = nearestOffset()
            if (0 !in offsets) {
                onToast(
                    "节目单没有今天的数据，已定位到${epgDayLabel(selectedOffset)}"
                )
            }
        }
    }
    val channels = remember(
        state.channels, state.hiddenChannels.toList(),
        state.deletedChannels.toList(), state.channelSortMode
    ) {
        state.visibleChannels("全部")
    }
    val density = LocalDensity.current
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // 横向跟随滚动任务：快速连按方向键时先取消未完成的动画，
    // 否则多个 animateScrollTo 同时作用于同一 ScrollState 会抖动/抢跑
    var epgScrollJob by remember { mutableStateOf<Job?>(null) }
    val pxPerMinute = 3f
    val gridWidthDp = 1440f * pxPerMinute
    val channelColDp = 248f
    fun minuteToPx(minute: Int): Int = (minute * pxPerMinute * density.density).toInt()

    val dayStartMs = remember(selectedOffset) {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        cal.add(java.util.Calendar.DAY_OF_YEAR, selectedOffset)
        cal.timeInMillis
    }
    // “现在”时间按分钟 tick：组合期一次性取值会让时间线与节目状态
    // 冻结，指南常开跨过节目边界也不刷新
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            nowMs = System.currentTimeMillis()
        }
    }
    val nowMinute = ((nowMs - dayStartMs) / 60_000L).toInt().coerceIn(0, 1439)

    // 打开/切日期时定位：今天定位当前时间附近，其它天定位早上 7 点
    LaunchedEffect(selectedOffset) {
        val targetMinute = if (selectedOffset == 0) {
            (nowMinute - 30).coerceAtLeast(0)
        } else {
            7 * 60
        }
        hScroll.scrollTo(minuteToPx(targetMinute))
    }
    // 初始聚焦当前频道的正在播节目块（没有则聚焦其频道名），并滚动到该行
    val targetPos = channels.indexOfFirst { it.first == state.currentIndex }
        .takeIf { it >= 0 } ?: 0
    val targetChannel = channels.getOrNull(targetPos)?.second
    // 初始焦点目标按所选日期算，不只看今天：
    // 今天取正在播的节目块；其它天取该天 7 点后第一个节目块
    // （指南切到其它天默认滚到 7 点，7 点前的块可能被视口裁剪出组合，
    // 挂上去也拿不到焦点）；都没有则落频道名列。
    val targetScheduleOnDay = remember(state.epg, targetChannel?.key, selectedOffset) {
        targetChannel?.let { state.epg?.schedule(it, selectedOffset) } ?: emptyList()
    }
    val targetHasFocusProgramme = remember(targetScheduleOnDay, selectedOffset) {
        if (selectedOffset == 0) {
            targetScheduleOnDay.any { nowMs in it.startMs until it.stopMs }
        } else {
            targetScheduleOnDay.any { (it.startMs - dayStartMs) / 60_000L >= 7 * 60 }
        }
    }
    // 非今天日期的初始焦点节目：该天 7 点后第一个节目块的 startMs
    val targetDayFirstFocusStartMs = remember(targetScheduleOnDay, selectedOffset) {
        if (selectedOffset == 0) null
        else targetScheduleOnDay
            .filter { (it.startMs - dayStartMs) / 60_000L >= 7 * 60 }
            .minByOrNull { it.startMs }?.startMs
    }
    // 当天可见频道是否真有节目（EPG 有数据但全在隐藏频道时同样算空）
    val hasProgrammes = remember(channels, selectedOffset, state.epg) {
        state.epg != null && channels.any { (_, channel) ->
            state.epg?.schedule(channel, selectedOffset)?.isNotEmpty() == true
        }
    }
    val guideEmpty = channels.isEmpty() || state.epg == null ||
        offsets.isEmpty() || !hasProgrammes
    val initialFocus = remember { FocusRequester() }
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // 定位不到当前频道时明确提示，不静默跳第一行
        if (state.currentIndex >= 0 &&
            channels.none { it.first == state.currentIndex }
        ) {
            onToast("当前频道不在指南列表，已定位到第一行")
        }
        if (targetPos > 0) listState.scrollToItem(targetPos)
        delay(200)
        // 空状态也要有焦点：落「关闭指南」，遥控器可直接退出
        runCatching {
            if (guideEmpty) closeFocus.requestFocus()
            else initialFocus.requestFocus()
        }
    }

    Box(Modifier.fillMaxSize().background(Yt.Bg).padding(horizontal = 40.dp, vertical = 26.dp)) {
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DateRange, contentDescription = null, tint = Yt.Accent,
                    modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(12.dp))
                Text("节目指南", color = Yt.TextMain, fontSize = 31.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(30.dp))
                // 日期可能多达 9 天：LazyRow 横向滚动，只组合可见项
                LazyRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(offsets, key = { it }) { offset ->
                        TvGuideChip(epgDayLabel(offset), offset == selectedOffset) {
                            // 只接受已校验的日期，防恢复的旧值越界
                            if (offset in offsets) selectedOffset = offset
                        }
                    }
                }
                Spacer(Modifier.width(20.dp))
                Text(
                    "方向键浏览 · 确认播放/回看 · 返回关闭",
                    color = Yt.TextSub, fontSize = 17.sp
                )
                Spacer(Modifier.width(18.dp))
                TvGuideChip(
                    "关闭指南", selected = false,
                    modifier = Modifier.focusRequester(closeFocus)
                ) { onClose() }
            }
            // 顶部预览卡（v1.0.6 方案 B，照抄 OwnTV 的 EPG 顶部预览卡）：
            // 当前频道正在播的节目大标题 + 时间段 + 进度条；只在今天有
            // 正在播节目时显示，其它天不显示（没有“现在播什么”可锚）。
            if (selectedOffset == 0 && targetChannel != null) {
                val nowProgramme = state.epg?.nowNext(targetChannel)?.first
                if (nowProgramme != null) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Yt.SurfaceContainer)
                            .border(1.dp, Yt.OutlineVariant, RoundedCornerShape(16.dp))
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.clip(RoundedCornerShape(6.dp))
                                    .background(Yt.Live.copy(alpha = 0.92f))
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    "正在播", color = Yt.OnAccent,
                                    fontSize = 12.sp, fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                targetChannel.name, color = Yt.TextSub,
                                fontSize = Yt.TypeLabel.sp, maxLines = 1
                            )
                        }
                        Text(
                            nowProgramme.title, color = Yt.TextMain,
                            fontSize = Yt.TypeHeadline.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "${fmtTime(nowProgramme.startMs)} - ${fmtTime(nowProgramme.stopMs)}",
                            color = Yt.TextSub, fontSize = Yt.TypeLabel.sp
                        )
                        ProgrammeProgress(nowProgramme, Modifier.fillMaxWidth(), height = 6.dp)
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
            Spacer(Modifier.height(16.dp))
            if (guideEmpty) {
                EmptyState(
                    icon = Icons.Filled.DateRange,
                    title = "暂无节目指南",
                    message = when {
                        offsets.isEmpty() ->
                            "节目单里没有任何日期的数据（含今天），不影响正常播放。" +
                                "焦点已在「关闭指南」，确认键退出。"
                        !hasProgrammes ->
                            "${epgDayLabel(selectedOffset)}没有可显示的节目，" +
                                "可切换上方日期，或按「关闭指南」退出。"
                        else ->
                            "没有可显示的频道或节目单数据，不影响正常播放。" +
                                "焦点已在「关闭指南」，确认键退出。"
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val viewportDp = (maxWidth.value - channelColDp).coerceAtLeast(200f)
                    val scrollDp = hScroll.value / density.density
                    Column(Modifier.fillMaxSize()) {
                        // 时间标尺
                        Row(Modifier.fillMaxWidth().height(36.dp)) {
                            Box(Modifier.width(channelColDp.dp).fillMaxHeight()) {
                                Text("频道", color = Yt.TextSub, fontSize = 17.sp,
                                    modifier = Modifier.align(Alignment.CenterStart)
                                        .padding(start = 14.dp))
                            }
                            Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(8.dp))) {
                                Row(
                                    Modifier.width(gridWidthDp.dp).fillMaxHeight()
                                        .offset { IntOffset(-hScroll.value, 0) }
                                ) {
                                    repeat(24) { hour ->
                                        Box(
                                            Modifier.width((60 * pxPerMinute).dp)
                                                .fillMaxHeight()
                                        ) {
                                            Text(
                                                "$hour:00",
                                                color = if (selectedOffset == 0 &&
                                                    hour == nowMinute / 60
                                                ) Yt.Live else Yt.TextSub,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(start = 8.dp)
                                            )
                                            Box(
                                                Modifier.align(Alignment.BottomStart)
                                                    .width(1.dp).height(10.dp)
                                                    .background(Yt.Outline)
                                            )
                                        }
                                    }
                                }
                                // “现在”时间芯片（v1.0.6 方案 B）：跟现在线同一 x 位置，
                                // 只在今天且线在视口内时显示
                                if (selectedOffset == 0) {
                                    val nowX = nowMinute * pxPerMinute - scrollDp
                                    if (nowX in -40f..viewportDp) {
                                        Box(
                                            Modifier.align(Alignment.BottomStart)
                                                .offset(x = (nowX - 32f).dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Yt.Live)
                                                .padding(horizontal = 6.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                "现在 ${fmtTime(nowMs)}",
                                                color = Yt.OnAccent, fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold, maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                itemsIndexed(
                                    channels,
                                    key = { _, item -> item.second.key + "#" + item.first }
                                ) { pos, (index, channel) ->
                                    val schedule = remember(
                                        channel.key, selectedOffset, state.epg
                                    ) {
                                        state.epg?.schedule(channel, selectedOffset)
                                            ?: emptyList()
                                    }
                                    val canCatchup = state.canCatchup(channel)
                                    Row(Modifier.fillMaxWidth().height(92.dp)) {
                                        // 左侧频道名列（固定，确认播放直播）
                                        var labelFocused by remember { mutableStateOf(false) }
                                        Row(
                                            Modifier.width(channelColDp.dp).fillMaxHeight()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(
                                                    if (labelFocused) Yt.Selected else Yt.BtnBg
                                                )
                                                .border(
                                                    if (labelFocused) 2.dp else 1.dp,
                                                    if (labelFocused) Yt.Cream else Yt.BtnBorder,
                                                    RoundedCornerShape(16.dp)
                                                )
                                                .onFocusChanged { labelFocused = it.isFocused }
                                                .then(
                                                    if (pos == targetPos && !targetHasFocusProgramme) {
                                                        Modifier.focusRequester(initialFocus)
                                                    } else {
                                                        Modifier
                                                    }
                                                )
                                                .clickable {
                                                    state.playChannelAt(index)
                                                    onPlayed()
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            ChannelLogo(channel, 52.dp)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        channel.name, color = if (labelFocused) Yt.OnSelected else Yt.BtnText,
                                                        fontSize = 21.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        maxLines = 2,
                                                        // 频道名取消滚动显示（2026-12-18）：静态两行换行，超出省略
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier
                                                            .weight(1f, fill = false)
                                                    )
                                                }
                                                Text(
                                                    channel.group, color = if (labelFocused) Yt.OnSelected else Yt.TextSub,
                                                    fontSize = 15.sp, maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        // 右侧时间轴节目块
                                        Box(
                                            Modifier.weight(1f).fillMaxHeight()
                                                .clip(RoundedCornerShape(12.dp))
                                        ) {
                                            Box(
                                                Modifier.width(gridWidthDp.dp).fillMaxHeight()
                                                    .offset { IntOffset(-hScroll.value, 0) }
                                            ) {
                                                if (schedule.isEmpty()) {
                                                    Text(
                                                        "暂无节目单",
                                                        color = Yt.TextSub, fontSize = 17.sp,
                                                        modifier = Modifier
                                                            .offset(x = (scrollDp + 18f).dp)
                                                            .padding(top = 32.dp)
                                                    )
                                                }
                                                schedule.forEach { programme ->
                                                    val startMinute = (
                                                        (programme.startMs - dayStartMs) / 60_000L
                                                        ).toInt().coerceIn(0, 1439)
                                                    val endMinute = (
                                                        (programme.stopMs - dayStartMs) / 60_000L
                                                        ).toInt().coerceIn(0, 1440).coerceAtLeast(minOf(startMinute + 5, 1440))
                                                    val startX = startMinute * pxPerMinute
                                                    val blockWidth =
                                                        (endMinute - startMinute) * pxPerMinute
                                                    // 只组合视口附近的块，焦点路径不跳到屏幕外
                                                    if (startX + blockWidth < scrollDp - 160f ||
                                                        startX > scrollDp + viewportDp + 560f
                                                    ) {
                                                        return@forEach
                                                    }
                                                    val isNow = nowMs in
                                                        programme.startMs until programme.stopMs
                                                    val isPast = programme.stopMs <= nowMs
                                                    androidx.compose.runtime.key(
                                                        programme.startMs, selectedOffset
                                                    ) {
                                                    var blockFocused by remember {
                                                        mutableStateOf(false)
                                                    }
                                                    Column(
                                                        Modifier.offset(x = startX.dp)
                                                            .width(blockWidth.dp)
                                                            .fillMaxHeight()
                                                            .padding(3.dp)
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .background(
                                                                if (blockFocused) Yt.Selected
                                                                else Yt.BtnBg
                                                            )
                                                            .border(
                                                                if (blockFocused) 2.dp else 1.dp,
                                                                if (blockFocused) Yt.Cream
                                                                else Yt.BtnBorder,
                                                                RoundedCornerShape(12.dp)
                                                            )
                                                            .onFocusChanged { focusState ->
                                                                blockFocused = focusState.isFocused
                                                                if (focusState.isFocused) {
                                                                    val startPx =
                                                                        minuteToPx(startMinute)
                                                                    val viewPx = (
                                                                        viewportDp * density.density
                                                                        ).toInt()
                                                                    if (startPx <
                                                                        hScroll.value + minuteToPx(20) ||
                                                                        startPx > hScroll.value +
                                                                        viewPx - minuteToPx(120)
                                                                    ) {
                                                                        epgScrollJob?.cancel()
                                                                        epgScrollJob = scope.launch {
                                                                            hScroll.animateScrollTo(
                                                                                (startPx -
                                                                                    minuteToPx(40))
                                                                                    .coerceAtLeast(0)
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                            .then(
                                                                // 今天挂正在播的块；其它天挂 7 点后第一个块，
                                                                // 旧代码只认 selectedOffset == 0，非今天日期
                                                                // 没有任何节点挂 initialFocus，焦点直接丢了
                                                                if (pos == targetPos &&
                                                                    ((selectedOffset == 0 && isNow) ||
                                                                        (selectedOffset != 0 &&
                                                                            programme.startMs ==
                                                                            targetDayFirstFocusStartMs)
                                                                    )
                                                                ) {
                                                                    Modifier.focusRequester(
                                                                        initialFocus
                                                                    )
                                                                } else {
                                                                    Modifier
                                                                }
                                                            )
                                                            .clickable {
                                                                if (handleProgrammeAction(
                                                                        state, channel,
                                                                        programme, onToast
                                                                    )
                                                                ) onPlayed()
                                                            }
                                                            .padding(
                                                                horizontal = 12.dp,
                                                                vertical = 8.dp
                                                            ),
                                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                                    ) {
                                                        Row(
                                                            verticalAlignment =
                                                                Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                "${fmtTime(programme.startMs)}" +
                                                                    "–${fmtTime(programme.stopMs)}",
                                                                color = when {
                                                                    blockFocused -> Yt.OnSelected
                                                                    isNow -> Yt.Accent
                                                                    isPast -> Yt.TextSub.copy(alpha = 0.65f)
                                                                    else -> Yt.TextSub
                                                                },
                                                                fontSize = 15.sp,
                                                                fontWeight = FontWeight.SemiBold,
                                                                maxLines = 1
                                                            )
                                                            if (state.isReminded(channel, programme)) {
                                                                Spacer(Modifier.width(8.dp))
                                                                Text(
                                                                    "已预约",
                                                                    color = Yt.Accent,
                                                                    fontSize = 13.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    maxLines = 1,
                                                                    modifier = Modifier
                                                                        .clip(RoundedCornerShape(7.dp))
                                                                        .background(
                                                                            Yt.Accent.copy(alpha = 0.18f)
                                                                        )
                                                                        .padding(
                                                                            horizontal = 7.dp,
                                                                            vertical = 2.dp
                                                                        )
                                                                )
                                                            }
                                                            if (isNow || (isPast && canCatchup)) {
                                                                Spacer(Modifier.width(8.dp))
                                                                Text(
                                                                    if (isNow) "正在播" else "回看",
                                                                    color = if (isNow) {
                                                                        Yt.Live
                                                                    } else {
                                                                        Yt.Accent
                                                                    },
                                                                    fontSize = 13.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    maxLines = 1,
                                                                    modifier = Modifier
                                                                        .clip(RoundedCornerShape(7.dp))
                                                                        .background(
                                                                            (if (isNow) Yt.Live
                                                                            else Yt.Accent)
                                                                                .copy(alpha = 0.18f)
                                                                        )
                                                                        .padding(
                                                                            horizontal = 7.dp,
                                                                            vertical = 2.dp
                                                                        )
                                                                )
                                                            }
                                                        }
                                                        Text(
                                                            programme.title,
                                                            color = when {
                                                                blockFocused -> Yt.OnSelected
                                                                isPast && !isNow ->
                                                                    Yt.TextSub.copy(alpha = 0.75f)
                                                                else -> Yt.BtnText
                                                            },
                                                            fontSize = 19.sp,
                                                            fontWeight = if (isNow) {
                                                                FontWeight.Bold
                                                            } else {
                                                                FontWeight.Normal
                                                            },
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            // 当前时间竖线（仅今天）
                            if (selectedOffset == 0) {
                                val lineX = channelColDp + 8f +
                                    nowMinute * pxPerMinute - scrollDp
                                if (lineX in channelColDp..(channelColDp + viewportDp)) {
                                    Box(
                                        Modifier.offset(x = lineX.dp)
                                            .width(2.dp).fillMaxHeight()
                                            .background(Yt.Live)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
