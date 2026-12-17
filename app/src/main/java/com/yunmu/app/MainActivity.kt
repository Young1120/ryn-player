package com.yunmu.app

import android.app.PictureInPictureParams
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 入口：只负责判断 TV / 手机并分发到两套独立 UI（TvUi / PhoneUi），
 * 状态与播放逻辑在 AppState，数据层在 Data.kt。
 */
class MainActivity : ComponentActivity() {
    /** TV UI 注册的遥控器按键处理；返回 true 表示已消费 */
    var keyHandler: ((KeyEvent) -> Boolean)? = null

    /** 是否正在播放/缓冲（playWhenReady，决定手机端是否进画中画） */
    var isPlayingProvider: (() -> Boolean)? = null

    /** 退后台暂停/回前台恢复（TV 与手机共用） */
    var pauseProvider: (() -> Unit)? = null
    var resumeProvider: (() -> Unit)? = null

    /** 打开文件选择器/分享面板时置 true，本次离开不进画中画 */
    var suppressPip: Boolean = false

    /** 外跳标记入口：设置页 suppressPip() 调用，见 AppState.markExternalUiOpened */
    fun markExternalUiOpened() { appState?.markExternalUiOpened() }

    /** 覆盖层（PIN/设置/搜索/弹窗）是否打开：TV/Phone UI 登记；
     * 媒体键换台前先查它，覆盖层打开时不换台（焦点交给弹窗内的控件） */
    var overlayOpenProvider: (() -> Boolean)? = null

    /** 是否因退后台被我们暂停（回前台据此恢复，用户手动暂停不误恢复） */
    private var pausedByBackground = false

    /** 当前 AppState（组合创建后登记）：退后台计时/媒体键/耳机广播都走它 */
    private var appState: AppState? = null

    /** 耳机拔出/蓝牙断开（音频变嘈杂）时暂停，避免外放扰民。
     * 耳机拔出只走这一路（MainActivity 统一处理）：SettingsUi/PhoneUi
     * 不再重复注册同一广播，避免一次拔出触发两次暂停/两次提示。 */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                appState?.onAudioBecomingNoisy()
            }
        }
    }

    var isTvDevice: Boolean = false
        private set

    /** 是否在画中画小窗（手机端据此只渲染播放画面，不挤整套界面） */
    var inPip by mutableStateOf(false)
        private set

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
    }

    fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                enterPictureInPictureMode(
                    PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 文件选择器/分享面板打开时不进画中画；缓冲中（playWhenReady）也进
        if (!isTvDevice && !suppressPip && isPlayingProvider?.invoke() == true) enterPip()
    }

    override fun onStop() {
        super.onStop()
        // 外跳（文件选择器/分享/浏览器）退后台：标记本次离开不计家长锁重锁计时
        if (suppressPip) appState?.markExternalUiOpened()
        // 退后台记录时刻（家长锁超时重新上锁用）；画中画小窗仍在看，不计超时
        appState?.onAppBackground(recordRelockTimer = !isInPictureInPictureMode)
        // 退后台暂停（画中画小窗中除外）；TV 同样暂停，不在后台继续出声/耗流量
        if (!isInPictureInPictureMode && isPlayingProvider?.invoke() == true) {
            pausedByBackground = true
            pauseProvider?.invoke()
        }
    }

    override fun onStart() {
        super.onStart()
        suppressPip = false // 回到前台清标记，下次离开恢复画中画判断
        // 回前台检查：退后台超 5 分钟家长锁重新上锁（正在播被锁频道会暂停弹 PIN）；
        // 发生了重新上锁时不自动恢复播放，等用户解锁
        val relocked = appState?.onAppForeground() ?: false
        if (pausedByBackground && !isInPictureInPictureMode) {
            pausedByBackground = false
            if (!relocked) resumeProvider?.invoke()
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(noisyReceiver) }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 耳机拔出广播（系统保护广播，NOT_EXPORTED 仍可收到系统发送）
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        // TV 版 / 手机版是两个独立 App，界面由 flavor 决定（AppFlavor.IS_TV）
        isTvDevice = AppFlavor.IS_TV

        if (isTvDevice) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            hideSystemBars()
        }

        setContent {
            YunmuTheme {
                val scope = rememberCoroutineScope()
                val state = remember { AppState(applicationContext, scope) }
                DisposableEffect(Unit) {
                    appState = state
                    // playWhenReady：缓冲中 isPlaying=false 但用户意图是播放，应进 PiP/退后台暂停
                    isPlayingProvider = { state.player.playWhenReady }
                    pauseProvider = { state.player.pause() }
                    resumeProvider = { state.player.play() }
                    onDispose {
                        if (appState === state) appState = null
                        isPlayingProvider = null
                        pauseProvider = null
                        resumeProvider = null
                        state.release()
                    }
                }
                LaunchedEffect(Unit) { state.refresh() }

                Box(Modifier.fillMaxSize().background(Yt.Bg)) {
                    if (isTvDevice) TvApp(state, this@MainActivity)
                    else PhoneApp(state, this@MainActivity, inPip = inPip)
                }
            }
        }
    }

    private fun hideSystemBars() {
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 音量键不拦截，交给系统/电视
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // 媒体键优先转播放器（遥控器/耳机/键盘媒体键），不依赖 UI 焦点；
            // 覆盖层打开时换台/快进快退键不消费，交给弹窗内的焦点控件
            // （播放/暂停键仍可操作，不影响弹窗内暂停需求）
            if (handleMediaKey(event)) return true
            val handled = keyHandler?.invoke(event) ?: false
            if (handled) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // dispatchKeyEvent 已先处理媒体键，这里兜底（理论上不会重复触发）
        if (event != null && handleMediaKey(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    /** 媒体键处理：播放/暂停/停止/上下台/快进快退；返回 true 表示已消费 */
    private fun handleMediaKey(event: KeyEvent): Boolean {
        // 覆盖层打开时，换台/快进快退键不抢：PIN/设置/搜索/弹窗内的方向键
        // 与确认键应由焦点系统处理，媒体键换台会误切频道
        if (overlayOpenProvider?.invoke() == true && event.keyCode in setOf(
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND
            )
        ) return false
        val state = appState ?: return false
        val player = state.player
        return when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK -> {
                state.togglePlayPause(); true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { player.play(); true }
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP -> { player.pause(); true }
            KeyEvent.KEYCODE_MEDIA_NEXT -> { state.stepChannel(1); true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { state.stepChannel(-1); true }
            // 快进/快退主要服务回看（直播 seek 能力由播放器决定，无效时无操作）
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seekForward(); true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { player.seekBack(); true }
            else -> false
        }
    }
}
