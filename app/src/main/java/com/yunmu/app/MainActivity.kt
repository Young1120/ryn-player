package com.yunmu.app

import android.app.PictureInPictureParams
import android.app.UiModeManager
import android.content.Context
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

    /** 是否因退后台被我们暂停（回前台据此恢复，用户手动暂停不误恢复） */
    private var pausedByBackground = false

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
        // 退后台暂停（画中画小窗中除外）；TV 同样暂停，不在后台继续出声/耗流量
        if (!isInPictureInPictureMode && isPlayingProvider?.invoke() == true) {
            pausedByBackground = true
            pauseProvider?.invoke()
        }
    }

    override fun onStart() {
        super.onStart()
        suppressPip = false // 回到前台清标记，下次离开恢复画中画判断
        if (pausedByBackground && !isInPictureInPictureMode) {
            pausedByBackground = false
            resumeProvider?.invoke()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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
                    // playWhenReady：缓冲中 isPlaying=false 但用户意图是播放，应进 PiP/退后台暂停
                    isPlayingProvider = { state.player.playWhenReady }
                    pauseProvider = { state.player.pause() }
                    resumeProvider = { state.player.play() }
                    onDispose {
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
            val handled = keyHandler?.invoke(event) ?: false
            if (handled) return true
        }
        return super.dispatchKeyEvent(event)
    }
}
