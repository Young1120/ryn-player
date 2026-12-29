package com.ryn.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ryn Player 品牌视觉（v1.0.6 方案 B：冷黑 + 青绿，借鉴 OwnTV 的配色与分层手法）
 * 推翻 v0.4.4 的奶油橙品牌（用户 2026-12-24 定方案 B）：
 * - TV 冷黑：Bg #040E0B / Surface #0E1513 / 容器五级 #090F0E→#303634 /
 *   Accent #52DBC8 / AccentDeep #006B5E / OnAccent #003730 /
 *   Live #7BE3A4 / Warning #FFB86B / Error #FF8A7A /
 *   Text #DEE4E1 / Sub #BFC9C4 / Muted #A7B3AE / Dim #6D7A75 /
 *   Outline #89938F / OutlineVariant #3F4945 / AccentContainer #004F46。
 * - 手机蛋壳白：Bg #F5FBF8 / Surface #EFF5F2 / 容器五级 #FFFFFF→#DEE4E1 /
 *   Accent #006B5E / AccentDeep #004F46 / OnAccent #FFFFFF /
 *   Live #2B8A3E / Warning #B45309 / Error #DC2626 /
 *   Text #171D1B / Sub #3F4945 / Muted #6F7975 / Dim #9AA5A0 /
 *   Outline #6F7975 / OutlineVariant #BFC9C4 / AccentContainer #CDEFE7。
 * - 表面分层靠五级容器深浅，不靠描边和色块；主色只用在焦点与关键处。
 * - 播放区与全屏仍为深色底衬托视频；图标已按新主题重画（见 files/）。
 */
object Yt {
    private val isTv = AppFlavor.IS_TV
    val Bg = if (isTv) Color(0xFF040E0B) else Color(0xFFF5FBF8)
    val Surface = if (isTv) Color(0xFF0E1513) else Color(0xFFEFF5F2)
    val Card = if (isTv) Color(0xEB161D1B) else Color(0xF0FFFFFF)
    val Panel = if (isTv) Color(0xF00E1513) else Color(0xF5F5FBF8)
    val PanelSoft = if (isTv) Color(0xC71B211F) else Color(0xE0E9EFEC)
    // —— 表面五级阶梯（v1.0.6 方案 B）：最低→最高容器，分层靠底色深浅 ——
    val SurfaceLowest = if (isTv) Color(0xFF090F0E) else Color(0xFFFFFFFF)
    val SurfaceLow = if (isTv) Color(0xFF161D1B) else Color(0xFFEFF5F2)
    val SurfaceContainer = if (isTv) Color(0xFF1B211F) else Color(0xFFE9EFEC)
    val SurfaceHigh = if (isTv) Color(0xFF252B29) else Color(0xFFE3EAE6)
    val SurfaceHighest = if (isTv) Color(0xFF303634) else Color(0xFFDEE4E1)
    val Accent = if (isTv) Color(0xFF52DBC8) else Color(0xFF006B5E)
    val AccentDeep = if (isTv) Color(0xFF006B5E) else Color(0xFF004F46)
    val OnAccent = if (isTv) Color(0xFF003730) else Color(0xFFFFFFFF)
    val AccentContainer = if (isTv) Color(0xFF004F46) else Color(0xFFCDEFE7)
    val Live = if (isTv) Color(0xFF7BE3A4) else Color(0xFF2B8A3E)
    val Warning = if (isTv) Color(0xFFFFB86B) else Color(0xFFB45309)
    val Error = if (isTv) Color(0xFFFF8A7A) else Color(0xFFDC2626)
    val TextMain = if (isTv) Color(0xFFDEE4E1) else Color(0xFF171D1B)
    val TextSub = if (isTv) Color(0xFFBFC9C4) else Color(0xFF3F4945)
    val TextMuted = if (isTv) Color(0xFFA7B3AE) else Color(0xFF6F7975)
    val TextDim = if (isTv) Color(0xFF6D7A75) else Color(0xFF9AA5A0)
    val Outline = if (isTv) Color(0xFF89938F) else Color(0xFF6F7975)
    val OutlineVariant = if (isTv) Color(0xFF3F4945) else Color(0xFFBFC9C4)
    // —— 唯一配色规范（v0.5.5）：业务代码只准引用 Yt.* 令牌，禁止写死颜色 ——
    // 主色 Accent / 深主色 AccentDeep / 背景 Bg / 表面 Surface / 卡片 Card /
    // 文字 TextMain / 次文字 TextSub / 弱文字 TextMuted / 最弱文字 TextDim /
    // 描边 Outline / 弱描边 OutlineVariant / 直播 Live / 警告 Warning / 错误 Error
    val Cream = if (isTv) Color(0xFFDEE4E1) else Color(0xFFF5FBF8)
    val DarkText = if (isTv) Color(0xFF003730) else Color(0xFFFFFFFF)
    val Selected = Accent                    // 选中/聚焦底
    val OnSelected = DarkText                // 选中/聚焦文字
    val FocusBorder = Accent                 // 聚焦描边（OwnTV 式主色描边）
    // v1.0.6：同一端所有按钮类元素未选中同底同字同描边，
    // 选中/聚焦同为主色底+深色字+2dp 描边+放大 1.03；
    // 主/次只差描边粗细与字重。
    val BtnBg = if (isTv) Color(0xFF161D1B) else Color(0xFFFFFFFF)
    val BtnText = if (isTv) Cream else Color(0xFF171D1B)
    val BtnBorder = if (isTv) Color(0xFF3F4945) else Color(0xFFBFC9C4)
    val BorderSoft = BtnBorder
    val DisabledBg = BtnBg.copy(alpha = 0.45f)
    val DisabledText = TextSub
    val OnDark = Color.White                 // 视频/全屏深色衬底上的文字图标
    val VideoBg = Color.Black                // 播放画面底
    val Transparent = Color.Transparent
    val ScrimMedium = Color(0x80000000)
    val ScrimLight = Color(0x66000000)
    // 浮层卡片统一标准：TV 用 40% 黑纱、手机用 88% 蛋壳白底，
    // 不遮画面主体；设置页内容区仍用 Panel 实色底，不动
    val OverlayCard = if (isTv) Color(0x66000000) else Color(0xE0F5FBF8)
    val OverlayBorder = Outline.copy(alpha = 0.5f)
    val OverlayScrim = Bg.copy(alpha = 0.45f)
    val QrBg = Color.White
    val QrFg = Color(0xFF0F1A16)
    val ScrimGradient = Brush.verticalGradient(
        listOf(Color.Transparent, Bg.copy(alpha = 0.50f), Bg.copy(alpha = 0.85f))
    )

    // —— 字阶（v1.0.6 方案 B）：固定档位，替代各处手写字号 ——
    val TypeDisplay = if (AppFlavor.IS_TV) 40 else 30
    val TypeHeadline = if (AppFlavor.IS_TV) 30 else 24
    val TypeTitle = if (AppFlavor.IS_TV) 22 else 20
    val TypeBody = if (AppFlavor.IS_TV) 18 else 16
    val TypeBodySmall = if (AppFlavor.IS_TV) 16 else 14
    val TypeLabel = if (AppFlavor.IS_TV) 14 else 12
    val TypeLabelSmall = if (AppFlavor.IS_TV) 12 else 11
}

@Composable
fun RynTheme(content: @Composable () -> Unit) {
    val colorScheme = if (AppFlavor.IS_TV) {
        darkColorScheme(
            primary = Yt.Accent,
            onPrimary = Yt.OnAccent,
            secondary = Yt.Live,
            background = Yt.Bg,
            onBackground = Yt.TextMain,
            surface = Yt.Surface,
            onSurface = Yt.TextMain,
            surfaceVariant = Yt.Card,
            onSurfaceVariant = Yt.TextSub,
            outline = Yt.Outline,
            error = Yt.Error
        )
    } else {
        lightColorScheme(
            primary = Yt.Accent,
            onPrimary = Yt.OnAccent,
            secondary = Yt.Live,
            background = Yt.Bg,
            onBackground = Yt.TextMain,
            surface = Yt.Surface,
            onSurface = Yt.TextMain,
            surfaceVariant = Yt.Card,
            onSurfaceVariant = Yt.TextSub,
            outline = Yt.Outline,
            error = Yt.Error
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

/** 画质标记：频道名含 4K/超高清时显示小徽标（标称画质，实际以播放分辨率为准） */
@Composable
fun QualityBadge(channelName: String, fontSize: Int = 12) {
    // 列表滚动时避免每帧重复 contains 扫描
    val label = remember(channelName) {
        when {
            channelName.contains("4K", ignoreCase = true) -> "4K"
            channelName.contains("超高清") -> "超高清"
            else -> null
        }
    } ?: return
    Box(
        Modifier.clip(RoundedCornerShape(6.dp))
            .background(Yt.Accent.copy(alpha = 0.20f))
            .padding(horizontal = 6.dp, vertical = 1.dp)
    ) {
        Text(label, color = Yt.Accent, fontSize = fontSize.sp, fontWeight = FontWeight.Bold)
    }
}

/** 自绘图标（material-icons-core 没有的几个），24dp 网格 */
object YtIcons {
    val Pause: ImageVector = ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(6f, 4f); horizontalLineTo(10f); verticalLineTo(20f); horizontalLineTo(6f); close()
            moveTo(14f, 4f); horizontalLineTo(18f); verticalLineTo(20f); horizontalLineTo(14f); close()
        }
    }.build()

    val SkipNext: ImageVector = ImageVector.Builder("SkipNext", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(5f, 5f); lineTo(15f, 12f); lineTo(5f, 19f); close()
            moveTo(16f, 5f); horizontalLineTo(19f); verticalLineTo(19f); horizontalLineTo(16f); close()
        }
    }.build()

    val SkipPrevious: ImageVector = ImageVector.Builder("SkipPrevious", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(19f, 5f); lineTo(9f, 12f); lineTo(19f, 19f); close()
            moveTo(5f, 5f); horizontalLineTo(8f); verticalLineTo(19f); horizontalLineTo(5f); close()
        }
    }.build()

    val LiveTv: ImageVector = ImageVector.Builder("LiveTv", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            // 天线
            moveTo(12f, 6.5f); lineTo(6.2f, 2.2f); lineTo(5f, 3.6f); lineTo(10.4f, 7.6f)
            horizontalLineTo(4f); curveTo(2.9f, 7.6f, 2f, 8.5f, 2f, 9.6f)
            verticalLineTo(18f); curveTo(2f, 19.1f, 2.9f, 20f, 4f, 20f)
            horizontalLineTo(20f); curveTo(21.1f, 20f, 22f, 19.1f, 22f, 18f)
            verticalLineTo(9.6f); curveTo(22f, 8.5f, 21.1f, 7.6f, 20f, 7.6f)
            horizontalLineTo(13.6f); lineTo(19f, 3.6f); lineTo(17.8f, 2.2f); close()
            // 屏幕内挖空（用 even-odd 不便，画内框为背景色块由调用方 tint 决定不适用；改画播放三角）
            moveTo(10f, 11f); lineTo(15.5f, 14.2f); lineTo(10f, 17.4f); close()
        }
    }.build()

    val Pip: ImageVector = ImageVector.Builder("Pip", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(3f, 5f); horizontalLineTo(21f); verticalLineTo(7f); horizontalLineTo(3f); close()
            moveTo(3f, 7f); horizontalLineTo(5f); verticalLineTo(19f); horizontalLineTo(3f); close()
            moveTo(19f, 7f); horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(19f); close()
            moveTo(3f, 17f); horizontalLineTo(11f); verticalLineTo(19f); horizontalLineTo(3f); close()
            moveTo(12f, 12f); horizontalLineTo(19f); verticalLineTo(17f); horizontalLineTo(12f); close()
        }
    }.build()

    val SwapBack: ImageVector = ImageVector.Builder("SwapBack", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(6.99f, 11f); lineTo(3f, 15f); lineTo(6.99f, 19f); verticalLineTo(16f)
            horizontalLineTo(14f); verticalLineTo(14f); horizontalLineTo(6.99f); close()
            moveTo(21f, 9f); lineTo(17.01f, 5f); verticalLineTo(8f); horizontalLineTo(10f)
            verticalLineTo(10f); horizontalLineTo(17.01f); verticalLineTo(13f); close()
        }
    }.build()

    val AspectRatio: ImageVector = ImageVector.Builder("AspectRatio", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(2f, 5f); horizontalLineTo(22f); verticalLineTo(19f); horizontalLineTo(2f); close()
            moveTo(4f, 7f); verticalLineTo(17f); horizontalLineTo(20f); verticalLineTo(7f); close()
            moveTo(7.5f, 9.5f); horizontalLineTo(16.5f); verticalLineTo(14.5f)
            horizontalLineTo(7.5f); close()
        }
    }.build()

    val Volume: ImageVector = ImageVector.Builder("Volume", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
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
    }.build()

    val VolumeOff: ImageVector = ImageVector.Builder("VolumeOff", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(3f, 9f); verticalLineTo(15f); horizontalLineTo(7f); lineTo(12f, 20f)
            verticalLineTo(4f); lineTo(7f, 9f); close()
            moveTo(16f, 9f); lineTo(21f, 14f); lineTo(19.6f, 15.4f); lineTo(14.6f, 10.4f); close()
            moveTo(21f, 9f); lineTo(16f, 14f); lineTo(17.4f, 15.4f); lineTo(22.4f, 10.4f); close()
        }
    }.build()

    /** 音轨/字幕：字幕框 + 两行字幕线 */
    val Tracks: ImageVector = ImageVector.Builder("Tracks", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(3f, 5f); horizontalLineTo(21f); verticalLineTo(19f); horizontalLineTo(3f); close()
            moveTo(5f, 7f); verticalLineTo(17f); horizontalLineTo(19f); verticalLineTo(7f); close()
            moveTo(7f, 11f); horizontalLineTo(13f); verticalLineTo(13f); horizontalLineTo(7f); close()
            moveTo(15f, 11f); horizontalLineTo(17f); verticalLineTo(13f); horizontalLineTo(15f); close()
            moveTo(9f, 14.5f); horizontalLineTo(15f); verticalLineTo(16.5f); horizontalLineTo(9f); close()
        }
    }.build()

    val Layers: ImageVector = ImageVector.Builder("Layers", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = androidx.compose.ui.graphics.SolidColor(Color.Black)) {
            moveTo(12f, 3f); lineTo(22f, 8.5f); lineTo(12f, 14f); lineTo(2f, 8.5f); close()
            moveTo(2.6f, 12.4f); lineTo(12f, 17.6f); lineTo(21.4f, 12.4f)
            lineTo(22f, 14.5f); lineTo(12f, 20f); lineTo(2f, 14.5f); close()
        }
    }.build()
}

/**
 * 频道名文本：静态显示，长名按 [maxLines] 换行（默认两行），超出才省略。
 * 跑马灯已取消（2026-12-18）：用户要求频道名不滚动显示。
 */
@Composable
fun ChannelNameText(
    name: String,
    modifier: Modifier = Modifier,
    color: Color = Yt.TextMain,
    fontSize: Int = 16,
    fontWeight: FontWeight = FontWeight.Normal,
    maxLines: Int = 2,
    textAlign: TextAlign? = null
) {
    // 频道名取消滚动显示（2026-12-18）：跑马灯已删除，静态最多两行换行完整显示
    Text(
        name,
        color = color,
        fontSize = fontSize.sp,
        fontWeight = fontWeight,
        maxLines = maxLines.coerceAtLeast(1),
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        modifier = modifier
    )
}

/** 台标：加载失败或无台标时显示频道名首字占位 */
@Composable
fun ChannelLogo(channel: Channel, size: Dp, modifier: Modifier = Modifier) {
    // 台标起播前校验：订阅带来的台标地址只许公网 http(s)，字面私有地址
    // 直接显示首字占位、不发请求（防订阅把电视当跳板扫内网；此处只做
    // 字面校验不查 DNS，不在组合期间阻塞——DNS 重绑定校验在播放线路侧）
    val logoPublic = channel.logo?.takeIf { it.isNotBlank() }
        ?.let { UrlSafety.isPublicHttpUrl(it) } == true
    var failed by remember(channel.key, channel.logo) {
        mutableStateOf(!logoPublic)
    }
    Box(
        modifier.size(size)
            .clip(RoundedCornerShape(size * 0.22f))
            .background(Yt.Accent.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center
    ) {
        if (!failed) {
            AsyncImage(
                model = channel.logo,
                contentDescription = channel.name,
                contentScale = ContentScale.Fit,
                onState = { state ->
                    if (state is AsyncImagePainter.State.Error) failed = true
                },
                modifier = Modifier.size(size * 0.86f)
            )
        } else {
            Text(
                channel.name.trim().take(2).ifBlank { "TV" },
                color = Yt.Accent,
                fontSize = (size.value * 0.34f).sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}


/**
 * 统一高对比按钮体系（v0.5.5 唯一配色规范，v1.0.6 方案 B 改色收边）：
 * - 所有按钮未选中同底同字同描边：TV 冷黑底 #161D1B + 浅字、手机白底 + 深字，
 *   均带弱描边；主/次按钮只差描边粗细（2dp/1dp）与字重，不靠底色区分；
 * - 选中/聚焦（TV 方向键、手机外接键盘）：一律主色底 + 深色字 + 2dp 描边 + 放大 1.03，
 *   与未选中态色相完全不同，远看也能一眼分辨当前选中项；
 * - 禁用：卡片底 + 次要字。按钮内文字/图标不写死颜色，继承 contentColor 随状态切换。
 */

@Composable
fun YtPrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    content: @Composable RowScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "primaryBtnScale")
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(
            2.dp,
            if (focused) Yt.Cream else Yt.BtnBorder
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) Yt.Selected else Yt.BtnBg,
            contentColor = if (focused) Yt.OnSelected else Yt.BtnText,
            disabledContainerColor = Yt.DisabledBg,
            disabledContentColor = Yt.DisabledText
        ),
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.hasFocus },
        content = content
    )
}

@Composable
fun YtSecondaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    content: @Composable RowScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "secondaryBtnScale")
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(
            // 注释口径：主/次只差描边粗细（2dp/1dp）与字重；
            // 聚焦时统一 2dp 主色描边
            if (focused) 2.dp else 1.dp,
            if (focused) Yt.Cream else Yt.BorderSoft
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) Yt.Selected else Yt.BtnBg,
            contentColor = if (focused) Yt.OnSelected else Yt.BtnText,
            disabledContainerColor = Yt.DisabledBg,
            disabledContentColor = Yt.DisabledText
        ),
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.hasFocus },
        content = content
    )
}

/**
 * 统一开关：开=主色轨道+深色钮、关=浅描边轨道+次要钮；
 * TV 聚焦时外圈主色 2dp 描边 + 主色底衬，选中位置一眼可见（手机触摸同样有衬底反馈区）。
 */
@Composable
fun YtSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Yt.Selected else Yt.Transparent)
            .border(
                if (focused) 2.dp else 0.dp,
                if (focused) Yt.FocusBorder else Yt.Transparent,
                RoundedCornerShape(18.dp)
            )
            .onFocusChanged { focused = it.hasFocus }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Yt.DarkText,
                checkedTrackColor = if (focused) Yt.Cream else Yt.Selected,
                checkedBorderColor = Yt.AccentDeep,
                uncheckedThumbColor = if (AppFlavor.IS_TV) Yt.Cream else Yt.TextSub,
                uncheckedTrackColor = Yt.BtnBg,
                uncheckedBorderColor = Yt.BorderSoft,
                disabledCheckedThumbColor = Yt.TextSub,
                disabledCheckedTrackColor = Yt.DisabledBg,
                disabledUncheckedThumbColor = Yt.TextSub,
                disabledUncheckedTrackColor = Yt.DisabledBg
            )
        )
    }
}

/**
 * 统一图标按钮：未选中带浅底+描边（不再是无底裸图标），聚焦主色底+2dp 描边+放大。
 * 图标 tint 由调用方给出语义色时保留；聚焦时底色变主色，深色图标仍清晰。
 *
 * [transparent]=true 是选台页专用透明版（第2项）：无底无描边，
 * 聚焦只加 2dp 主色描边+放大，图标本身颜色不变；其余页面仍走实色版。
 */
@Composable
fun YtIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    transparent: Boolean = false,
    content: @Composable () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "iconBtnScale")
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    transparent -> Color.Transparent
                    focused -> Yt.Selected
                    else -> Yt.BtnBg
                }
            )
            .border(
                when {
                    transparent && focused -> 2.dp
                    focused -> 2.dp
                    transparent -> 0.dp
                    else -> 1.dp
                },
                when {
                    transparent && focused -> Yt.Accent
                    focused -> Yt.Cream
                    transparent -> Color.Transparent
                    else -> Yt.BorderSoft.copy(alpha = 0.8f)
                },
                RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.hasFocus },
        content = content
    )
}

/**
 * 统一选择片（分组/日期/工具/标签）：选中=主色底+深色粗字+主色描边，
 * 未选中与所有按钮同底同字同描边；
 * 聚焦与选中必须分开：选中铺主色底，聚焦不铺底（按钮底+3dp 描边+放大），
 * 否则聚焦未选中时调用方按 selected 传的浅色字压在主色底上只有约 1.5:1，
 * 且两者视觉完全相同、分不清焦点在哪。
 *
 * [transparent]=true 是选台页专用透明版（第2项）：无底无描边，
 * 选中/聚焦只用主色文字+轻微主色描边区分，不铺主色底；其余页面仍走实色版。
 */
@Composable
fun YtChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(18.dp),
    transparent: Boolean = false,
    content: @Composable RowScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "chipScale")
    val active = focused || selected
    androidx.compose.foundation.layout.Row(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            // 选中铺主色底，聚焦不铺底：聚焦未选中时文字仍是调用方按 selected
            // 传的浅色，配按钮底才可读（配主色底对比度只有约 1.5:1）
            .background(if (transparent) Color.Transparent else if (selected) Yt.Selected else Yt.BtnBg)
            .border(
                when {
                    transparent && focused -> 2.dp
                    transparent && selected -> 1.dp
                    focused -> 3.dp
                    selected -> 2.dp
                    transparent -> 0.dp
                    else -> 1.dp
                },
                when {
                    transparent && active -> Yt.Accent
                    active -> Yt.Cream
                    transparent -> Color.Transparent
                    else -> Yt.BorderSoft
                },
                shape
            )
            .onFocusChanged { focused = it.hasFocus }
            .clickable { onClick() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}

/** chip/行内文字与图标在选中（主色底）时用的深色，未选中用主文字色 */
fun ytChipContentColor(selected: Boolean): Color =
    if (selected) Yt.OnSelected else Yt.BtnText

/** 透明 chip（选台页）的文字色：选中用主色高亮（调用方配粗字），未选中用主文字色 */
fun ytGhostChipContentColor(selected: Boolean): Color =
    if (selected) Yt.Accent else Yt.BtnText

/**
 * 透明文字按钮（选台页搜索弹窗等，第2项）：无底无描边；
 * 聚焦时只用主色文字+2dp 主色描边+放大，不铺主色底。
 * 禁用时只降文字透明度，不另铺底色。
 */
@Composable
fun YtGhostButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    content: @Composable RowScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "ghostBtnScale")
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = shape,
        border = BorderStroke(
            if (focused) 2.dp else 0.dp,
            if (focused) Yt.Accent else Color.Transparent
        ),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = if (focused) Yt.Accent else Yt.BtnText,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = Yt.DisabledText
        ),
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChanged { focused = it.hasFocus },
        content = content
    )
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    // 深底版（手机全屏选台 85% 冷黑半透明面板）：默认的手机浅色字
    // （深色 #171D1B / 次要 #3F4945）在冷黑底上几乎看不见，标题与
    // 说明必须改浅色/白 75%；图标底同步改浅色 8% 半透明，不铺白块。
    // TV 端不用传，TV 的 Yt.TextMain 本来就是浅色。
    dark: Boolean = false
) {
    // 深底上的文字色：标题浅色、说明白 75%，与全屏选台面板
    // 其余文字（FsPanelText / FsPanelTextSub）同口径
    val titleColor = if (dark) Yt.Cream else Yt.TextMain
    val messageColor = if (dark) Yt.Cream.copy(alpha = 0.75f) else Yt.TextSub
    val iconBg = if (dark) Yt.Cream.copy(alpha = 0.08f) else Yt.Card
    Column(
        modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(84.dp).clip(RoundedCornerShape(26.dp)).background(iconBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = Yt.Accent, modifier = Modifier.size(42.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, color = titleColor, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            message, color = messageColor, fontSize = 15.sp,
            textAlign = TextAlign.Center, lineHeight = 22.sp
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            YtPrimaryButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold) }
        }
    }
}

/** 节目进度条 */
@Composable
fun ProgrammeProgress(programme: Programme, modifier: Modifier = Modifier, height: Dp = 5.dp) {
    var now by remember(programme) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(programme) {
        // 只在节目进行中 tick，结束后停；末段按剩余时间醒来一次到 100%
        while (now < programme.stopMs) {
            val remaining = programme.stopMs - now
            delay(minOf(20_000L, remaining).coerceAtLeast(1L))
            now = System.currentTimeMillis()
        }
    }
    val total = (programme.stopMs - programme.startMs).coerceAtLeast(1L)
    val fraction = ((now - programme.startMs).toFloat() / total).coerceIn(0f, 1f)
    Box(
        modifier.height(height).clip(RoundedCornerShape(height / 2))
            .background(Yt.Outline.copy(alpha = 0.38f))
    ) {
        Box(
            Modifier.fillMaxWidthCompat(fraction).height(height)
                .clip(RoundedCornerShape(height / 2)).background(Yt.Live)
        )
    }
}

/**
 * 节目进度条 + 剩余时间（v1.0.6 方案 B：选台/频道列表每行都显示）：
 * 进度条占满剩余宽度，右侧跟「剩X分钟」弱文字；剩余时间按节目边界 tick，
 * 与 ProgrammeProgress 同一套节拍（20 秒或节目结束时醒一次）。
 * 节目已结束/无节目时调用方不渲染本组件。
 */
@Composable
fun ProgrammeProgressWithRemaining(
    programme: Programme,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    // 深底行（手机全屏选台）传浅色字，默认弱文字色
    textColor: Color = Yt.TextMuted
) {
    var now by remember(programme) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(programme) {
        while (now < programme.stopMs) {
            val remaining = programme.stopMs - now
            delay(minOf(20_000L, remaining).coerceAtLeast(1L))
            now = System.currentTimeMillis()
        }
    }
    val remainingMin = ((programme.stopMs - now) / 60_000L).coerceAtLeast(0L)
    val remainingText = if (remainingMin >= 60) {
        "剩${remainingMin / 60}小时${remainingMin % 60}分钟"
    } else {
        "剩${remainingMin}分钟"
    }
    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProgrammeProgress(programme, Modifier.weight(1f), height = height)
        Text(
            remainingText, color = textColor,
            fontSize = Yt.TypeLabelSmall.sp, maxLines = 1
        )
    }
}

@Composable
private fun Modifier.fillMaxWidthCompat(fraction: Float): Modifier =
    this.then(Modifier.fillMaxWidth(fraction))

// 不用 ThreadLocal.withInitial（API 24+，minSdk 23 会崩），用子类 initialValue
private val fmtTimeLocal = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat =
        SimpleDateFormat("HH:mm", Locale.getDefault())
}

fun fmtTime(ms: Long): String = fmtTimeLocal.get()!!.format(Date(ms))

/** 实时时钟文本，对齐分钟边界刷新 */
@Composable
fun rememberClockText(withDate: Boolean = true): String {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(withDate) {
        val fmt = SimpleDateFormat(
            if (withDate) "M月d日 EEEE  HH:mm" else "HH:mm", Locale.CHINA
        )
        while (true) {
            text = fmt.format(Date())
            // 显示精度只到分钟：睡到下一分钟边界再刷新
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    return text
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(
    player: ExoPlayer,
    modifier: Modifier = Modifier,
    resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT,
    onView: ((PlayerView) -> Unit)? = null
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = false
                this.resizeMode = resizeMode
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                onView?.invoke(this)
            }
        },
        update = {
            it.player = player
            it.resizeMode = resizeMode
        },
        onRelease = { view ->
            // 解绑播放器，避免旧 PlayerView 持有 player 导致画面/资源泄漏
            view.player = null
        },
        modifier = modifier.background(Yt.VideoBg)
    )
}

/** 当前/下一节目文案块（TV 信息卡与手机共用数据、各自布局时也可复用） */
@Composable
fun NowNextText(
    epg: EpgData?,
    channel: Channel,
    nowSize: Int = 17,
    nextSize: Int = 15,
    showProgress: Boolean = true,
    modifier: Modifier = Modifier
) {
    // 按节目边界 tick：睡到当前节目结束/下一节目开始再刷新，
    // 不再每分钟空醒（列表里多个 NowNext 时省电省重组）；封顶 5 分钟防时钟漂移。
    var tick by remember { mutableIntStateOf(0) }
    val (now, next) = remember(channel.key, epg, tick) {
        epg?.nowNext(channel) ?: (null to null)
    }
    LaunchedEffect(channel.key, epg, tick, now?.startMs, now?.stopMs, next?.startMs) {
        val nowMs = System.currentTimeMillis()
        val boundary = listOfNotNull(now?.stopMs, next?.startMs)
            .filter { it > nowMs }.minOrNull()
        val wait = if (boundary != null) boundary - nowMs + 200L else 5 * 60_000L
        delay(wait.coerceIn(1_000L, 5 * 60_000L))
        tick++
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (now != null) {
            ChannelNameText(
                "${fmtTime(now.startMs)}–${fmtTime(now.stopMs)}  ${now.title}",
                color = Yt.Live, fontSize = nowSize, fontWeight = FontWeight.SemiBold,
                maxLines = 2
            )
            if (showProgress) ProgrammeProgress(now, Modifier.fillMaxWidthCompat(1f))
        } else {
            Text("暂无节目单信息", color = Yt.TextSub, fontSize = nowSize.sp)
        }
        if (next != null) {
            ChannelNameText(
                "下一节目 ${fmtTime(next.startMs)}  ${next.title}",
                color = Yt.TextSub, fontSize = nextSize,
                maxLines = 2
            )
        }
    }
}
