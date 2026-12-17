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

    /** 是否正在播放（决定手机端是否进画中画） */
    var isPlayingProvider: (() -> Boolean)? = null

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
        if (!isTvDevice && isPlayingProvider?.invoke() == true) enterPip()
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
                    isPlayingProvider = { state.player.isPlaying }
                    onDispose {
                        isPlayingProvider = null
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
