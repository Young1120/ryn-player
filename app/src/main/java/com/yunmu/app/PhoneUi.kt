package com.yunmu.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 手机端 UI v0.3.0（触摸，单屏优先）
 *
 * 结构：顶部贴边 16:9 播放区 + 当前频道信息条 + 下方标签页
 * （频道 | 节目单 | 收藏 | 设置）。浏览列表、切标签时播放不中断。
 * 播放区贴边而非圆角卡片：画面最大、手势区完整，信息条与列表用卡片分层。
 *
 * 全屏：右下全屏按钮、点按画面、横置手机三种进入；左上返回按钮、
 * 系统返回键、竖回手机三种退出，退出不重新加载。
 * 返回键层级：锁屏提示 → 频道列表/菜单 → 全屏 → 搜索 → 子标签 → 再按一次退出。
 */
private enum class PhoneTab(val label: String) {
    Channels("频道"), Schedule("节目单"), Favorites("收藏"), Settings("设置")
}

private enum class PhoneMenu { Aspect, Sleep, Line, Tracks }

/** 自绘图标（material-icons-core 没有的几个），24dp 网格 */
private object PhoneIcons {
    private fun icon(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Yt.DarkText)) { block() }
        }.build()

    val Fullscreen = icon("Fullscreen") {
        moveTo(7f, 14f); horizontalLineTo(5f); verticalLineTo(19f); horizontalLineTo(10f)
        verticalLineTo(17f); horizontalLineTo(7f); close()
        moveTo(5f, 10f); horizontalLineTo(7f); verticalLineTo(7f); horizontalLineTo(10f)
        verticalLineTo(5f); horizontalLineTo(5f); close()
        moveTo(17f, 17f); horizontalLineTo(14f); verticalLineTo(19f); horizontalLineTo(19f)
        verticalLineTo(14f); horizontalLineTo(17f); close()
        moveTo(14f, 5f); verticalLineTo(7f); horizontalLineTo(17f); verticalLineTo(10f)
        horizontalLineTo(19f); verticalLineTo(5f); close()
    }
    val FullscreenExit = icon("FullscreenExit") {
        moveTo(5f, 16f); horizontalLineTo(8f); verticalLineTo(19f); horizontalLineTo(10f)
        verticalLineTo(14f); horizontalLineTo(5f); close()
        moveTo(8f, 8f); horizontalLineTo(5f); verticalLineTo(10f); horizontalLineTo(10f)
        verticalLineTo(5f); horizontalLineTo(8f); close()
        moveTo(14f, 19f); horizontalLineTo(16f); verticalLineTo(16f); horizontalLineTo(19f)
        verticalLineTo(14f); horizontalLineTo(14f); close()
        moveTo(16f, 8f); verticalLineTo(5f); horizontalLineTo(14f); verticalLineTo(10f)
        horizontalLineTo(19f); verticalLineTo(8f); close()
    }
    val LockOpen = icon("LockOpen") {
        moveTo(18f, 8f); horizontalLineTo(17f); verticalLineTo(6f)
        curveTo(17f, 3.24f, 14.76f, 1f, 12f, 1f)
        curveTo(9.24f, 1f, 7f, 3.24f, 7f, 6f); horizontalLineTo(9f)
        curveTo(9f, 4.34f, 10.34f, 3f, 12f, 3f)
        curveTo(13.66f, 3f, 15f, 4.34f, 15f, 6f); verticalLineTo(8f)
        horizontalLineTo(6f); curveTo(4.9f, 8f, 4f, 8.9f, 4f, 10f)
        verticalLineTo(20f); curveTo(4f, 21.1f, 4.9f, 22f, 6f, 22f)
        horizontalLineTo(18f); curveTo(19.1f, 22f, 20f, 21.1f, 20f, 20f)
        verticalLineTo(10f); curveTo(20f, 8.9f, 19.1f, 8f, 18f, 8f); close()
        moveTo(12f, 17f); curveTo(10.9f, 17f, 10f, 16.1f, 10f, 15f)
        curveTo(10f, 13.9f, 10.9f, 13f, 12f, 13f)
        curveTo(13.1f, 13f, 14f, 13.9f, 14f, 15f)
        curveTo(14f, 16.1f, 13.1f, 17f, 12f, 17f); close()
    }
    val SleepTimer = icon("SleepTimer") {
        // 时钟外圈（双圆反向绕行形成圆环）
        moveTo(12f, 2f); arcTo(10f, 10f, 0f, true, true, 12f, 22f)
        arcTo(10f, 10f, 0f, true, true, 12f, 2f); close()
        moveTo(12f, 4.2f); arcTo(7.8f, 7.8f, 0f, true, false, 12f, 19.8f)
        arcTo(7.8f, 7.8f, 0f, true, false, 12f, 4.2f); close()
        // 时针 / 分针
        moveTo(11.1f, 7f); horizontalLineTo(12.9f); verticalLineTo(12.9f)
        horizontalLineTo(11.1f); close()
        moveTo(12f, 11.1f); horizontalLineTo(16.2f); verticalLineTo(12.9f)
        horizontalLineTo(12f); close()
    }
    val SwapBack = icon("SwapBack") {
        moveTo(6.99f, 11f); lineTo(3f, 15f); lineTo(6.99f, 19f); verticalLineTo(16f)
        horizontalLineTo(14f); verticalLineTo(14f); horizontalLineTo(6.99f); close()
        moveTo(21f, 9f); lineTo(17.01f, 5f); verticalLineTo(8f); horizontalLineTo(10f)
        verticalLineTo(10f); horizontalLineTo(17.01f); verticalLineTo(13f); close()
    }
    val AspectRatio = icon("AspectRatio") {
        moveTo(2f, 5f); horizontalLineTo(22f); verticalLineTo(19f); horizontalLineTo(2f); close()
        moveTo(4f, 7f); verticalLineTo(17f); horizontalLineTo(20f); verticalLineTo(7f); close()
        moveTo(7.5f, 9.5f); horizontalLineTo(16.5f); verticalLineTo(14.5f)
        horizontalLineTo(7.5f); close()
    }
    val Volume = icon("Volume") {
        moveTo(3f, 9f); verticalLineTo(15f); horizontalLineTo(7f); lineTo(12f, 20f)
        verticalLineTo(4f); lineTo(7f, 9f); close()
        moveTo(16.5f, 12f); curveTo(16.5f, 10.23f, 15.48f, 8.71f, 14f, 7.97f)
        verticalLineTo(16.02f); curveTo(15.48f, 15.29f, 16.5f, 13.77f, 16.5f, 12f); close()
        moveTo(14f, 3.23f); verticalLineTo(5.29f)
        curveTo(16.89f, 6.15f, 19f, 8.83f, 19f, 12f)
        curveTo(19f, 15.17f, 16.89f, 17.85f, 14f, 18.71f)
        verticalLineTo(20.77f); curveTo(18.01f, 19.86f, 21f, 16.28f, 21f, 12f)
        curveTo(21f, 7.72f, 18.01f, 4.14f, 14f, 3.23f); close()
    }
    val Brightness = icon("Brightness") {
        moveTo(12f, 8.6f); arcTo(3.4f, 3.4f, 0f, true, true, 12f, 15.4f)
        arcTo(3.4f, 3.4f, 0f, true, true, 12f, 8.6f); close()
        // 八向光线
        moveTo(11f, 1.5f); horizontalLineTo(13f); verticalLineTo(4.5f); horizontalLineTo(11f); close()
        moveTo(11f, 19.5f); horizontalLineTo(13f); verticalLineTo(22.5f); horizontalLineTo(11f); close()
        moveTo(1.5f, 11f); horizontalLineTo(4.5f); verticalLineTo(13f); horizontalLineTo(1.5f); close()
        moveTo(19.5f, 11f); horizontalLineTo(22.5f); verticalLineTo(13f); horizontalLineTo(19.5f); close()
        moveTo(4.2f, 5.6f); lineTo(5.6f, 4.2f); lineTo(7.7f, 6.3f); lineTo(6.3f, 7.7f); close()
        moveTo(16.3f, 17.7f); lineTo(17.7f, 16.3f); lineTo(19.8f, 18.4f); lineTo(18.4f, 19.8f); close()
        moveTo(17.7f, 7.7f); lineTo(16.3f, 6.3f); lineTo(18.4f, 4.2f); lineTo(19.8f, 5.6f); close()
        moveTo(6.3f, 16.3f); lineTo(7.7f, 17.7f); lineTo(5.6f, 19.8f); lineTo(4.2f, 18.4f); close()
    }
    val VolumeOff = icon("VolumeOff") {
        moveTo(3f, 9f); verticalLineTo(15f); horizontalLineTo(7f); lineTo(12f, 20f)
        verticalLineTo(4f); lineTo(7f, 9f); close()
        moveTo(16f, 9f); lineTo(21f, 14f); lineTo(19.6f, 15.4f); lineTo(14.6f, 10.4f); close()
        moveTo(21f, 9f); lineTo(16f, 14f); lineTo(17.4f, 15.4f); lineTo(22.4f, 10.4f); close()
    }
    val Share = icon("Share") {
        moveTo(18f, 16.1f); curveTo(17.2f, 16.1f, 16.5f, 16.4f, 15.9f, 16.9f)
        lineTo(8.9f, 12.7f); curveTo(9f, 12.5f, 9f, 12.2f, 9f, 12f)
        curveTo(9f, 11.8f, 9f, 11.5f, 8.9f, 11.3f); lineTo(15.9f, 7.1f)
        curveTo(16.5f, 7.6f, 17.2f, 7.9f, 18f, 7.9f)
        curveTo(19.7f, 7.9f, 21f, 6.6f, 21f, 5f); curveTo(21f, 3.4f, 19.7f, 2.1f, 18f, 2.1f)
        curveTo(16.3f, 2.1f, 15f, 3.4f, 15f, 5f); curveTo(15f, 5.2f, 15f, 5.5f, 15.1f, 5.7f)
        lineTo(8.1f, 9.9f); curveTo(7.5f, 9.4f, 6.8f, 9.1f, 6f, 9.1f)
        curveTo(4.3f, 9.1f, 3f, 10.4f, 3f, 12f); curveTo(3f, 13.6f, 4.3f, 14.9f, 6f, 14.9f)
        curveTo(6.8f, 14.9f, 7.5f, 14.6f, 8.1f, 14.1f); lineTo(15.1f, 18.3f)
        curveTo(15f, 18.5f, 15f, 18.8f, 15f, 19f); curveTo(15f, 20.6f, 16.3f, 21.9f, 18f, 21.9f)
        curveTo(19.7f, 21.9f, 21f, 20.6f, 21f, 19f); curveTo(21f, 17.4f, 19.7f, 16.1f, 18f, 16.1f); close()
    }
    val Camera = icon("Camera") {
        moveTo(12f, 15.2f); curveTo(13.8f, 15.2f, 15.2f, 13.8f, 15.2f, 12f)
        curveTo(15.2f, 10.2f, 13.8f, 8.8f, 12f, 8.8f); curveTo(10.2f, 8.8f, 8.8f, 10.2f, 8.8f, 12f)
        curveTo(8.8f, 13.8f, 10.2f, 15.2f, 12f, 15.2f); close()
        moveTo(9f, 2f); lineTo(7.2f, 4.5f); horizontalLineTo(4f)
        curveTo(2.9f, 4.5f, 2f, 5.4f, 2f, 6.5f); verticalLineTo(18f)
        curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f); horizontalLineTo(20f)
        curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f); verticalLineTo(6.5f)
        curveTo(22f, 5.4f, 21.1f, 4.5f, 20f, 4.5f); horizontalLineTo(16.8f); lineTo(15f, 2f); close()
        moveTo(12f, 17f); curveTo(9.2f, 17f, 7f, 14.8f, 7f, 12f)
        curveTo(7f, 9.2f, 9.2f, 7f, 12f, 7f); curveTo(14.8f, 7f, 17f, 9.2f, 17f, 12f)
        curveTo(17f, 14.8f, 14.8f, 17f, 12f, 17f); close()
    }
    val GridView = icon("GridView") {
        moveTo(3f, 3f); horizontalLineTo(11f); verticalLineTo(11f); horizontalLineTo(3f); close()
        moveTo(13f, 3f); horizontalLineTo(21f); verticalLineTo(11f); horizontalLineTo(13f); close()
        moveTo(3f, 13f); horizontalLineTo(11f); verticalLineTo(21f); horizontalLineTo(3f); close()
        moveTo(13f, 13f); horizontalLineTo(21f); verticalLineTo(21f); horizontalLineTo(13f); close()
    }
    val SortByName = icon("SortByName") {
        moveTo(3f, 6f); horizontalLineTo(13f); verticalLineTo(8f); horizontalLineTo(3f); close()
        moveTo(3f, 11f); horizontalLineTo(10f); verticalLineTo(13f); horizontalLineTo(3f); close()
        moveTo(3f, 16f); horizontalLineTo(7f); verticalLineTo(18f); horizontalLineTo(3f); close()
        moveTo(15f, 10f); lineTo(20f, 15f); lineTo(18.6f, 16.4f); lineTo(13.6f, 11.4f); close()
        moveTo(20f, 10f); lineTo(15f, 15f); lineTo(16.4f, 16.4f); lineTo(21.4f, 11.4f); close()
    }
    val Locate = icon("Locate") {
        moveTo(12f, 2f); horizontalLineTo(14f); verticalLineTo(5f); horizontalLineTo(12f); close()
        moveTo(12f, 19f); horizontalLineTo(14f); verticalLineTo(22f); horizontalLineTo(12f); close()
        moveTo(2f, 11f); horizontalLineTo(5f); verticalLineTo(13f); horizontalLineTo(2f); close()
        moveTo(19f, 11f); horizontalLineTo(22f); verticalLineTo(13f); horizontalLineTo(19f); close()
        moveTo(12f, 7f); arcTo(5f, 5f, 0f, true, true, 12f, 17f)
        arcTo(5f, 5f, 0f, true, true, 12f, 7f); close()
        moveTo(12f, 9.5f); arcTo(2.5f, 2.5f, 0f, true, false, 12f, 14.5f)
        arcTo(2.5f, 2.5f, 0f, true, false, 12f, 9.5f); close()
    }
}


/** 长频道名跑马灯（信息条/全屏等单处展示用；列表行改两行换行，避免整表动画耗电） */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MarqueeChannelName(
    text: String,
    color: Color,
    fontSize: Int,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Bold
) {
    Text(
        text, color = color, fontSize = fontSize.sp, fontWeight = fontWeight,
        maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
        modifier = modifier.basicMarquee(iterations = Int.MAX_VALUE)
    )
}

/**
 * 手机 PIN 输入弹窗：打开即自动聚焦并弹数字键盘，输满 4 位自动校验。
 * onPin 返回 null 表示成功（调用方关弹窗），返回文案则显示并清空重输。
 */
@Composable
private fun PhonePinDialog(
    title: String,
    subtitle: String,
    onCancel: () -> Unit,
    onPin: (String) -> String?
) {
    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val pinFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        // 等弹窗完成首帧再请求焦点，否则请求会落空
        delay(80)
        runCatching { pinFocus.requestFocus() }
        keyboard?.show()
    }
    BackHandler { onCancel() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = 340.dp)
                .clip(RoundedCornerShape(26.dp)).background(Yt.Panel)
                .border(1.dp, Yt.Outline, RoundedCornerShape(26.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = Yt.Accent,
                modifier = Modifier.size(34.dp))
            Text(title, color = Yt.TextMain, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Yt.TextSub, fontSize = 14.sp, lineHeight = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i ->
                    Box(
                        Modifier.size(20.dp).clip(RoundedCornerShape(10.dp))
                            .background(
                                if (i < entered.length) Yt.Accent
                                else Yt.Outline.copy(alpha = 0.45f)
                            )
                    )
                }
            }
            error?.let {
                Text(it, color = Yt.Error, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedTextField(
                value = entered,
                onValueChange = { value ->
                    val digits = value.filter { it.isDigit() }.take(4)
                    error = null
                    entered = digits
                    if (digits.length == 4) {
                        val err = onPin(digits)
                        if (err != null) { error = err; entered = "" }
                    }
                },
                label = { Text("4 位数字 PIN") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Yt.Accent,
                    unfocusedBorderColor = Yt.Outline,
                    focusedTextColor = Yt.TextMain,
                    unfocusedTextColor = Yt.TextMain,
                    cursorColor = Yt.Accent,
                    focusedContainerColor = Yt.Card,
                    unfocusedContainerColor = Yt.Card
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(pinFocus)
            )
            Row(
                Modifier.clip(RoundedCornerShape(12.dp)).background(Yt.BtnBg)
                    .border(1.dp, Yt.BtnBorder, RoundedCornerShape(12.dp))
                    .clickable { onCancel() }
                    .padding(horizontal = 22.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, tint = Yt.BtnText)
                Text("取消", color = Yt.BtnText, fontSize = 16.sp)
            }
        }
    }
}

/** 毫秒格式化为 分:秒 / 时:分:秒（回看进度用） */
private fun fmtDurationMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val sec = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/**
 * 回看拖动条：轮询播放位置，拖动时本地预览、松手才 seek；
 * 源不可 seek 时拖完明说不支持，不假装能拖。
 */
@Composable
private fun CatchupSeekBar(
    state: AppState,
    onToast: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    dark: Boolean = false
) {
    // hooks 全部在条件返回之前，避免回看开关时槽位错位
    val programme = state.catchupProgramme
    var positionMs by remember(programme?.startMs) { mutableLongStateOf(0L) }
    var durationMs by remember(programme?.startMs) {
        mutableLongStateOf(
            programme?.let { (it.stopMs - it.startMs).coerceAtLeast(0L) } ?: 0L
        )
    }
    var seekable by remember(programme?.startMs) { mutableStateOf(false) }
    var dragFraction by remember(programme?.startMs) { mutableStateOf<Float?>(null) }
    LaunchedEffect(programme?.startMs, state.playEvent) {
        if (programme == null) return@LaunchedEffect
        while (state.isCatchup) {
            runCatching {
                positionMs = state.player.currentPosition.coerceAtLeast(0L)
                val d = state.player.duration
                if (d > 0L) durationMs = d
                seekable = state.player.isCurrentMediaItemSeekable && durationMs > 0L
            }
            delay(500)
        }
    }
    if (programme == null) return
    val fraction = dragFraction
        ?: if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val labelColor = if (dark) Yt.OnDark else Yt.TextSub
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(fmtDurationMs((fraction * durationMs).toLong()),
                color = labelColor, fontSize = 12.sp)
            Slider(
                value = fraction,
                onValueChange = { dragFraction = it },
                onValueChangeFinished = {
                    val target = dragFraction
                    dragFraction = null
                    if (target != null && durationMs > 0L) {
                        if (seekable) {
                            runCatching {
                                state.player.seekTo((target * durationMs).toLong())
                                if (!state.player.playWhenReady) state.player.play()
                            }.onFailure { onToast("拖动失败，此回看源可能不支持定位") }
                        } else {
                            onToast("此回看源不支持拖动定位")
                        }
                    }
                },
                enabled = durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = Yt.Accent,
                    activeTrackColor = Yt.Accent,
                    inactiveTrackColor = Yt.Outline.copy(alpha = 0.5f)
                ),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
            )
            Text(fmtDurationMs(durationMs), color = labelColor, fontSize = 12.sp)
        }
        if (!seekable && durationMs > 0L) {
            Text("此回看源不支持拖动定位", color = labelColor, fontSize = 11.sp)
        }
    }
}

@Composable
fun PhoneApp(state: AppState, activity: MainActivity, inPip: Boolean = false) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // 关键 UI 状态用 rememberSaveable：旋转/进程重建后标签、分组、搜索不丢
    var tab by rememberSaveable { mutableStateOf(PhoneTab.Channels) }
    var group by rememberSaveable { mutableStateOf("全部") }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // 焦点恢复锚点：覆盖层/列表/菜单关闭后把焦点还给触发按钮（键盘/无障碍）
    val searchButtonFocus = remember { FocusRequester() }
    val fsListButtonFocus = remember { FocusRequester() }
    val sleepButtonFocus = remember { FocusRequester() }
    val aspectButtonFocus = remember { FocusRequester() }
    val tracksButtonFocus = remember { FocusRequester() }
    val lineButtonFocus = remember { FocusRequester() }
    val settingsTabFocus = remember { FocusRequester() }

    var fullscreen by remember { mutableStateOf(false) }
    var autoFullscreenSuppressed by remember { mutableStateOf(false) }
    var showFsControls by remember { mutableStateOf(true) }
    var controlsTick by remember { mutableIntStateOf(0) }
    var fsListOpen by remember { mutableStateOf(false) }
    var locked by remember { mutableStateOf(false) }
    var showUnlock by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<PhoneMenu?>(null) }
    var resizeMode by rememberSaveable { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }

    var showLockPin by remember { mutableStateOf(false) }
    var showSettingsPin by remember { mutableStateOf(false) }
    // 设置标签家长锁门控：锁定且本次未解锁时先输 PIN
    fun requestTab(item: PhoneTab) {
        if (item == PhoneTab.Settings && state.pinEnabled &&
            state.lockSettingsEnabled && !state.sessionUnlocked
        ) {
            showSettingsPin = true
        } else {
            tab = item
        }
    }
    var toast by remember { mutableStateOf<String?>(null) }
    var toastTick by remember { mutableIntStateOf(0) }
    fun showToast(text: String) { toast = text; toastTick++ }
    // 家长锁拦截：数据层触发 lockRequestEvent 时弹 PIN
    LaunchedEffect(state.lockRequestEvent) {
        if (state.lockRequestEvent > 0) showLockPin = true
    }
    LaunchedEffect(toastTick) {
        if (toast != null) { delay(1900); toast = null }
    }
    // 自动切换线路提示
    LaunchedEffect(state.noticeEvent) {
        if (state.noticeEvent > 0) state.switchNotice?.let { showToast(it) }
    }
    // 焦点恢复：搜索/全屏列表/菜单由开到关时，焦点回到各自触发按钮
    var wasSearchOpen by remember { mutableStateOf(false) }
    LaunchedEffect(searchOpen) {
        if (wasSearchOpen && !searchOpen && !fullscreen) {
            delay(60)
            runCatching { searchButtonFocus.requestFocus() }
        }
        wasSearchOpen = searchOpen
    }
    var wasFsListOpen by remember { mutableStateOf(false) }
    LaunchedEffect(fsListOpen) {
        if (wasFsListOpen && !fsListOpen && fullscreen) {
            delay(60)
            runCatching { fsListButtonFocus.requestFocus() }
        }
        wasFsListOpen = fsListOpen
    }
    var lastMenu by remember { mutableStateOf<PhoneMenu?>(null) }
    LaunchedEffect(menu) {
        val closed = lastMenu
        if (closed != null && menu == null && fullscreen) {
            delay(60)
            runCatching {
                when (closed) {
                    PhoneMenu.Sleep -> sleepButtonFocus
                    PhoneMenu.Aspect -> aspectButtonFocus
                    PhoneMenu.Tracks -> tracksButtonFocus
                    PhoneMenu.Line -> lineButtonFocus
                }.requestFocus()
            }
        }
        if (menu != null) lastMenu = menu
    }
    var wasSettingsPin by remember { mutableStateOf(false) }
    LaunchedEffect(showSettingsPin) {
        if (wasSettingsPin && !showSettingsPin && !fullscreen) {
            delay(60)
            runCatching { settingsTabFocus.requestFocus() }
        }
        wasSettingsPin = showSettingsPin
    }
    // 覆盖层状态登记给 MainActivity：媒体键换台前查它（PIN/设置/搜索/
    // 全屏列表/菜单/锁屏提示打开时不换台）
    DisposableEffect(showLockPin, showSettingsPin, menu, searchOpen, fsListOpen, showUnlock) {
        activity.overlayOpenProvider = {
            showLockPin || showSettingsPin || menu != null || searchOpen ||
                fsListOpen || showUnlock
        }
        onDispose { activity.overlayOpenProvider = null }
    }
    // 耳机拔出只走 MainActivity 一路广播（AppState.onAudioBecomingNoisy），
    // 此处不再重复注册，防一次拔出触发两次暂停/两次提示
    // 回看播完提示：监听 STATE_ENDED，仅回看时弹（直播结束不打扰）
    var catchupEnded by remember { mutableStateOf(false) }
    DisposableEffect(state.player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && state.isCatchup) {
                    catchupEnded = true
                    showToast("回看已播完")
                }
            }
        }
        state.player.addListener(listener)
        onDispose { state.player.removeListener(listener) }
    }
    LaunchedEffect(state.isCatchup) { if (!state.isCatchup) catchupEnded = false }

    // 静音 / 截图 / 分享（信息条实用按钮）
    val scope = rememberCoroutineScope()
    var muted by rememberSaveable { mutableStateOf(false) }
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    fun toggleMute() {
        muted = !muted
        state.player.volume = if (muted) 0f else 1f
        showToast(if (muted) "已静音" else "已恢复声音")
    }
    // 音量手势自动取消静音，避免调了系统音量仍无声
    fun unmuteForVolumeGesture() {
        if (muted) {
            muted = false
            state.player.volume = 1f
        }
    }
    fun shareChannel() {
        val ch = state.currentChannel
        if (ch == null) { showToast("还没有正在播放的频道"); return }
        val nowTitle = state.epg?.nowNext(ch)?.first?.title
        val text = buildString {
            append("云幕直播正在看：")
            append(ch.name)
            if (!nowTitle.isNullOrBlank()) append(" · $nowTitle")
        }
        activity.suppressPip = true // 打开分享面板不进画中画
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            activity.startActivity(Intent.createChooser(intent, "分享频道"))
        }.onFailure { showToast("分享失败") }
    }
    var capturingScreenshot by remember { mutableStateOf(false) }
    fun captureScreenshot() {
        if (capturingScreenshot) return // 防重入：连点不并发截多张
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            showToast("截图保存到相册需 Android 10 以上")
            return
        }
        val view = playerView
        if (view == null || view.width <= 0 || view.height <= 0) {
            showToast("画面还没准备好，稍后再截")
            return
        }
        capturingScreenshot = true
        val bitmap = try {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            // OOM 是 Error 不是 Exception，漏捕会直接崩；提示后放弃本次截图
            capturingScreenshot = false
            showToast("内存不足，截图失败")
            return
        } catch (_: Exception) {
            capturingScreenshot = false
            showToast("截图失败")
            return
        }
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
        try {
        PixelCopy.request(activity.window, rect, bitmap, { result ->
            if (result != PixelCopy.SUCCESS) {
                bitmap.recycle() // 失败也回收，不留大图占内存
                capturingScreenshot = false
                showToast("截图失败")
                return@request
            }
            // 压缩+写相册走 IO 线程，不卡主线程；失败删掉半成品 uri 并清 IS_PENDING
            scope.launch {
                var uri: android.net.Uri? = null
                try {
                    withContext(Dispatchers.IO) {
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME,
                                "yunmu_${System.currentTimeMillis()}.png")
                            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/YunmuLive")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        uri = activity.contentResolver.insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                        ) ?: error("insert failed")
                        activity.contentResolver.openOutputStream(uri!!)?.use { out ->
                            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                                error("compress failed")
                            }
                        } ?: error("open failed")
                        values.clear()
                        values.put(MediaStore.Images.Media.IS_PENDING, 0)
                        activity.contentResolver.update(uri!!, values, null, null)
                    }
                    showToast("截图已保存到相册 Pictures/YunmuLive")
                } catch (_: OutOfMemoryError) {
                    uri?.let { u ->
                        runCatching { activity.contentResolver.delete(u, null, null) }
                    }
                    showToast("内存不足，截图保存失败")
                } catch (_: Exception) {
                    uri?.let { u ->
                        runCatching { activity.contentResolver.delete(u, null, null) }
                    }
                    showToast("截图保存失败")
                } finally {
                    // 无论成败/OOM 都回收大图并解除防重入
                    if (!bitmap.isRecycled) bitmap.recycle()
                    capturingScreenshot = false
                }
            }
        }, Handler(Looper.getMainLooper()))
        } catch (_: OutOfMemoryError) {
            if (!bitmap.isRecycled) bitmap.recycle()
            capturingScreenshot = false
            showToast("内存不足，截图失败")
        } catch (_: Exception) {
            if (!bitmap.isRecycled) bitmap.recycle()
            capturingScreenshot = false
            showToast("截图失败")
        }
    }

    // 回切上一频道：记频道 key 不记下标，刷新重排后按 key 重新找位置
    var previousChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    var lastChannelKey by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.currentChannel?.key) {
        val curKey = state.currentChannel?.key
        if (curKey != null && curKey != lastChannelKey) {
            if (lastChannelKey != null) previousChannelKey = lastChannelKey
            lastChannelKey = curKey
        }
    }
    fun swapBack() {
        val key = previousChannelKey
        if (key == null) {
            showToast("还没有上一个频道")
            return
        }
        val idx = state.channels.indexOfFirst { it.key == key }
        when {
            idx < 0 -> showToast("上一个频道已不在当前订阅源中")
            idx == state.currentIndex -> showToast("还没有上一个频道")
            else -> state.playChannelAt(idx)
        }
    }

    // 睡眠定时
    var sleepDeadline by rememberSaveable { mutableLongStateOf(0L) }
    var sleepTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(sleepDeadline) {
        if (sleepDeadline > 0L) {
            while (true) {
                val remain = sleepDeadline - System.currentTimeMillis()
                if (remain <= 0) break
                sleepTick++
                delay(minOf(remain, 20_000L))
            }
            sleepDeadline = 0L
            state.player.pause()
            showToast("睡眠定时到，已暂停播放")
        }
    }
    // sleepTick 每 20 秒递增并作为键读取，剩余分钟随之刷新（只写不读不会重组）
    val sleepRemainMin = remember(sleepDeadline, sleepTick) {
        if (sleepDeadline > 0L) {
            ((sleepDeadline - System.currentTimeMillis()) / 60_000L).toInt().coerceAtLeast(0) + 1
        } else 0
    }

    fun enterFullscreen() {
        fullscreen = true
        showFsControls = true
        controlsTick++
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }
    fun exitFullscreen() {
        fullscreen = false
        fsListOpen = false
        locked = false
        showUnlock = false
        // 仍横置时退出全屏后不再自动重进，直到竖回一次
        autoFullscreenSuppressed = isLandscape
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    // 横置自动全屏 / 竖回退出全屏（画中画期间不触发，避免小窗状态被全屏逻辑改乱）
    LaunchedEffect(isLandscape, inPip) {
        if (inPip) return@LaunchedEffect
        if (isLandscape) {
            if (!fullscreen && !autoFullscreenSuppressed) enterFullscreen()
        } else {
            autoFullscreenSuppressed = false
            if (fullscreen) {
                fullscreen = false
                fsListOpen = false
                locked = false
                showUnlock = false
            }
            if (activity.requestedOrientation ==
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            ) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    // 系统栏：全屏隐藏，单屏显示
    LaunchedEffect(fullscreen) {
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(activity.window, false)
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            // 单屏奶油浅色底用深色系统栏图标；全屏深色视频底用浅色图标
            controller.isAppearanceLightStatusBars = !fullscreen
            controller.isAppearanceLightNavigationBars = !fullscreen
            if (fullscreen) {
                controller.hide(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 全屏控制层 3 秒无操作自动隐藏（列表/菜单打开时不隐藏）
    LaunchedEffect(fullscreen, showFsControls, controlsTick, fsListOpen, menu, locked) {
        if (fullscreen && showFsControls && !fsListOpen && menu == null && !locked) {
            delay(3000)
            showFsControls = false
        }
    }

    // 返回键层级：锁屏 → 列表/菜单 → 全屏 → 搜索 → 子标签 → 再按一次退出
    var lastBackAt by remember { mutableLongStateOf(0L) }
    BackHandler {
        when {
            showLockPin -> showLockPin = false
            showSettingsPin -> showSettingsPin = false
            locked -> { showUnlock = true; showToast("已锁屏，点解锁按钮解除") }
            fsListOpen -> fsListOpen = false
            menu != null -> menu = null
            fullscreen -> exitFullscreen()
            searchOpen -> { searchOpen = false; query = "" }
            tab != PhoneTab.Channels -> tab = PhoneTab.Channels
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackAt < 2000) activity.finish()
                else {
                    lastBackAt = now
                    showToast("再按一次退出云幕直播")
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Yt.Bg)) {
        if (inPip) {
            // 画中画小窗只渲染播放画面，整套界面不挤进小窗
            PlayerSurface(state.player, Modifier.fillMaxSize(), resizeMode) { playerView = it }
        } else if (fullscreen) {
            PhoneFullscreen(
                state = state,
                activity = activity,
                resizeMode = resizeMode,
                showControls = showFsControls,
                locked = locked,
                showUnlock = showUnlock,
                listOpen = fsListOpen,
                group = group,
                sleepRemainMin = sleepRemainMin,
                gesturesEnabled = menu == null,
                onPlayerView = { playerView = it },
                onGroupChange = { group = it },
                onTapScreen = {
                    if (locked) showUnlock = !showUnlock
                    else { showFsControls = !showFsControls; controlsTick++ }
                },
                onInteract = { controlsTick++ },
                onExit = { exitFullscreen() },
                onSwapBack = { swapBack() },
                onOpenList = { fsListOpen = true },
                onCloseList = { fsListOpen = false; showFsControls = true; controlsTick++ },
                onToast = { showToast(it) },
                onLock = { locked = true; showUnlock = false; showFsControls = false },
                onUnlock = { locked = false; showUnlock = false; showFsControls = true; controlsTick++ },
                onMenu = { menu = it },
                onVolumeGesture = { unmuteForVolumeGesture() },
                listButtonFocus = fsListButtonFocus,
                sleepButtonFocus = sleepButtonFocus,
                aspectButtonFocus = aspectButtonFocus,
                tracksButtonFocus = tracksButtonFocus,
                lineButtonFocus = lineButtonFocus
            )
        } else {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                // 品牌栏：搜索常驻入口 + 睡眠定时 + 刷新
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            Brush.horizontalGradient(
                                listOf(Yt.Surface, Yt.Bg)
                            )
                        )
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(YtIcons.LiveTv, contentDescription = null, tint = Yt.Accent,
                        modifier = Modifier.size(28.dp))
                    Spacer(Modifier.width(9.dp))
                    Text("云幕直播", color = Yt.TextMain, fontSize = 22.sp,
                        fontWeight = FontWeight.Bold)
                    if (sleepRemainMin > 0) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "睡眠 ${sleepRemainMin} 分钟",
                            color = Yt.BtnText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                .background(Yt.Accent.copy(alpha = 0.14f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(rememberClockText(withDate = false), color = Yt.TextSub, fontSize = 15.sp)
                    YtIconButton(
                        onClick = {
                            tab = PhoneTab.Channels
                            searchOpen = true
                        },
                        modifier = Modifier.focusRequester(searchButtonFocus)
                    ) {
                        Icon(Icons.Filled.Search, contentDescription = "搜索频道", tint = Yt.TextSub)
                    }
                }

                if (isLandscape) {
                    // 横屏单屏（手动退出全屏后）：左播放+信息，右标签页。
                    // 播放区按可用高度封顶给信息条留位，左栏再兜底可滚动，
                    // 刷新/静音/分享/截图一行不会落到屏外。
                    BoxWithConstraints(Modifier.weight(1f)) {
                        val leftWidth = maxWidth * (1.15f / 2.15f)
                        val playerHeight = minOf(
                            leftWidth * 9f / 16f,
                            (maxHeight - 148.dp).coerceAtLeast(110.dp)
                        )
                        Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier.weight(1.15f).fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                        ) {
                            PhonePlayerArea(
                                state, activity, resizeMode,
                                gesturesEnabled = menu == null,
                                onPlayerView = { playerView = it },
                                onEnterFullscreen = { enterFullscreen() },
                                onVolumeGesture = { unmuteForVolumeGesture() },
                                modifier = Modifier.fillMaxWidth().height(playerHeight)
                            )
                            PhoneInfoBar(
                                state, muted, { toggleMute() }, { shareChannel() },
                                { captureScreenshot() }, compact = true,
                                onToast = { showToast(it) }
                            )
                        }
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            PhoneTabBar(tab, settingsTabFocus) { requestTab(it) }
                            Box(Modifier.weight(1f)) {
                                PhoneTabContent(
                                    state, tab, group, query, searchOpen,
                                    onGroupChange = { group = it },
                                    onQueryChange = { query = it },
                                    onCloseSearch = { searchOpen = false; query = "" },
                                    onToast = { showToast(it) },
                                    onTabChange = { requestTab(it) }
                                )
                            }
                        }
                        }
                    }
                } else {
                    PhonePlayerArea(
                        state, activity, resizeMode,
                        gesturesEnabled = menu == null,
                        onPlayerView = { playerView = it },
                        onEnterFullscreen = { enterFullscreen() },
                        onVolumeGesture = { unmuteForVolumeGesture() },
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                    )
                    PhoneInfoBar(state, muted, { toggleMute() }, { shareChannel() }, { captureScreenshot() },
                        onToast = { showToast(it) })
                    PhoneTabBar(tab, settingsTabFocus) { requestTab(it) }
                    Box(Modifier.weight(1f).navigationBarsPadding()) {
                        PhoneTabContent(
                            state, tab, group, query, searchOpen,
                            onGroupChange = { group = it },
                            onQueryChange = { query = it },
                            onCloseSearch = { searchOpen = false; query = "" },
                            onToast = { showToast(it) },
                            onTabChange = { requestTab(it) }
                        )
                    }
                }
            }
        }

        // 菜单层（画面比例 / 睡眠定时 / 线路选择），单屏与全屏共用
        if (!inPip) menu?.let { m ->
            PhoneMenuSheet(
                menu = m,
                state = state,
                resizeMode = resizeMode,
                sleepRemainMin = sleepRemainMin,
                onDismiss = { menu = null },
                onToast = { showToast(it) },
                onResizeMode = { resizeMode = it; menu = null; controlsTick++ },
                onSleep = { minutes ->
                    sleepDeadline = if (minutes <= 0) 0L
                    else System.currentTimeMillis() + minutes * 60_000L
                    menu = null
                    controlsTick++
                    showToast(
                        if (minutes <= 0) "睡眠定时已关闭"
                        else "将在 $minutes 分钟后暂停播放"
                    )
                },
                onLine = { line ->
                    // 点击前校验线路仍存在（菜单打开期间源可能已刷新）
                    val lines = state.currentChannel?.lines
                    if (lines == null || line !in lines.indices) {
                        showToast("线路已变化，请重新打开选择")
                        menu = null
                        return@PhoneMenuSheet
                    }
                    state.playLine(state.currentIndex, line)
                    menu = null
                    controlsTick++
                }
            )
        }

        // 家长锁 PIN：锁定频道拦截
        if (showLockPin) {
            PhonePinDialog(
                title = "家长锁",
                subtitle = state.pendingLockChannel?.let {
                    "「${it.name}」已锁定，请输入 PIN 解锁播放。"
                } ?: "请输入 PIN 解锁播放。",
                onCancel = { showLockPin = false; state.cancelPendingLock() },
                onPin = { pin ->
                    if (state.verifyPin(pin)) {
                        showLockPin = false
                        state.unlockAndPlayPending()
                        null
                    } else {
                        state.pinLockRemainingSec().takeIf { it > 0 }?.let { "尝试次数过多，请 $it 秒后再试" } ?: "PIN 不正确，请重试"
                    }
                }
            )
        }
        // 家长锁 PIN：设置标签门控
        if (showSettingsPin) {
            PhonePinDialog(
                title = "家长锁",
                subtitle = "设置页已锁定，请输入 PIN 进入设置。",
                onCancel = { showSettingsPin = false },
                onPin = { pin ->
                    if (state.verifyPin(pin)) {
                        showSettingsPin = false
                        tab = PhoneTab.Settings
                        null
                    } else {
                        state.pinLockRemainingSec().takeIf { it > 0 }?.let { "尝试次数过多，请 $it 秒后再试" } ?: "PIN 不正确，请重试"
                    }
                }
            )
        }

        // 回看播完：重播或返回直播，不自动切台打扰
        if (catchupEnded && state.isCatchup) {
            Box(
                Modifier.fillMaxSize().background(Yt.ScrimMedium)
                    .clickable { catchupEnded = false },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.widthIn(max = 340.dp).padding(20.dp)
                        .clip(RoundedCornerShape(22.dp)).background(Yt.Panel)
                        .border(1.dp, Yt.Outline, RoundedCornerShape(22.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { }
                        .padding(horizontal = 22.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("回看已播完", color = Yt.TextMain, fontSize = 19.sp,
                        fontWeight = FontWeight.Bold)
                    Text(
                        state.catchupProgramme?.title ?: "",
                        color = Yt.TextSub, fontSize = 14.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Yt.BtnBg)
                                .border(1.dp, Yt.BtnBorder, RoundedCornerShape(12.dp))
                                .clickable {
                                    catchupEnded = false
                                    runCatching {
                                        state.player.seekTo(0L)
                                        state.player.play()
                                    }
                                }
                                .padding(horizontal = 18.dp, vertical = 12.dp)
                        ) {
                            Text("重新播放", color = Yt.BtnText, fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                        }
                        Row(
                            Modifier.clip(RoundedCornerShape(12.dp)).background(Yt.Accent)
                                .border(2.dp, Yt.Cream, RoundedCornerShape(12.dp))
                                .clickable {
                                    catchupEnded = false
                                    state.backToLive()
                                }
                                .padding(horizontal = 18.dp, vertical = 12.dp)
                        ) {
                            Text("返回直播", color = Yt.OnAccent, fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 轻提示
        AnimatedVisibility(
            visible = toast != null,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (fullscreen) 96.dp else 28.dp)
        ) {
            Text(
                toast ?: "",
                color = Yt.TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(14.dp))
                    .background(Yt.Panel)
                    .border(1.dp, Yt.Outline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 11.dp)
            )
        }
    }
}

/** 单屏播放区：点按画面进全屏（双击暂停/播放），右下全屏按钮常驻 */
@Composable
private fun PhonePlayerArea(
    state: AppState,
    activity: MainActivity,
    resizeMode: Int,
    gesturesEnabled: Boolean,
    onPlayerView: (PlayerView) -> Unit,
    onEnterFullscreen: () -> Unit,
    onVolumeGesture: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // 播放意图按 playWhenReady 判断：缓冲中 isPlaying 为 false，
    // 用它判断会把暂停点成播放、图标也误显播放键；本地状态保证暂停后图标即时刷新
    var playIntent by remember { mutableStateOf(state.player.playWhenReady) }
    LaunchedEffect(state.playEvent, state.isPlaying) {
        playIntent = state.player.playWhenReady
    }
    fun togglePlay() { playIntent = togglePlayByIntent(state) }
    Box(modifier.background(Yt.VideoBg)) {
        PlayerSurface(state.player, Modifier.fillMaxSize(), resizeMode, onPlayerView)
        // 手势层是覆盖层/按钮的父容器：按钮先消费点击，手势不会吞掉按钮
        PhoneGestureLayer(
            state = state,
            activity = activity,
            fullscreen = false,
            locked = false,
            enabled = gesturesEnabled,
            onVolumeGesture = onVolumeGesture,
            onTap = onEnterFullscreen,
            onEdgeSwipe = {},
            onTogglePlayPause = { togglePlay() },
            modifier = Modifier.fillMaxSize()
        ) {
        PhonePlayerOverlays(state)
        // 底部渐变 + 快捷按钮
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            YtIconButton(onClick = { togglePlay() }) {
                Icon(
                    if (playIntent) YtIcons.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playIntent) "暂停" else "播放",
                    tint = Yt.BtnText
                )
            }
            Text(
                state.videoInfo ?: "",
                color = Yt.OnDark.copy(alpha = 0.75f), fontSize = 12.sp
            )
            Spacer(Modifier.weight(1f))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                YtIconButton(onClick = { activity.enterPip() }) {
                    Icon(YtIcons.Pip, contentDescription = "画中画", tint = Yt.BtnText)
                }
            }
            YtIconButton(onClick = onEnterFullscreen) {
                Icon(PhoneIcons.Fullscreen, contentDescription = "全屏", tint = Yt.BtnText)
            }
        }
        }
    }
}

/** 当前频道信息条：台标/台名/节目+进度/下一节目/线路/收藏/回切 */
@Composable
private fun PhoneInfoBar(
    state: AppState,
    muted: Boolean,
    onToggleMute: () -> Unit,
    onShare: () -> Unit,
    onScreenshot: () -> Unit,
    compact: Boolean = false,
    onToast: (String) -> Unit = {}
) {
    val ch = state.currentChannel
    if (ch == null) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (state.loading) {
                CircularProgressIndicator(color = Yt.Accent, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
            }
            Text(state.status, color = Yt.TextSub, fontSize = 14.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = if (compact) 6.dp else 10.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.horizontalGradient(listOf(Yt.Card, Yt.Surface))
            )
            .border(1.dp, Yt.Outline.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = if (compact) 8.dp else 12.dp)
    ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        ChannelLogo(ch, if (compact) 40.dp else 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (state.isPlaying) Yt.Live else Yt.TextSub)
                )
                Spacer(Modifier.width(7.dp))
                // 长频道名跑马灯，不截断看不全
                MarqueeChannelName(
                    "${state.currentIndex + 1}  ${ch.name}",
                    color = Yt.TextMain, fontSize = 18,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "线路 ${state.currentLine + 1}/${ch.lines.size}",
                    color = Yt.BtnText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .background(Yt.BtnBg)
                        .border(1.dp, Yt.BorderSoft, RoundedCornerShape(8.dp))
                        .clickable { state.nextLine() }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
            NowNextText(state.epg, ch, nowSize = 13, nextSize = 12)
        }
    }
    if (state.isCatchup) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "回看：${state.catchupProgramme?.title ?: ""}",
                color = Yt.Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(10.dp))
            Row(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(Yt.Accent)
                    .border(2.dp, Yt.Cream, RoundedCornerShape(10.dp))
                    .clickable { state.backToLive() }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null,
                    tint = Yt.OnAccent, modifier = Modifier.size(17.dp))
                Text("返回直播", color = Yt.OnAccent, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
        // 回看拖动定位
        CatchupSeekBar(state, onToast, Modifier.fillMaxWidth())
    }
    Spacer(Modifier.height(if (compact) 6.dp else 8.dp))
    // 实用按钮行：刷新频道 / 静音 / 分享 / 截图（收藏在频道行与全屏，回切在全屏，不重复）
    val actionHeight = if (compact) 52.dp else 62.dp
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        InfoAction(Icons.Filled.Refresh, "刷新频道", Modifier.weight(1f), height = actionHeight) {
            state.retryCurrent()
        }
        InfoAction(
            if (muted) PhoneIcons.VolumeOff else PhoneIcons.Volume,
            if (muted) "取消静音" else "静音",
            Modifier.weight(1f),
            tint = if (muted) Yt.Warning else Yt.BtnText,
            height = actionHeight
        ) { onToggleMute() }
        InfoAction(PhoneIcons.Share, "分享", Modifier.weight(1f), height = actionHeight) { onShare() }
        InfoAction(PhoneIcons.Camera, "截图", Modifier.weight(1f), height = actionHeight) { onScreenshot() }
    }
    }
}

@Composable
private fun InfoAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Yt.BtnText,
    height: androidx.compose.ui.unit.Dp = 62.dp,
    onClick: () -> Unit
) {
    Column(
        modifier.height(height)
            .clip(RoundedCornerShape(14.dp))
            .background(Yt.BtnBg)
            .border(1.dp, Yt.BorderSoft, RoundedCornerShape(14.dp))
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(25.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = tint, fontSize = 12.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PhoneTabBar(
    tab: PhoneTab,
    settingsTabFocus: FocusRequester = FocusRequester(),
    onTabChange: (PhoneTab) -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp)).background(Yt.Surface)
            .border(1.dp, Yt.Outline.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        PhoneTab.entries.forEach { item ->
            val selected = item == tab
            Row(
                Modifier.weight(1f).height(56.dp)
                    .then(
                        if (item == PhoneTab.Settings) {
                            Modifier.focusRequester(settingsTabFocus)
                        } else Modifier
                    )
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Yt.Selected else Yt.BtnBg)
                    .border(if (selected) 2.dp else 1.dp, if (selected) Yt.Cream else Yt.BtnBorder, RoundedCornerShape(12.dp))
                    .clickable { onTabChange(item) },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    when (item) {
                        PhoneTab.Channels -> Icons.Filled.List
                        PhoneTab.Schedule -> Icons.Filled.DateRange
                        PhoneTab.Favorites -> Icons.Filled.Favorite
                        PhoneTab.Settings -> Icons.Filled.Settings
                    },
                    contentDescription = item.label,
                    tint = if (selected) Yt.OnSelected else Yt.BtnText,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    item.label,
                    color = if (selected) Yt.OnSelected else Yt.BtnText,
                    fontSize = 15.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun PhoneTabContent(
    state: AppState,
    tab: PhoneTab,
    group: String,
    query: String,
    searchOpen: Boolean,
    onGroupChange: (String) -> Unit,
    onQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onToast: (String) -> Unit,
    onTabChange: (PhoneTab) -> Unit
) {
    when (tab) {
        // imePadding：软键盘弹出时整列上抬收缩，搜索框与结果不被键盘遮住
        PhoneTab.Channels -> Column(Modifier.fillMaxSize().imePadding()) {
            if (searchOpen) {
                val searchFocus = remember { FocusRequester() }
                val keyboard = LocalSoftwareKeyboardController.current
                LaunchedEffect(Unit) {
                    delay(80)
                    runCatching { searchFocus.requestFocus(); true }
                    keyboard?.show()
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("搜索频道、分组或节目", color = Yt.TextSub) },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null, tint = Yt.TextSub)
                    },
                    trailingIcon = {
                        YtIconButton(onClick = onCloseSearch) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭搜索",
                                tint = Yt.TextSub)
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Yt.Accent,
                        unfocusedBorderColor = Yt.Outline,
                        focusedTextColor = Yt.TextMain,
                        unfocusedTextColor = Yt.TextMain,
                        cursorColor = Yt.Accent,
                        focusedContainerColor = Yt.Card,
                        unfocusedContainerColor = Yt.Card
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                        .focusRequester(searchFocus)
                )
            }
            if (searchOpen && query.isNotBlank()) {
                PhoneProgrammeResults(
                    state = state,
                    query = query,
                    onToast = onToast,
                    onPlayed = onCloseSearch
                )
                Text(
                    "频道",
                    color = Yt.TextSub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }
            PhoneChannelList(
                state = state,
                group = group,
                query = query,
                onGroupChange = onGroupChange,
                onPlay = { state.playChannelAt(it) },
                onOpenSettings = { onTabChange(PhoneTab.Settings) },
                onToast = onToast,
                modifier = Modifier.weight(1f)
            )
        }
        PhoneTab.Schedule -> PhoneScheduleTab(state, onToast)
        PhoneTab.Favorites -> PhoneFavoritesTab(state, onToast)
        PhoneTab.Settings -> PhoneSettings(
            state = state,
            onSaveRefresh = { state.refresh(); onTabChange(PhoneTab.Channels) },
            onBack = { onTabChange(PhoneTab.Channels) }
        )
    }
}

/** 分组 chips + 频道行列表（频道标签页与全屏覆盖层共用） */
@Composable
private fun PhoneChannelList(
    state: AppState,
    group: String,
    query: String,
    onGroupChange: (String) -> Unit,
    onPlay: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    onToast: (String) -> Unit = {},
    scrollToCurrentKey: Int = 0
) {
    // chips 只留分组：收藏/最近统一在「收藏」标签页，不重复入口（已隐藏分组保留）
    val groups = remember(state.channels, state.hiddenChannels.toList()) {
        state.groups().filter { it != "收藏" && it != "最近" }
    }
    var gridView by rememberSaveable { mutableStateOf(false) }
    // 搜索防抖：逐字输入不逐字全量过滤大列表，停顿 200ms 才生效
    var debouncedQuery by remember { mutableStateOf(query) }
    LaunchedEffect(query) {
        if (query.isBlank()) debouncedQuery = query
        else {
            delay(200)
            debouncedQuery = query
        }
    }
    // 排序/隐藏/收藏顺序由数据层 visibleChannels 统一应用
    val visible = remember(
        state.channels, group, debouncedQuery,
        state.favorites.toList(), state.recent.toList(),
        state.hiddenChannels.toList(), state.channelSortMode
    ) {
        state.visibleChannels(group, debouncedQuery)
    }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    // 切分组/搜索词变化回顶部，不停在旧列表的滚动位置看错位内容
    var lastGroup by remember { mutableStateOf(group) }
    LaunchedEffect(group) {
        if (group != lastGroup) {
            lastGroup = group
            runCatching { listState.scrollToItem(0) }
            runCatching { gridState.scrollToItem(0) }
        }
    }
    LaunchedEffect(debouncedQuery) {
        if (debouncedQuery.isNotBlank()) {
            runCatching { listState.scrollToItem(0) }
            runCatching { gridState.scrollToItem(0) }
        }
    }
    LaunchedEffect(scrollToCurrentKey) {
        if (scrollToCurrentKey > 0) {
            val pos = visible.indexOfFirst { it.first == state.currentIndex }
            if (pos > 2) {
                if (gridView) gridState.scrollToItem(pos - 2)
                else listState.scrollToItem(pos - 2)
            } else if (pos < 0 && state.currentIndex >= 0) {
                onToast("当前频道不在「$group」分组中")
            }
        }
    }
    // 家长锁：锁定分组访问先验 PIN（未解锁时不切过去、不露频道列表）
    var pendingLockedGroup by remember { mutableStateOf<String?>(null) }
    fun requestGroup(g: String) {
        if (state.pinEnabled && !state.sessionUnlocked &&
            state.lockedGroups.contains(g)
        ) {
            pendingLockedGroup = g
        } else {
            onGroupChange(g)
        }
    }
    pendingLockedGroup?.let { lockedGroup ->
        PhonePinDialog(
            title = "家长锁",
            subtitle = "「$lockedGroup」分组已锁定，请输入 PIN 后查看。",
            onCancel = { pendingLockedGroup = null },
            onPin = { pin ->
                if (state.verifyPin(pin)) {
                    pendingLockedGroup = null
                    onGroupChange(lockedGroup)
                    null
                } else {
                    state.pinLockRemainingSec().takeIf { it > 0 }
                        ?.let { "尝试次数过多，请 $it 秒后再试" } ?: "PIN 不正确，请重试"
                }
            }
        )
    }
    // 当前分组已被锁定且未解锁（如恢复状态/在设置里刚锁上）：只给解锁入口，不露列表
    val groupLockedNow = query.isBlank() && state.pinEnabled &&
        !state.sessionUnlocked && state.lockedGroups.contains(group)

    Column(modifier) {
        // 分组 chips 横滚（分组多时可滑），右侧频道数固定不被挤出屏幕
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          // 分组再多也走 LazyRow，不一次性组合全部 chips
          LazyRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            items(groups, key = { it }) { g ->
                val selected = g == group && query.isBlank()
                YtChip(
                    selected = selected,
                    onClick = { requestGroup(g) },
                    modifier = Modifier.height(48.dp).padding(horizontal = 15.dp)
                ) {
                    if (state.lockedGroups.contains(g)) {
                        Icon(Icons.Filled.Lock, contentDescription = "分组已锁定",
                            tint = if (selected) Yt.DarkText else Yt.Accent,
                            modifier = Modifier.size(15.dp))
                    }
                    Text(
                        g,
                        color = ytChipContentColor(selected),
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                    )
                }
            }
          }
          Text("${visible.size} 个频道", color = Yt.TextSub, fontSize = 12.sp,
              maxLines = 1)
        }

        // 工具行：定位 / 排序 / 视图 / 刷新源，四等分一屏放下不横滚不截断
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolChip(PhoneIcons.Locate, "定位", modifier = Modifier.weight(0.85f)) {
                val pos = visible.indexOfFirst { it.first == state.currentIndex }
                when {
                    state.currentIndex < 0 -> onToast("还没有正在播放的频道")
                    pos < 0 && query.isNotBlank() ->
                        onToast("当前频道不在搜索结果中，关闭搜索后再定位")
                    pos < 0 -> onToast("当前频道不在「$group」分组中")
                    else -> scope.launch {
                        runCatching {
                            if (gridView) gridState.animateScrollToItem(pos)
                            else listState.animateScrollToItem(pos)
                        }.onSuccess { onToast("已定位到当前频道") }
                            .onFailure { onToast("定位失败，请稍后再试") }
                    }
                }
            }
            ToolChip(
                PhoneIcons.SortByName,
                // 标签缩短（收藏优先→收藏）并给排序 chip 更宽份额，窄屏不截断
                when (state.channelSortMode) {
                    1 -> "排序·名称"
                    2 -> "排序·收藏"
                    else -> "排序·默认"
                },
                selected = state.channelSortMode != 0,
                modifier = Modifier.weight(1.45f)
            ) {
                val next = (state.channelSortMode + 1) % 3
                state.updateChannelSortMode(next)
                onToast("频道排序：${sortModeLabel(next)}")
            }
            ToolChip(
                if (gridView) Icons.Filled.List else PhoneIcons.GridView,
                if (gridView) "列表" else "网格",
                selected = gridView,
                modifier = Modifier.weight(0.85f)
            ) { gridView = !gridView }
            ToolChip(Icons.Filled.Refresh, "刷新源", modifier = Modifier.weight(0.95f)) {
                state.refresh()
            }
        }

        when {
            groupLockedNow -> EmptyState(
                icon = Icons.Filled.Lock,
                title = "「$group」分组已锁定",
                message = "家长锁已开启，输入 PIN 后才能查看这个分组的频道。",
                actionLabel = "输入 PIN 解锁",
                onAction = { pendingLockedGroup = group },
                modifier = Modifier.fillMaxSize()
            )
            state.loading && state.channels.isEmpty() -> Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator(color = Yt.Accent)
                Spacer(Modifier.height(14.dp))
                Text(state.status, color = Yt.TextSub, fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 24.dp))
            }
            state.noSources && state.channels.isEmpty() -> EmptyState(
                icon = YtIcons.Layers,
                title = "还没有订阅源",
                message = "本应用不提供内容。请到「设置 → 订阅源」添加自己的 M3U/TXT 地址，" +
                    "例如 https://example.com/iptv.m3u，保存后即可观看。",
                actionLabel = "去添加订阅源",
                onAction = onOpenSettings,
                modifier = Modifier.fillMaxSize()
            )
            state.loadFailed && state.channels.isEmpty() -> EmptyState(
                icon = Icons.Filled.Warning,
                title = "订阅源加载失败",
                message = state.status,
                actionLabel = "重试",
                onAction = { state.refresh() },
                modifier = Modifier.fillMaxSize()
            )
            visible.isEmpty() -> EmptyState(
                icon = Icons.Filled.Search,
                title = when {
                    query.isNotBlank() -> "没有匹配的频道"
                    group == "收藏" -> "还没有收藏"
                    group == "最近" -> "还没有观看记录"
                    else -> "这个分组没有频道"
                },
                message = when {
                    query.isNotBlank() -> "换个关键词，或关闭搜索看全部频道。"
                    group == "收藏" -> "点频道行右侧的星标，或长按频道选「收藏」。"
                    else -> "可以在设置里添加更多订阅源。"
                },
                modifier = Modifier.fillMaxSize()
            )
            gridView -> LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                state = gridState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                gridItems(visible, key = { it.second.key + "#" + it.first }) { (index, channel) ->
                    PhoneChannelCard(state, index, channel, onToast) { onPlay(index) }
                }
            }
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(visible, key = { it.second.key + "#" + it.first }) { (index, channel) ->
                    PhoneChannelRow(
                        state, index, channel, onToast,
                        inHiddenGroup = group == "已隐藏" && query.isBlank()
                    ) { onPlay(index) }
                }
            }
        }
    }
}

@Composable
private fun ToolChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    YtChip(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(19.dp),
        modifier = modifier.height(48.dp).padding(horizontal = 2.dp)
    ) {
        Icon(
            icon, contentDescription = label,
            tint = if (selected) Yt.DarkText else Yt.Accent,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            color = ytChipContentColor(selected),
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneChannelCard(
    state: AppState,
    index: Int,
    channel: Channel,
    onToast: (String) -> Unit = {},
    onPlay: () -> Unit
) {
    var showMenu by remember(channel.key) { mutableStateOf(false) }
    val itemFocus = remember(channel.key) { FocusRequester() }
    var wasMenuOpen by remember(channel.key) { mutableStateOf(false) }
    LaunchedEffect(showMenu) {
        if (wasMenuOpen && !showMenu) {
            delay(60)
            runCatching { itemFocus.requestFocus() }
        }
        wasMenuOpen = showMenu
    }
    if (showMenu) {
        PhoneChannelMenuDialog(state, channel, onToast) { showMenu = false }
    }
    val isCurrent = index == state.currentIndex
    val (now, _) = remember(channel.key, state.epg) {
        state.epg?.nowNext(channel) ?: (null to null)
    }
    Column(
        Modifier.focusRequester(itemFocus)
            .clip(RoundedCornerShape(18.dp))
            .background(Yt.BtnBg)
            .border(
                1.dp,
                Yt.BtnBorder,
                RoundedCornerShape(18.dp)
            )
            .combinedClickable(
                onClick = onPlay,
                onLongClick = { showMenu = true }
            )
            .padding(horizontal = 10.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ChannelLogo(channel, 52.dp)
        // 长频道名两行换行，不一律省略号
        Text(
            channel.name,
            color = Yt.BtnText,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
        Text(
            now?.title ?: channel.group,
            color = Yt.TextSub, fontSize = 11.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (isCurrent) {
            Text("播放中", color = Yt.Live, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        } else if ((state.lockedChannels.contains(channel.key) || state.lockedGroups.contains(channel.group))) {
            Icon(Icons.Filled.Lock, contentDescription = "已锁定",
                tint = Yt.Accent, modifier = Modifier.size(14.dp))
        } else if (state.isFavorite(channel)) {
            Icon(Icons.Filled.Star, contentDescription = "已收藏",
                tint = Yt.Warning, modifier = Modifier.size(14.dp))
        } else {
            Spacer(Modifier.height(14.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhoneChannelRow(
    state: AppState,
    index: Int,
    channel: Channel,
    onToast: (String) -> Unit = {},
    inHiddenGroup: Boolean = false,
    onPlay: () -> Unit
) {
    var showMenu by remember(channel.key) { mutableStateOf(false) }
    val itemFocus = remember(channel.key) { FocusRequester() }
    var wasMenuOpen by remember(channel.key) { mutableStateOf(false) }
    LaunchedEffect(showMenu) {
        if (wasMenuOpen && !showMenu) {
            delay(60)
            runCatching { itemFocus.requestFocus() }
        }
        wasMenuOpen = showMenu
    }
    if (showMenu) {
        PhoneChannelMenuDialog(state, channel, onToast) { showMenu = false }
    }
    val isCurrent = index == state.currentIndex
    val (now, _) = remember(channel.key, state.epg) {
        state.epg?.nowNext(channel) ?: (null to null)
    }
    Row(
        Modifier.fillMaxWidth()
            .focusRequester(itemFocus)
            .clip(RoundedCornerShape(16.dp))
            .background(Yt.BtnBg)
            .border(
                1.dp,
                Yt.BtnBorder,
                RoundedCornerShape(16.dp)
            )
            .combinedClickable(
                onClick = onPlay,
                onLongClick = { showMenu = true }
            )
            .padding(start = 14.dp, top = 9.dp, bottom = 9.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "${index + 1}",
            color = if (isCurrent) Yt.Live else Yt.TextSub,
            fontSize = 15.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.width(38.dp)
        )
        ChannelLogo(channel, 44.dp)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    channel.name,
                    color = Yt.BtnText,
                    fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                QualityBadge(channel.name, fontSize = 10)
                if ((state.lockedChannels.contains(channel.key) || state.lockedGroups.contains(channel.group))) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Filled.Lock, contentDescription = "已锁定",
                        tint = Yt.Accent, modifier = Modifier.size(15.dp))
                }
                if (isCurrent) {
                    Spacer(Modifier.width(8.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(7.dp))
                            .background(Yt.Live.copy(alpha = 0.18f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(Yt.Live))
                        Spacer(Modifier.width(4.dp))
                        Text("播放中", color = Yt.Live, fontSize = 11.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(
                now?.let { "${fmtTime(it.startMs)}  ${it.title}" } ?: channel.group,
                color = Yt.TextSub, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (now != null) {
                ProgrammeProgress(now, Modifier.fillMaxWidth(), height = 3.dp)
            }
        }
        if (channel.lines.size > 1) {
            Text("${channel.lines.size} 线路", color = Yt.TextSub, fontSize = 11.sp)
        }
        if (inHiddenGroup) {
            Spacer(Modifier.width(8.dp))
            Row(
                Modifier.clip(RoundedCornerShape(10.dp))
                    .background(Yt.BtnBg)
                    .border(1.dp, Yt.BtnBorder, RoundedCornerShape(10.dp))
                    .clickable {
                        state.toggleHidden(channel)
                        onToast("已恢复显示 ${channel.name}")
                    }
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Filled.Check, contentDescription = null,
                    tint = Yt.BtnText, modifier = Modifier.size(15.dp))
                Text("恢复显示", color = Yt.BtnText, fontSize = 12.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
        YtIconButton(
            onClick = { state.toggleFavorite(channel) },
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                Icons.Filled.Star,
                contentDescription = if (state.isFavorite(channel)) "取消收藏" else "收藏",
                tint = if (state.isFavorite(channel)) Yt.Warning
                else Yt.TextSub.copy(alpha = 0.45f),
                modifier = Modifier.size(21.dp)
            )
        }
    }
}

/** 节目单标签页：列表/网格切换 + 日期切换，正在播高亮，已播可回看 */
@Composable
private fun PhoneScheduleTab(state: AppState, onToast: (String) -> Unit) {
    var gridMode by rememberSaveable { mutableStateOf(false) }
    val offsets = remember(state.epg) {
        state.epg?.availableDayOffsets()?.takeIf { it.isNotEmpty() } ?: listOf(0)
    }
    var selectedOffset by rememberSaveable {
        mutableIntStateOf(if (0 in offsets) 0 else offsets.first())
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ToolChip(Icons.Filled.List, "列表", selected = !gridMode,
                modifier = Modifier.width(96.dp)) { gridMode = false }
            ToolChip(PhoneIcons.GridView, "网格", selected = gridMode,
                modifier = Modifier.width(96.dp)) { gridMode = true }
            Spacer(Modifier.weight(1f))
            Text(
                if (gridMode) "全部频道" else state.currentChannel?.name ?: "",
                color = Yt.TextSub, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            offsets.forEach { offset ->
                val selected = offset == selectedOffset
                Text(
                    epgDayLabel(offset),
                    color = ytChipContentColor(selected),
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.height(48.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (selected) Yt.Selected else Yt.BtnBg)
                        .border(
                            if (selected) 2.dp else 1.dp,
                            if (selected) Yt.Cream else Yt.BtnBorder,
                            RoundedCornerShape(18.dp)
                        )
                        .clickable { selectedOffset = offset }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
        if (gridMode) {
            PhoneEpgGrid(state, selectedOffset, onToast, Modifier.weight(1f))
        } else {
            PhoneScheduleList(state, selectedOffset, onToast, Modifier.weight(1f))
        }
    }
}

/** 节目单列表：当前频道所选日期节目，已播可回看节目带「回看」按钮 */
@Composable
private fun PhoneScheduleList(
    state: AppState,
    dayOffset: Int,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val ch = state.currentChannel
    if (ch == null) {
        EmptyState(
            icon = Icons.Filled.DateRange,
            title = "暂无节目单",
            message = "频道加载完成后，这里显示当前频道的节目单。",
            modifier = modifier.fillMaxSize()
        )
        return
    }
    val schedule = remember(ch.key, state.epg, dayOffset) {
        state.epg?.schedule(ch, dayOffset) ?: emptyList()
    }
    Column(modifier) {
        Text(
            "${ch.name} · ${epgDayLabel(dayOffset)}节目单",
            color = Yt.TextMain, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
        )
        if (schedule.isEmpty()) {
            EmptyState(
                icon = Icons.Filled.DateRange,
                title = "没有节目单数据",
                message = "当前频道在 EPG 里没有匹配到${epgDayLabel(dayOffset)}的节目，" +
                    "可在设置里更换 EPG 地址。",
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val nowMs = System.currentTimeMillis()
            val currentPos = schedule.indexOfFirst { nowMs in it.startMs until it.stopMs }
            val listState = rememberLazyListState()
            LaunchedEffect(ch.key, schedule) {
                // 有正在播定位到它附近，否则（切日期/频道）回顶部不留旧位置
                if (currentPos > 2) listState.scrollToItem(currentPos - 2)
                else listState.scrollToItem(0)
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(schedule, key = { i, p -> "${p.startMs}#$i" }) { _, programme ->
                    val isNow = nowMs in programme.startMs until programme.stopMs
                    val isPast = programme.stopMs <= nowMs
                    val canCatchup = isPast && state.canCatchup(ch)
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Yt.BtnBg)
                            .border(
                                1.dp,
                                Yt.BtnBorder,
                                RoundedCornerShape(14.dp)
                            )
                            .clickable {
                                handleProgrammeAction(state, ch, programme, onToast)
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            fmtTime(programme.startMs),
                            color = if (isNow) Yt.Live else Yt.TextSub,
                            fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(52.dp)
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                programme.title,
                                color = when {
                                    isNow -> Yt.TextMain
                                    isPast -> Yt.TextSub.copy(alpha = 0.65f)
                                    else -> Yt.TextMain
                                },
                                fontSize = 15.sp,
                                fontWeight = if (isNow) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                            if (isNow) {
                                ProgrammeProgress(programme, Modifier.fillMaxWidth(), height = 4.dp)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        when {
                            isNow -> Text("直播中", color = Yt.Live, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold)
                            state.isReminded(ch, programme) -> Text(
                                "已预约", color = Yt.Accent, fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.clip(RoundedCornerShape(7.dp))
                                    .background(Yt.Accent.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                            canCatchup -> Row(
                                Modifier.clip(RoundedCornerShape(10.dp))
                                    .background(Yt.BtnBg)
                                    .border(1.dp, Yt.BtnBorder, RoundedCornerShape(10.dp))
                                    .clickable {
                                        handleProgrammeAction(state, ch, programme, onToast)
                                    }
                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null,
                                    tint = Yt.BtnText, modifier = Modifier.size(15.dp))
                                Text("回看", color = Yt.BtnText, fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold)
                            }
                            else -> Text(
                                fmtTime(programme.stopMs),
                                color = Yt.TextSub.copy(alpha = 0.7f), fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 节目单网格：频道名固定左列，右侧节目块横向滚动（2dp/分钟，共享滚动状态同步），
 * 当前时间竖线，点节目块直播/回看/提示。
 */
@Composable
private fun PhoneEpgGrid(
    state: AppState,
    dayOffset: Int,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val channels = remember(
        state.channels, state.hiddenChannels.toList(), state.channelSortMode
    ) {
        state.visibleChannels("全部")
    }
    if (channels.isEmpty() || state.epg == null) {
        EmptyState(
            icon = Icons.Filled.DateRange,
            title = "暂无节目网格",
            message = "没有可显示的频道或节目单数据，不影响正常播放。",
            modifier = modifier.fillMaxSize()
        )
        return
    }
    val pxPerMinute = 2f
    val gridWidthDp = 1440f * pxPerMinute
    val dayStartMs = remember(dayOffset) {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        cal.add(java.util.Calendar.DAY_OF_YEAR, dayOffset)
        cal.timeInMillis
    }
    val nowMs = System.currentTimeMillis()
    val nowMinute = ((nowMs - dayStartMs) / 60_000L).toInt().coerceIn(0, 1439)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val hScroll = rememberScrollState()
    LaunchedEffect(dayOffset) {
        val targetMinute = if (dayOffset == 0) (nowMinute - 30).coerceAtLeast(0) else 7 * 60
        hScroll.scrollTo((targetMinute * pxPerMinute * density.density).toInt())
    }
    Column(modifier.padding(top = 6.dp)) {
        // 时间标尺（与节目行共享横向滚动）
        Row(Modifier.fillMaxWidth().height(28.dp)) {
            Box(Modifier.width(92.dp).fillMaxHeight()) {
                Text("频道", color = Yt.TextSub, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp))
            }
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .horizontalScroll(hScroll)
            ) {
                Row(Modifier.width(gridWidthDp.dp).fillMaxHeight()) {
                    repeat(24) { hour ->
                        Box(Modifier.width((60 * pxPerMinute).dp).fillMaxHeight()) {
                            Text(
                                "$hour:00",
                                color = if (dayOffset == 0 && hour == nowMinute / 60) {
                                    Yt.Live
                                } else {
                                    Yt.TextSub
                                },
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                }
            }
        }
        LazyColumn(
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.weight(1f)
        ) {
            items(channels, key = { it.second.key + "#" + it.first }) { (index, channel) ->
                val schedule = remember(channel.key, dayOffset, state.epg) {
                    state.epg?.schedule(channel, dayOffset) ?: emptyList()
                }
                val canCatchup = state.canCatchup(channel)
                Row(Modifier.fillMaxWidth().height(66.dp)) {
                    Column(
                        Modifier.width(92.dp).fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Yt.BtnBg)
                            .border(1.dp, Yt.BtnBorder, RoundedCornerShape(12.dp))
                            .clickable { state.playChannelAt(index) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        ChannelLogo(channel, 30.dp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                channel.name, color = Yt.TextMain, fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if ((state.lockedChannels.contains(channel.key) || state.lockedGroups.contains(channel.group))) {
                                Icon(Icons.Filled.Lock, contentDescription = "已锁定",
                                    tint = Yt.Accent, modifier = Modifier.size(11.dp))
                            }
                        }
                    }
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .horizontalScroll(hScroll)
                    ) {
                        Box(Modifier.width(gridWidthDp.dp).fillMaxHeight()) {
                            if (schedule.isEmpty()) {
                                Text(
                                    "暂无节目单", color = Yt.TextSub, fontSize = 12.sp,
                                    modifier = Modifier.padding(start = 12.dp, top = 22.dp)
                                )
                            }
                            schedule.forEach { programme ->
                                val startMinute = ((programme.startMs - dayStartMs) / 60_000L)
                                    .toInt().coerceIn(0, 1439)
                                val endMinute = ((programme.stopMs - dayStartMs) / 60_000L)
                                    .toInt().coerceIn(0, 1440).coerceAtLeast(minOf(startMinute + 5, 1440))
                                val isNow = nowMs in programme.startMs until programme.stopMs
                                val isPast = programme.stopMs <= nowMs
                                Column(
                                    Modifier.offset(x = (startMinute * pxPerMinute).dp)
                                        .width(((endMinute - startMinute) * pxPerMinute).dp)
                                        .fillMaxHeight()
                                        .padding(2.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Yt.BtnBg)
                                        .border(
                                            1.dp,
                                            Yt.BtnBorder,
                                            RoundedCornerShape(10.dp)
                                        )
                                        .clickable {
                                            handleProgrammeAction(
                                                state, channel, programme, onToast
                                            )
                                        }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        "${fmtTime(programme.startMs)}" +
                                            when {
                                                isNow -> " · 正在播"
                                                isPast && canCatchup -> " · 回看"
                                                state.isReminded(channel, programme) -> " · 已预约"
                                                else -> ""
                                            },
                                        color = when {
                                            isNow -> Yt.Accent
                                            isPast && canCatchup -> Yt.Accent
                                            else -> Yt.TextSub
                                        },
                                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Text(
                                        programme.title,
                                        color = if (isPast && !isNow) {
                                            Yt.TextSub.copy(alpha = 0.75f)
                                        } else {
                                            Yt.TextMain
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = if (isNow) FontWeight.Bold
                                        else FontWeight.Normal,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (dayOffset == 0) {
                                Box(
                                    Modifier.offset(x = (nowMinute * pxPerMinute).dp)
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

@Composable
private fun PhoneFavoritesTab(state: AppState, onToast: (String) -> Unit) {
    val favoriteChannels = remember(state.channels, state.favorites.toList()) {
        state.favoriteChannels()
    }
    val recent = remember(state.channels, state.recent.toList()) {
        state.visibleChannels("最近")
    }
    if (favoriteChannels.isEmpty() && recent.isEmpty()) {
        EmptyState(
            icon = Icons.Filled.FavoriteBorder,
            title = "还没有收藏",
            message = "点频道行右侧的星标，或长按频道选「收藏」，就能收藏常看的台。",
            modifier = Modifier.fillMaxSize()
        )
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (favoriteChannels.isNotEmpty()) {
            item {
                Text("我的收藏 · ${favoriteChannels.size}（上移/下移调整顺序）",
                    color = Yt.TextSub,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp))
            }
            itemsIndexed(
                favoriteChannels,
                key = { _, channel -> "fav" + channel.key }
            ) { position, channel ->
                val index = state.channels.indexOfFirst { it.key == channel.key }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        PhoneChannelRow(state, index, channel, onToast) {
                            if (index >= 0) state.playChannelAt(index)
                        }
                    }
                    Column {
                        YtIconButton(
                            onClick = { state.moveFavorite(channel, -1) },
                            enabled = position > 0,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowUp,
                                contentDescription = "收藏上移",
                                tint = if (position > 0) Yt.BtnText
                                else Yt.TextSub.copy(alpha = 0.35f)
                            )
                        }
                        YtIconButton(
                            onClick = { state.moveFavorite(channel, 1) },
                            enabled = position < favoriteChannels.lastIndex,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.KeyboardArrowDown,
                                contentDescription = "收藏下移",
                                tint = if (position < favoriteChannels.lastIndex) Yt.BtnText
                                else Yt.TextSub.copy(alpha = 0.35f)
                            )
                        }
                    }
                }
            }
        }
        if (recent.isNotEmpty()) {
            item {
                Text("最近观看", color = Yt.TextSub,
                    fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp))
            }
            items(recent, key = { "recent" + it.second.key }) { (index, channel) ->
                PhoneChannelRow(state, index, channel, onToast) {
                    state.playChannelAt(index)
                }
            }
        }
    }
}

/**
 * 按播放意图（playWhenReady）切换暂停/播放，返回切换后的意图。
 * 缓冲中 isPlaying 为 false，若按它判断会把暂停点成播放，故缓冲中也能暂停。
 */
private fun togglePlayByIntent(state: AppState): Boolean {
    val target = !state.player.playWhenReady
    if (target) state.player.play() else state.player.pause()
    return target
}

/** 缓冲 / 失败覆盖层（播放器内，单屏与全屏共用） */
@Composable
private fun PhonePlayerOverlays(state: AppState) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 单屏播放区约 210dp 高，失败卡必须紧凑化，否则按钮行被裁出卡外
        val compact = maxHeight < 280.dp
        if (state.buffering && state.channels.isNotEmpty() && state.playError == null) {
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp)).background(Yt.PanelSoft)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                CircularProgressIndicator(color = Yt.Accent, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    "正在加载 ${state.currentChannel?.name ?: ""}",
                    color = Yt.TextMain, fontSize = 15.sp
                )
            }
        }
        state.playError?.let { err ->
            Column(
                Modifier.align(Alignment.Center)
                    .padding(if (compact) 8.dp else 20.dp)
                    .heightIn(max = (maxHeight - 16.dp).coerceAtLeast(120.dp))
                    .clip(RoundedCornerShape(18.dp)).background(Yt.Panel)
                    .border(1.dp, Yt.Outline, RoundedCornerShape(18.dp))
                    .padding(if (compact) 14.dp else 22.dp)
                    // 极矮播放区兜底滚动，保证重试/切线路/下一台始终可达
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Filled.Warning, contentDescription = null,
                    tint = Yt.Warning,
                    modifier = Modifier.size(if (compact) 28.dp else 36.dp))
                Spacer(Modifier.height(if (compact) 6.dp else 10.dp))
                Text(
                    "${state.currentChannel?.name ?: "当前频道"} $err",
                    color = Yt.TextMain,
                    fontSize = if (compact) 15.sp else 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                if (!compact) {
                    Spacer(Modifier.height(6.dp))
                    Text("可重试、切换线路，或换一个频道。",
                        color = Yt.TextSub, fontSize = 14.sp)
                }
                Spacer(Modifier.height(if (compact) 10.dp else 16.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    YtPrimaryButton(
                        onClick = { state.retryCurrent() },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(if (compact) 48.dp else 56.dp)
                    ) { Text("重试", fontWeight = FontWeight.Bold, maxLines = 1) }
                    if ((state.currentChannel?.lines?.size ?: 0) > 1) {
                        YtSecondaryButton(
                            onClick = { state.nextLine() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f).height(if (compact) 48.dp else 56.dp)
                        ) { Text("切换线路", fontWeight = FontWeight.Bold, maxLines = 1) }
                    }
                    YtSecondaryButton(
                        onClick = { state.stepChannel(1) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(if (compact) 48.dp else 56.dp)
                    ) { Text("下一台", fontWeight = FontWeight.Bold, maxLines = 1) }
                }
            }
        }
    }
}

/**
 * 全屏播放：左上返回、单击显隐控制层（3 秒自动隐藏）、
 * 左侧滑出频道列表、锁屏、切台提示。
 */
@Composable
private fun PhoneFullscreen(
    state: AppState,
    activity: MainActivity,
    resizeMode: Int,
    showControls: Boolean,
    locked: Boolean,
    showUnlock: Boolean,
    listOpen: Boolean,
    group: String,
    sleepRemainMin: Int,
    gesturesEnabled: Boolean,
    onPlayerView: (PlayerView) -> Unit,
    onGroupChange: (String) -> Unit,
    onTapScreen: () -> Unit,
    onInteract: () -> Unit,
    onExit: () -> Unit,
    onSwapBack: () -> Unit,
    onOpenList: () -> Unit,
    onCloseList: () -> Unit,
    onToast: (String) -> Unit,
    onLock: () -> Unit,
    onUnlock: () -> Unit,
    onMenu: (PhoneMenu) -> Unit,
    onVolumeGesture: () -> Unit = {},
    // 焦点恢复锚点（覆盖层/菜单关闭后焦点回触发按钮）
    listButtonFocus: FocusRequester = FocusRequester(),
    sleepButtonFocus: FocusRequester = FocusRequester(),
    aspectButtonFocus: FocusRequester = FocusRequester(),
    tracksButtonFocus: FocusRequester = FocusRequester(),
    lineButtonFocus: FocusRequester = FocusRequester()
) {
    // 播放意图按 playWhenReady 判断，缓冲中也能暂停、图标不误显（同单屏）
    var playIntent by remember { mutableStateOf(state.player.playWhenReady) }
    LaunchedEffect(state.playEvent, state.isPlaying) {
        playIntent = state.player.playWhenReady
    }
    fun togglePlay() { playIntent = togglePlayByIntent(state) }
    // 切台提示：换台后短暂显示台名+节目（控制层隐藏时也显示）
    var channelHint by remember { mutableStateOf(false) }
    LaunchedEffect(state.playEvent) {
        if (state.playEvent > 0) {
            channelHint = true
            delay(2200)
            channelHint = false
        }
    }

    Box(Modifier.fillMaxSize().background(Yt.VideoBg)) {
        PlayerSurface(state.player, Modifier.fillMaxSize(), resizeMode, onPlayerView)
        // 手势层是控制层/频道列表的父容器：子级按钮与列表先消费点击和滚动；
        // 频道列表或菜单打开时整层禁用手势，选台点击绝不被手势拦截
        PhoneGestureLayer(
            state = state,
            activity = activity,
            fullscreen = true,
            locked = locked,
            enabled = gesturesEnabled && !listOpen,
            onVolumeGesture = onVolumeGesture,
            onTap = onTapScreen,
            onEdgeSwipe = { if (!locked) onOpenList() },
            onTogglePlayPause = { togglePlay() },
            modifier = Modifier.fillMaxSize()
        ) {
        PhonePlayerOverlays(state)

        // 频道列表只在打开瞬间定位到当前台，浏览中自动切线不把列表拽回去
        var locateKey by remember { mutableIntStateOf(0) }
        LaunchedEffect(listOpen) { if (listOpen) locateKey++ }

        // 切台提示条
        AnimatedVisibility(
            visible = channelHint && !showControls && !locked,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart).padding(20.dp)
        ) {
            state.currentChannel?.let { ch ->
                Row(
                    Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChannelLogo(ch, 36.dp)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        MarqueeChannelName(
                            "${state.currentIndex + 1}  ${ch.name}",
                            color = Yt.OnDark, fontSize = 16,
                            modifier = Modifier.widthIn(max = 260.dp)
                        )
                        NowNextText(state.epg, ch, nowSize = 12, nextSize = 11,
                            showProgress = false)
                    }
                }
            }
        }

        // 控制层
        AnimatedVisibility(
            visible = showControls && !locked,
            enter = fadeIn(), exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(Modifier.fillMaxSize()) {
                // 顶部：返回 + 台名/节目 + 睡眠/比例/锁屏/画中画
                Row(
                    Modifier.align(Alignment.TopCenter).fillMaxWidth()
.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    YtIconButton(onClick = onExit, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "退出全屏",
                            tint = Yt.OnDark, modifier = Modifier.size(28.dp))
                    }
                    state.currentChannel?.let { ch ->
                        ChannelLogo(ch, 40.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            MarqueeChannelName(
                                "${state.currentIndex + 1}  ${ch.name}",
                                color = Yt.OnDark, fontSize = 18
                            )
                            if (state.isCatchup) {
                                Text(
                                    "回看：${state.catchupProgramme?.title ?: ""}",
                                    color = Yt.Accent, fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                NowNextText(state.epg, ch, nowSize = 12, nextSize = 11,
                                    showProgress = false)
                            }
                        }
                    } ?: Spacer(Modifier.weight(1f))
                    Text(rememberClockText(withDate = false),
                        color = Yt.OnDark.copy(alpha = 0.85f), fontSize = 15.sp)
                    Spacer(Modifier.width(6.dp))
                    FsButton(
                        PhoneIcons.SleepTimer,
                        if (sleepRemainMin > 0) "${sleepRemainMin}分" else "睡眠",
                        tint = if (sleepRemainMin > 0) Yt.Accent else Yt.OnDark,
                        modifier = Modifier.focusRequester(sleepButtonFocus)
                    ) { onInteract(); onMenu(PhoneMenu.Sleep) }
                    FsButton(
                        PhoneIcons.AspectRatio, "比例",
                        modifier = Modifier.focusRequester(aspectButtonFocus)
                    ) {
                        onInteract(); onMenu(PhoneMenu.Aspect)
                    }
                    FsButton(
                        YtIcons.Tracks, "音轨/字幕",
                        modifier = Modifier.focusRequester(tracksButtonFocus)
                    ) {
                        onInteract(); onMenu(PhoneMenu.Tracks)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        FsButton(YtIcons.Pip, "画中画") { onInteract(); activity.enterPip() }
                    }
                    FsButton(Icons.Filled.Lock, "锁屏") { onLock() }
                }

                // 底部：上一台/暂停/下一台/回切/线路/收藏/列表/退出全屏。
                // 按钮全部 weight 自适应（不再固定 70dp×9），窄屏横向不裁切。
                Row(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
.padding(horizontal = 12.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    FsButton(Icons.Filled.List, "频道",
                        modifier = Modifier.weight(1f).focusRequester(listButtonFocus)) {
                        onInteract(); onOpenList()
                    }
                    Spacer(Modifier.weight(0.35f))
                    FsButton(
                        YtIcons.SkipPrevious, "上一台", modifier = Modifier.weight(1f)
                    ) {
                        onInteract(); state.stepChannel(-1)
                    }
                    Column(
                        Modifier.size(64.dp).clip(CircleShape)
                            .clickable { onInteract(); togglePlay() },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            if (playIntent) YtIcons.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (playIntent) "暂停" else "播放",
                            // 全屏透明底必须白色图标，深棕 BtnText 压画面看不清
                            tint = Yt.OnDark,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    FsButton(YtIcons.SkipNext, "下一台", modifier = Modifier.weight(1f)) {
                        onInteract(); state.stepChannel(1)
                    }
                    FsButton(
                        PhoneIcons.SwapBack, "回切", modifier = Modifier.weight(1f)
                    ) { onInteract(); onSwapBack() }
                    if (state.isCatchup) {
                        FsButton(
                            Icons.Filled.PlayArrow, "返回直播",
                            tint = Yt.Accent, modifier = Modifier.weight(1f)
                        ) {
                            onInteract()
                            state.backToLive()
                            onToast("已返回直播")
                        }
                    }
                    Spacer(Modifier.weight(0.35f))
                    state.currentChannel?.let { ch ->
                        FsButton(
                            YtIcons.Layers,
                            "线路 ${state.currentLine + 1}/${ch.lines.size}",
                            modifier = Modifier.weight(1f).focusRequester(lineButtonFocus)
                        ) { onInteract(); onMenu(PhoneMenu.Line) }
                        FsButton(
                            if (state.isFavorite(ch)) Icons.Filled.Favorite
                            else Icons.Filled.FavoriteBorder,
                            "收藏",
                            tint = if (state.isFavorite(ch)) Yt.Error else Yt.OnDark,
                            modifier = Modifier.weight(1f)
                        ) { onInteract(); state.toggleFavorite(ch) }
                    }
                    FsButton(
                        PhoneIcons.FullscreenExit, "退出", modifier = Modifier.weight(1f)
                    ) { onExit() }
                }
            }
        }

        // 锁屏：只留解锁按钮，点按画面显隐
        if (locked && showUnlock) {
            Column(
                Modifier.align(Alignment.Center)
                    .clickable { onUnlock() }
                    .padding(horizontal = 36.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(PhoneIcons.LockOpen, contentDescription = "解锁",
                    tint = Yt.Accent, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(8.dp))
                Text("点按解锁", color = Yt.OnDark, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
            }
        }

        // 频道列表覆盖层：遮罩是父容器（点遮罩关闭），面板子级消费点击，
        // 频道行/分组 chips 的点击先于遮罩被消费，不会被遮罩抢走
        AnimatedVisibility(
            visible = listOpen,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                Modifier.fillMaxSize().background(Yt.ScrimLight)
                    .clickable { onCloseList() }
            ) {
                BoxWithConstraints(
                    Modifier.align(Alignment.CenterStart).fillMaxHeight()
                ) {
                    val panelWidth = minOf(maxWidth * 0.82f, 360.dp)
                    Column(
                        Modifier.width(panelWidth).fillMaxHeight()
                            .background(Yt.Panel)
                            .border(1.dp, Yt.Outline.copy(alpha = 0.6f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { }
                    ) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("频道", color = Yt.TextMain, fontSize = 19.sp,
                                fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            val listCloseFocus = remember { FocusRequester() }
                            LaunchedEffect(listOpen) {
                                if (listOpen) {
                                    delay(80)
                                    runCatching { listCloseFocus.requestFocus() }
                                }
                            }
                            YtIconButton(
                                onClick = onCloseList,
                                modifier = Modifier.focusRequester(listCloseFocus)
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "关闭频道列表",
                                    tint = Yt.TextSub)
                            }
                        }
                        PhoneChannelList(
                            state = state,
                            group = group,
                            query = "",
                            onGroupChange = onGroupChange,
                            onPlay = { index ->
                                state.playChannelAt(index)
                                onCloseList()
                                onInteract()
                            },
                            modifier = Modifier.weight(1f),
                            onToast = onToast,
                            scrollToCurrentKey = locateKey
                        )
                    }
                }
            }
        }
        }
        // 全屏回看拖动条：必须放在手势层外面（与它平级，后画在上层），
        // 不在 PhoneGestureLayer 的 content 里。旧位置在手势层内，
        // 手势层的 detectDragGestures 在父级先消费拖动，Slider 拖不动，
        // 点按还会同时触发手势层的 onTap 显隐控制层。
        // 移出来后拖动条区域的指针事件不再进手势层，横拖只动进度；
        // 与控制层同显隐，位于底部按钮上方。
        if (state.isCatchup && showControls && !locked && !listOpen) {
            CatchupSeekBar(
                state, onToast,
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 92.dp),
                dark = true
            )
        }
    }
}

@Composable
private fun FsButton(
    icon: ImageVector,
    label: String,
    // 全屏控制层透明底：默认白色图标/文字，深棕 BtnText 在画面上看不清
    tint: Color = Yt.OnDark,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        // 宽度由调用方 weight 分配（顶栏按内容），不再写死 70dp 挤爆窄屏
        modifier.widthIn(min = 44.dp).height(64.dp)
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(29.dp))
        Spacer(Modifier.height(3.dp))
        Text(
            label, color = tint, fontSize = 12.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, softWrap = false
        )
    }
}

/** 底部菜单卡：画面比例 / 睡眠定时 / 线路选择 / 音轨字幕（选项走 LazyColumn，线路再多不卡） */
@Composable
private fun PhoneMenuSheet(
    menu: PhoneMenu,
    state: AppState,
    resizeMode: Int,
    sleepRemainMin: Int,
    onDismiss: () -> Unit,
    onToast: (String) -> Unit = {},
    onResizeMode: (Int) -> Unit,
    onSleep: (Int) -> Unit,
    onLine: (Int) -> Unit
) {
    // 音轨/字幕点击前校验轨道仍存在：菜单打开期间换台/轨道刷新后旧选项已失效
    fun selectTrackChecked(isAudio: Boolean, opt: AppState.TrackOption) {
        val current = if (isAudio) state.audioTracks else state.subtitleTracks
        val stillThere = current.any {
            it.id == opt.id && it.groupIndex == opt.groupIndex &&
                it.trackIndex == opt.trackIndex
        }
        val group = state.player.currentTracks.groups.getOrNull(opt.groupIndex)
        val playable = group != null && opt.trackIndex in 0 until group.length &&
            group.isTrackSupported(opt.trackIndex)
        if (!stillThere || !playable) {
            onToast("轨道已变化，请重新打开选择")
            onDismiss()
            return
        }
        state.selectTrack(isAudio = isAudio, option = opt)
    }
    // 遮罩是父容器（点遮罩关闭），菜单卡子级消费点击，选项点击不会被遮罩抢走
    Box(
        Modifier.fillMaxSize().background(Yt.ScrimMedium)
            .clickable { onDismiss() }
    ) {
        val sheetFocus = remember { FocusRequester() }
        LaunchedEffect(menu) {
            delay(80)
            runCatching { sheetFocus.requestFocus() }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 14.dp)
                .clip(RoundedCornerShape(22.dp)).background(Yt.Surface)
                .border(1.dp, Yt.Outline.copy(alpha = 0.6f), RoundedCornerShape(22.dp))
                .focusRequester(sheetFocus)
                .focusable()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { }
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                when (menu) {
                    PhoneMenu.Aspect -> "画面比例"
                    PhoneMenu.Sleep -> "睡眠定时"
                    PhoneMenu.Line -> "选择线路"
                    PhoneMenu.Tracks -> "音轨 / 字幕"
                },
                color = Yt.TextMain, fontSize = 18.sp, fontWeight = FontWeight.Bold
            )
            // 大列表（线路/轨道可能很多）必须 Lazy，不用 Column+verticalScroll 全量组合
            LazyColumn(
                Modifier.heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when (menu) {
                    PhoneMenu.Aspect -> {
                        item {
                            MenuOption("适应（完整画面，可能有黑边）",
                                resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                                onResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
                            }
                        }
                        item {
                            MenuOption("铺满（拉伸填满屏幕）",
                                resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FILL) {
                                onResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL)
                            }
                        }
                        item {
                            MenuOption("裁剪（等比放大，裁掉边缘）",
                                resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
                                onResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
                            }
                        }
                    }
                    PhoneMenu.Sleep -> {
                        if (sleepRemainMin > 0) {
                            item {
                                Text("已设定：约 $sleepRemainMin 分钟后暂停",
                                    color = Yt.Accent, fontSize = 14.sp)
                            }
                        }
                        item { MenuOption("关闭", sleepRemainMin == 0) { onSleep(0) } }
                        items(listOf(15, 30, 60, 90), key = { it }) { minutes ->
                            MenuOption("$minutes 分钟后暂停", false) { onSleep(minutes) }
                        }
                    }
                    PhoneMenu.Line -> {
                        val ch = state.currentChannel
                        if (ch == null || ch.lines.isEmpty()) {
                            item {
                                Text("当前没有可切换的线路", color = Yt.TextSub, fontSize = 15.sp)
                            }
                        } else {
                            itemsIndexed(ch.lines, key = { i, _ -> i }) { i, line ->
                                MenuOption(
                                    "线路 ${i + 1}" +
                                        (line.sourceName.takeIf { it.isNotBlank() }
                                            ?.let { " · $it" } ?: ""),
                                    i == state.currentLine
                                ) { onLine(i) }
                            }
                        }
                    }
                    PhoneMenu.Tracks -> {
                        item {
                            Text("音轨", color = Yt.Accent, fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                        }
                        if (state.audioTracks.isEmpty()) {
                            item {
                                Text("当前频道没有可选音轨（或还没加载出来）",
                                    color = Yt.TextSub, fontSize = 14.sp)
                            }
                        } else {
                            items(
                                state.audioTracks,
                                key = { "a" + it.groupIndex + "#" + it.trackIndex + "#" + it.id }
                            ) { opt ->
                                MenuOption(opt.label, opt.selected) {
                                    selectTrackChecked(isAudio = true, opt = opt)
                                }
                            }
                        }
                        item {
                            Text("字幕", color = Yt.Accent, fontSize = 15.sp,
                                fontWeight = FontWeight.Bold)
                        }
                        if (state.subtitleTracks.isEmpty()) {
                            item {
                                Text("当前频道没有字幕轨", color = Yt.TextSub, fontSize = 14.sp)
                            }
                        } else {
                            item {
                                MenuOption("关闭字幕", state.subtitlesOff) {
                                    state.selectTrack(isAudio = false, option = null)
                                }
                            }
                            items(
                                state.subtitleTracks,
                                key = { "s" + it.groupIndex + "#" + it.trackIndex + "#" + it.id }
                            ) { opt ->
                                MenuOption(opt.label, opt.selected && !state.subtitlesOff) {
                                    selectTrackChecked(isAudio = false, opt = opt)
                                }
                            }
                        }
                        item {
                            Text("选择会按频道记住", color = Yt.TextSub, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuOption(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier.fillMaxWidth().height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) Yt.Selected else Yt.BtnBg)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) Yt.Cream else Yt.BorderSoft,
                RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            color = ytChipContentColor(selected),
            fontSize = 16.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(Icons.Filled.Star, contentDescription = "当前",
                tint = Yt.DarkText, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * 手势层：
 * - 单击：单屏进全屏 / 全屏显隐控制层（由 onTap 决定）；双击暂停/播放
 * - 全屏分区：左 30% 上下滑亮度、右 30% 音量、中间 40% 上下滑换台
 * - 单屏：左半亮度、右半音量
 * - 全屏从左边缘（24–64dp 区）右滑呼出频道列表
 * - 屏幕最边缘 24dp 留给系统手势，不处理
 * - 锁屏时只响应点按（显隐解锁按钮）
 */
@Composable
private fun PhoneGestureLayer(
    state: AppState,
    activity: MainActivity,
    fullscreen: Boolean,
    locked: Boolean,
    enabled: Boolean = true,
    onTap: () -> Unit,
    onEdgeSwipe: () -> Unit,
    onTogglePlayPause: () -> Unit = { togglePlayByIntent(state) },
    onVolumeGesture: () -> Unit = {},
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val context = LocalContext.current
    var indicatorLabel by remember { mutableStateOf<String?>(null) }
    var indicatorFraction by remember { mutableStateOf<Float?>(null) }
    var indicatorIcon by remember { mutableStateOf<ImageVector?>(null) }
    var indicatorTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(indicatorTick) {
        if (indicatorLabel != null) {
            delay(900)
            indicatorLabel = null
            indicatorFraction = null
            indicatorIcon = null
        }
    }
    // 离开手势层（退出全屏/关闭播放页）恢复系统自动亮度，不把手动亮度留给整个 App
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                val window = activity.window
                val lp = window.attributes
                if (lp.screenBrightness >= 0f) {
                    lp.screenBrightness = -1f // BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                }
            }
        }
    }
    fun showIndicator(label: String, fraction: Float? = null, icon: ImageVector? = null) {
        indicatorLabel = label
        indicatorFraction = fraction
        indicatorIcon = icon
        indicatorTick++
    }

    // enabled=false（频道列表/菜单打开）时不挂任何手势检测，
    // 子级列表与按钮的点击、滚动完全不受手势层影响
    val gestureModifier = if (!enabled) Modifier else Modifier
            .pointerInput(locked) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = {
                        if (!locked) {
                            // 按播放意图判断：缓冲中双击是暂停，不是再点一次播放
                            val wasIntent = state.player.playWhenReady
                            onTogglePlayPause()
                            showIndicator(if (wasIntent) "已暂停" else "播放")
                        }
                    }
                )
            }
            .pointerInput(fullscreen, locked) {
                if (locked) return@pointerInput
                val edgePx = 24.dp.toPx()
                val edgeZonePx = 64.dp.toPx()
                // 手势阈值用 dp 换算，高分屏不至于过灵敏
                val axisThresholdPx = 18.dp.toPx()
                val edgeSwipePx = 56.dp.toPx()
                val channelSwipePx = 68.dp.toPx()
                val volumeStepPx = 30.dp.toPx()
                val brightnessStepPx = 30.dp.toPx()
                var startX = 0f
                var totalX = 0f
                var totalY = 0f
                var axis = 0 // 0 未定 1 横 2 竖
                var stepAccum = 0f
                var channelSwitched = false
                var edgeTriggered = false
                detectDragGestures(
                    onDragStart = { offset ->
                        startX = offset.x
                        totalX = 0f; totalY = 0f; axis = 0
                        stepAccum = 0f
                        channelSwitched = false
                        edgeTriggered = false
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalX += dragAmount.x
                        totalY += dragAmount.y
                        if (axis == 0 && (abs(totalX) > axisThresholdPx || abs(totalY) > axisThresholdPx)) {
                            axis = if (abs(totalX) > abs(totalY)) 1 else 2
                        }
                        // 最边缘留给系统手势
                        if (startX < edgePx || startX > size.width - edgePx) return@detectDragGestures
                        when (axis) {
                            1 -> {
                                // 左边缘右滑呼出频道列表（全屏）
                                if (fullscreen && !edgeTriggered &&
                                    startX < edgeZonePx && totalX > edgeSwipePx
                                ) {
                                    edgeTriggered = true
                                    onEdgeSwipe()
                                }
                            }
                            2 -> {
                                stepAccum += dragAmount.y
                                val zone = when {
                                    fullscreen && startX < size.width * 0.30f -> 0
                                    fullscreen && startX > size.width * 0.70f -> 2
                                    fullscreen -> 1
                                    startX > size.width / 2 -> 2
                                    else -> 0
                                }
                                when (zone) {
                                    1 -> {
                                        if (!channelSwitched && abs(totalY) > channelSwipePx) {
                                            channelSwitched = true
                                            state.stepChannel(if (totalY < 0) 1 else -1)
                                            showIndicator(
                                                state.currentChannel?.name ?: "换台"
                                            )
                                        }
                                    }
                                    2 -> {
                                        if (abs(stepAccum) > volumeStepPx) {
                                            onVolumeGesture()
                                            val audio = context.getSystemService(
                                                Context.AUDIO_SERVICE
                                            ) as AudioManager
                                            val max = audio.getStreamMaxVolume(
                                                AudioManager.STREAM_MUSIC
                                            )
                                            val cur = audio.getStreamVolume(
                                                AudioManager.STREAM_MUSIC
                                            )
                                            val next = (cur + if (stepAccum < 0) 1 else -1)
                                                .coerceIn(0, max)
                                            audio.setStreamVolume(
                                                AudioManager.STREAM_MUSIC, next, 0
                                            )
                                            val fraction =
                                                if (max > 0) next.toFloat() / max else 0f
                                            showIndicator(
                                                "音量 ${(fraction * 100).toInt()}%",
                                                fraction, PhoneIcons.Volume
                                            )
                                            stepAccum = 0f
                                        }
                                    }
                                    else -> {
                                        if (abs(stepAccum) > brightnessStepPx) {
                                            val window = activity.window
                                            val lp = window.attributes
                                            val current = if (lp.screenBrightness < 0) 0.5f
                                            else lp.screenBrightness
                                            val next = (current +
                                                if (stepAccum < 0) 0.08f else -0.08f)
                                                .coerceIn(0.05f, 1f)
                                            lp.screenBrightness = next
                                            window.attributes = lp
                                            showIndicator(
                                                "亮度 ${(next * 100).toInt()}%",
                                                next, PhoneIcons.Brightness
                                            )
                                            stepAccum = 0f
                                        }
                                    }
                                }
                            }
                        }
                    }
                )
            }
    Box(modifier.then(gestureModifier)) {
        content()
        indicatorLabel?.let { label ->
            Column(
                Modifier.align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp)).background(Yt.PanelSoft)
                    .padding(horizontal = 22.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                indicatorIcon?.let {
                    Icon(it, contentDescription = null, tint = Yt.Accent,
                        modifier = Modifier.size(30.dp))
                }
                Text(label, color = Yt.TextMain, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                indicatorFraction?.let { fraction ->
                    Box(
                        Modifier.width(140.dp).height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Yt.Outline.copy(alpha = 0.45f))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(5.dp)
                                .clip(RoundedCornerShape(3.dp)).background(Yt.Accent)
                        )
                    }
                }
            }
        }
    }
}

/** 频道长按菜单：收藏 / 隐藏（恢复）/ 锁定（解锁，家长锁开启时） */
@Composable
private fun PhoneChannelMenuDialog(
    state: AppState,
    channel: Channel,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        // 长按菜单初始焦点：打开后落第一项（收藏/取消收藏），
        // 外接键盘/无障碍不用先摸到焦点，方向键直接能动；
        // 旧代码没有任何节点可聚焦，键盘用户打开菜单后无处落点
        val firstOptionFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(80)
            runCatching { firstOptionFocus.requestFocus() }
        }
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(22.dp)).background(Yt.Panel)
                .border(1.dp, Yt.Outline, RoundedCornerShape(22.dp))
                .padding(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ChannelLogo(channel, 44.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(channel.name, color = Yt.TextMain, fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(channel.group, color = Yt.TextSub, fontSize = 13.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                YtIconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭菜单", tint = Yt.TextSub)
                }
            }
            val isFavorite = state.isFavorite(channel)
            MenuOption(
                if (isFavorite) "取消收藏" else "收藏",
                selected = isFavorite,
                modifier = Modifier.focusRequester(firstOptionFocus).focusable()
            ) {
                state.toggleFavorite(channel)
                onToast(
                    if (state.isFavorite(channel)) "已收藏 ${channel.name}"
                    else "已取消收藏 ${channel.name}"
                )
                onDismiss()
            }
            val isHidden = state.isHidden(channel)
            MenuOption(
                if (isHidden) "恢复显示" else "隐藏频道",
                selected = isHidden
            ) {
                state.toggleHidden(channel)
                onToast(
                    if (state.isHidden(channel)) {
                        "已隐藏 ${channel.name}，可在「已隐藏」分组恢复"
                    } else {
                        "已恢复显示 ${channel.name}"
                    }
                )
                onDismiss()
            }
            if (state.pinEnabled) {
                val isLockedChannel = state.lockedChannels.contains(channel.key)
                var showUnlockPin by remember(channel.key) { mutableStateOf(false) }
                fun doToggleLocked() {
                    state.toggleLockedChannel(channel)
                    onToast(
                        if (state.lockedChannels.contains(channel.key)) {
                            "已锁定 ${channel.name}"
                        } else {
                            "已解锁 ${channel.name}"
                        }
                    )
                    onDismiss()
                }
                MenuOption(
                    if (isLockedChannel) "解锁频道" else "锁定频道",
                    selected = isLockedChannel
                ) {
                    // 解锁类操作必须验 PIN：未解锁会话里长按不能直接解开家长锁
                    if (isLockedChannel && !state.sessionUnlocked) {
                        showUnlockPin = true
                    } else {
                        doToggleLocked()
                    }
                }
                if (showUnlockPin) {
                    PhonePinDialog(
                        title = "家长锁",
                        subtitle = "解锁「${channel.name}」前请输入 PIN。",
                        onCancel = { showUnlockPin = false },
                        onPin = { pin ->
                            if (state.verifyPin(pin)) {
                                showUnlockPin = false
                                doToggleLocked()
                                null
                            } else {
                                state.pinLockRemainingSec().takeIf { it > 0 }
                                    ?.let { "尝试次数过多，请 $it 秒后再试" }
                                    ?: "PIN 不正确，请重试"
                            }
                        }
                    )
                }
            }
        }
    }
}

/** 搜索节目结果段（频道列表上方）：正在播跳直播、已播可回看、未来提示时间 */
@Composable
private fun PhoneProgrammeResults(
    state: AppState,
    query: String,
    onToast: (String) -> Unit,
    onPlayed: () -> Unit
) {
    var hits by remember { mutableStateOf<List<ProgrammeHit>>(emptyList()) }
    var searching by remember { mutableStateOf(true) }
    // 代次计数：新查询使旧任务失效，即使旧搜索在后台跑完也不许回写结果
    var searchGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, state.epg) {
        val generation = ++searchGeneration
        val snapshot = query
        searching = true // 防抖期间显示搜索中，不误报没搜到
        hits = emptyList()
        delay(300) // 防抖：逐字输入不逐字全量搜索；新输入会取消本协程
        currentCoroutineContext().ensureActive()
        val result = withContext(Dispatchers.Default) {
            // searchProgrammes 是同步 CPU 活不可中断，靠代次校验丢弃过期结果
            runCatching { state.searchProgrammes(snapshot) }
                .getOrDefault(emptyList()).take(30)
        }
        currentCoroutineContext().ensureActive()
        if (generation == searchGeneration && snapshot == query) {
            hits = result
            searching = false
        }
    }
    Text(
        "节目",
        color = Yt.TextSub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
    )
    if (searching) {
        Text(
            "搜索中…",
            color = Yt.TextSub, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        return
    }
    if (hits.isEmpty()) {
        Text(
            "节目单里没搜到「$query」",
            color = Yt.TextSub, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().height(248.dp)
    ) {
        itemsIndexed(
            hits,
            key = { i, hit -> hit.channel.key + "#" + hit.programme.startMs + "#" + i }
        ) { _, hit ->
            val badge = programmeBadge(state, hit.channel, hit.programme)
            val badgeColor = when (badge) {
                "正在播" -> Yt.Live
                "可回看" -> Yt.Accent
                else -> Yt.TextSub
            }
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp)).background(Yt.BtnBg)
                    .border(1.dp, Yt.BtnBorder, RoundedCornerShape(14.dp))
                    .clickable {
                        if (handleProgrammeAction(state, hit.channel, hit.programme, onToast)) {
                            onPlayed()
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(hit.programme.title, color = Yt.BtnText, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${hit.channel.name} · ${programmeWhenLabel(hit.programme)}" +
                            "–${fmtTime(hit.programme.stopMs)}",
                        color = Yt.TextSub, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (state.isReminded(hit.channel, hit.programme)) {
                    Text(
                        "已预约", color = Yt.Accent, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(7.dp))
                            .background(Yt.Accent.copy(alpha = 0.16f))
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    badge, color = badgeColor, fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(7.dp))
                        .background(badgeColor.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
    }
}
