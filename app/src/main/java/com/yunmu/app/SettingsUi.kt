package com.yunmu.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置表单状态，TV / 手机两套布局共用。
 *
 * 防覆盖：记住加载时的基线（baseline）。备份恢复/外部变更改了 store 后，
 * 用户没动过的字段自动同步成新值，退出保存时绝不把旧表单写回覆盖恢复结果；
 * 用户与外部都改了同一字段时以外部（恢复）为准并同步表单。
 */
class SettingsForm(
    private val store: Store,
    /** 订阅增删改后回调：立即刷新频道，不用等「保存并刷新」或重启 */
    private val onSourcesChanged: () -> Unit = {}
) {
    val sources = mutableStateListOf<SourceConfig>().apply { addAll(store.loadSources()) }
    var newName by mutableStateOf("")
    var newUrl by mutableStateOf("")
    var epgUrl by mutableStateOf(store.epgUrl)
    var epgAutoEnabled by mutableStateOf(store.epgAutoEnabled)
    var globalUa by mutableStateOf(store.globalUserAgent)
    var globalReferer by mutableStateOf(store.globalReferer)
    var message by mutableStateOf("")

    // 基线：上次与 store 对齐时的值，用于区分「用户改的」与「外部改的」
    private var baseSources: List<SourceConfig> = sources.toList()
    private var baseEpgUrl = store.epgUrl
    private var baseEpgAuto = store.epgAutoEnabled
    private var baseUa = store.globalUserAgent
    private var baseReferer = store.globalReferer

    companion object {
        /** 订阅源数量上限：所有添加入口（手动/扫码/文件）统一校验 */
        const val MAX_SOURCES = 50
    }

    fun persistSources() {
        store.saveSources(sources)
        baseSources = sources.toList()
    }

    /** 备份恢复后重读表单并重置基线，旧草稿一并清掉不写回 */
    fun reloadFromStore() {
        sources.clear()
        sources.addAll(store.loadSources())
        epgUrl = store.epgUrl
        epgAutoEnabled = store.epgAutoEnabled
        globalUa = store.globalUserAgent
        globalReferer = store.globalReferer
        newName = ""
        newUrl = ""
        textDirty = false
        resetBaseline()
    }

    private fun resetBaseline() {
        baseSources = sources.toList()
        baseEpgUrl = store.epgUrl
        baseEpgAuto = store.epgAutoEnabled
        baseUa = store.globalUserAgent
        baseReferer = store.globalReferer
    }

    /**
     * 同步外部变更（备份恢复等）：用户没改的字段跟随 store；
     * 双方都改了以 store 为准。返回是否有字段被同步。
     * 设置页周期调用 + 保存前调用，双保险防旧表单覆盖。
     */
    fun syncExternalChanges(): Boolean {
        var changed = false
        val storedSources = store.loadSources()
        if (storedSources != baseSources) {
            // 外部动过订阅：无论表单是否也动过，都以外部为准重新对齐
            sources.clear()
            sources.addAll(storedSources)
            baseSources = storedSources
            changed = true
        }
        if (store.epgUrl != baseEpgUrl) {
            epgUrl = store.epgUrl; baseEpgUrl = store.epgUrl; changed = true
        }
        if (store.epgAutoEnabled != baseEpgAuto) {
            epgAutoEnabled = store.epgAutoEnabled
            baseEpgAuto = store.epgAutoEnabled; changed = true
        }
        if (store.globalUserAgent != baseUa) {
            globalUa = store.globalUserAgent; baseUa = store.globalUserAgent
            changed = true
        }
        if (store.globalReferer != baseReferer) {
            globalReferer = store.globalReferer; baseReferer = store.globalReferer
            changed = true
        }
        if (changed) textDirty = false
        return changed
    }

    /** EPG 自动采用开关即改即存并刷新，不用等「保存并刷新」 */
    fun applyEpgAutoEnabled(enabled: Boolean) {
        syncExternalChanges()
        epgAutoEnabled = enabled
        store.epgAutoEnabled = enabled
        baseEpgAuto = enabled
        message = "正在刷新频道…"
        onSourcesChanged()
    }

    /** 按对象定位切换：列表移位/外部变更后不误切到别的源 */
    fun toggleSource(source: SourceConfig, enabled: Boolean) {
        if (syncExternalChanges()) {
            message = "订阅已更新，已重新同步，请重试。"
            return
        }
        val index = sources.indexOf(source)
        if (index < 0) return
        sources[index] = sources[index].copy(enabled = enabled)
        persistSources()
        message = "正在刷新频道…"
        onSourcesChanged()
    }

    fun toggleSource(index: Int, enabled: Boolean) {
        sources.getOrNull(index)?.let { toggleSource(it, enabled) }
    }

    /** 删除后其余源相对顺序不变（只 removeAt 一项，不重排） */
    fun deleteSource(source: SourceConfig) {
        if (syncExternalChanges()) {
            message = "订阅已更新，已重新同步，请重试。"
            return
        }
        val index = sources.indexOf(source)
        if (index < 0) return
        store.deleteLocalSourceFile(sources[index].url)
        sources.removeAt(index)
        persistSources()
        message = "已删除，正在刷新频道…"
        onSourcesChanged()
    }

    fun deleteSource(index: Int) {
        sources.getOrNull(index)?.let { deleteSource(it) }
    }

    /** 添加前校验：上限 + 去重。返回拦截原因，null 表示可添加 */
    fun checkAddable(url: String): String? {
        if (sources.size >= MAX_SOURCES) {
            return "订阅源已达上限 $MAX_SOURCES 个，请先删除不用的再添加。"
        }
        val normalized = normalizeUrl(url)
        val dup = sources.firstOrNull { normalizeUrl(it.url) == normalized }
        if (dup != null) return "该订阅已存在（「${dup.name}」），未重复添加。"
        return null
    }

    private fun normalizeUrl(url: String): String =
        url.trim().trimEnd('/')

    /** 扫码推送确认后添加；上限/重复时提示并返回 false */
    fun addPushedSource(name: String, url: String): Boolean {
        syncExternalChanges()
        checkAddable(url)?.let { message = it; return false }
        sources += SourceConfig(name.ifBlank { "订阅源 ${sources.size + 1}" }, url.trim())
        persistSources()
        message = "已添加推送的订阅，正在刷新频道…"
        onSourcesChanged()
        return true
    }

    /** 从本地文件导入的订阅（内容存本地）；上限/同名重复时提示并返回 false */
    fun addLocalSource(name: String, content: String): Boolean {
        syncExternalChanges()
        if (sources.size >= MAX_SOURCES) {
            message = "订阅源已达上限 $MAX_SOURCES 个，请先删除不用的再添加。"
            return false
        }
        // 本地源地址是内部路径无法按 URL 去重，按名称判重并提示
        val dup = sources.firstOrNull {
            it.url.startsWith(Store.LOCAL_PREFIX) && it.name == name
        }
        if (dup != null) {
            message = "已有同名本地订阅「$name」，未重复导入；如需更新请先删除旧的。"
            return false
        }
        sources += store.importLocalSource(name, content)
        persistSources()
        message = "已从文件导入，正在刷新频道…"
        onSourcesChanged()
        return true
    }

    fun addSource() {
        syncExternalChanges()
        val url = newUrl.trim()
        if (!(url.startsWith("http://") || url.startsWith("https://"))) {
            message = "地址需以 http:// 或 https:// 开头。"
            return
        }
        checkAddable(url)?.let { message = it; return }
        sources += SourceConfig(newName.trim().ifBlank { "订阅源 ${sources.size + 1}" }, url)
        persistSources()
        newName = ""; newUrl = ""
        message = "已添加，正在刷新频道…"
        onSourcesChanged()
    }

    // 文本字段改动标记：退出设置自动保存后据此刷新生效
    private var textDirty = false

    /** 文本字段即改即存（EPG/UA/Referer），进程被杀/切后台也不丢 */
    fun updateEpgUrl(value: String) {
        // 外部刚恢复过而表单还是旧值时，先同步再接受编辑，避免旧值拼写回
        if (store.epgUrl != baseEpgUrl && epgUrl == baseEpgUrl) {
            syncExternalChanges()
            message = "节目单地址已被外部更新，已重新同步。"
            return
        }
        if (value != epgUrl) textDirty = true
        // 改节目单地址时清旧地址的缓存：旧缓存以旧地址为 key，
        // 不清会一直占着 files/cache，变成孤儿缓存
        val oldUrl = store.epgUrl.trim()
        val newUrl = value.trim()
        if (oldUrl.isNotBlank() && oldUrl != newUrl) {
            runCatching { store.deleteCache("epg:$oldUrl") }
        }
        epgUrl = value
        store.epgUrl = newUrl
        baseEpgUrl = store.epgUrl
    }

    fun updateGlobalUa(value: String) {
        if (store.globalUserAgent != baseUa && globalUa == baseUa) {
            syncExternalChanges()
            message = "请求头已被外部更新，已重新同步。"
            return
        }
        if (value != globalUa) textDirty = true
        globalUa = value
        store.globalUserAgent = value.trim().ifBlank { Store.DEFAULT_UA }
        baseUa = store.globalUserAgent
    }

    fun updateGlobalReferer(value: String) {
        if (store.globalReferer != baseReferer && globalReferer == baseReferer) {
            syncExternalChanges()
            message = "请求头已被外部更新，已重新同步。"
            return
        }
        if (value != globalReferer) textDirty = true
        globalReferer = value
        store.globalReferer = value.trim()
        baseReferer = store.globalReferer
    }

    /**
     * 保存全部；保存前先同步外部变更，旧表单不覆盖恢复结果。
     * [notify]=true（退出设置自动保存）且文本改过时触发刷新立即生效。
     * 「保存并刷新」按钮走 onSaveRefresh，传 notify=false 避免重复刷新。
     */
    fun saveAll(notify: Boolean = true) {
        val externalSynced = syncExternalChanges()
        if (!externalSynced) {
            store.epgUrl = epgUrl.trim()
            store.epgAutoEnabled = epgAutoEnabled
            store.globalUserAgent = globalUa.trim().ifBlank { Store.DEFAULT_UA }
            store.globalReferer = globalReferer.trim()
            persistSources()
        }
        if (notify && textDirty) onSourcesChanged()
        textDirty = false
        // 日常清理孤儿缓存：删源/改地址等路径漏掉的旧缓存（及写缓存残留的 .tmp）
        // 在退出设置/保存并刷新时顺手清掉，只保留现存订阅与 EPG 地址对应的缓存
        pruneOrphanCaches()
        resetBaseline()
    }

    /** 清理不被现存订阅/EPG 引用的孤儿缓存；失败静默跳过，不影响保存 */
    private fun pruneOrphanCaches() {
        runCatching {
            val keep = sources.map { it.url }.toMutableSet()
            if (store.epgUrl.isNotBlank()) keep += "epg:" + store.epgUrl
            if (store.epgAutoUrl.isNotBlank()) keep += "epg:" + store.epgAutoUrl
            store.pruneOrphanCaches(keep)
        }
    }
}

@Composable
private fun YtTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    fontSize: Int = 16,
    placeholder: String? = null,
    password: Boolean = false,
    clickToEdit: Boolean = false
) {
    if (clickToEdit) {
        // TV 端：遥控器焦点落到输入框会直接弹系统输入法，移动焦点就被打断；
        // 改为只读展示，焦点只高亮，按确认键才弹编辑框，确认/取消后焦点回到原处不再弹。
        var editing by rememberSaveable { mutableStateOf(false) }
        var focused by remember { mutableStateOf(false) }
        val boxFocus = remember { FocusRequester() }
        var wasEditing by remember { mutableStateOf(false) }
        LaunchedEffect(editing) {
            // 编辑弹窗关闭后焦点回到原输入框，不丢到分类栏；
            // 等一拍再要焦点：弹窗组合刚拆除时立即要焦点会被拆除中的弹窗抢走落空
            if (!editing && wasEditing) {
                delay(60)
                runCatching { boxFocus.requestFocus() }
            }
            wasEditing = editing
        }
        val shape = RoundedCornerShape(14.dp)
        Box(
            modifier
                .focusRequester(boxFocus)
                .clip(shape)
                .background(Yt.Card)
                .border(if (focused) 3.dp else 1.dp, if (focused) Yt.Accent else Yt.Outline, shape)
                .onFocusChanged { focused = it.isFocused }
                .clickable { editing = true }
                .focusable()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column {
                Text(label, fontSize = (fontSize - 3).sp,
                    color = if (focused) Yt.Accent else Yt.TextSub)
                Text(
                    value.ifBlank { placeholder ?: "按确认键输入" },
                    fontSize = fontSize.sp,
                    color = if (value.isBlank()) Yt.TextSub else Yt.TextMain,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (editing) {
            var draft by remember { mutableStateOf(value) }
            // 外部变更（备份恢复）同步了表单值时，草稿跟随，不把旧值写回
            LaunchedEffect(value) { draft = value }
            val fieldFocus = remember { FocusRequester() }
            // 弹窗刚出现时输入法/布局还没稳，等一拍再要焦点，否则焦点可能落空；
            // 焦点目标若已被拆除时 requestFocus 可能抛异常，兜底吞掉不崩
            LaunchedEffect(Unit) {
                delay(80)
                runCatching { fieldFocus.requestFocus() }
            }
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { editing = false },
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false
                )
            ) {
                Box(
                    Modifier.fillMaxSize().background(Yt.Bg.copy(alpha = 0.72f))
                        .imePadding().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        Modifier.fillMaxWidth().widthIn(max = 760.dp)
                            .clip(RoundedCornerShape(26.dp)).background(Yt.Panel)
                            .border(1.dp, Yt.Outline, RoundedCornerShape(26.dp))
                            .padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        Text(label, color = Yt.TextMain, fontSize = 26.sp,
                            fontWeight = FontWeight.Bold)
                        YtTextField(draft, { draft = it }, label,
                            Modifier.fillMaxWidth().focusRequester(fieldFocus),
                            fontSize = fontSize, placeholder = placeholder,
                            password = password)
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            YtPrimaryButton(onClick = {
                                onValueChange(draft); editing = false
                            }) {
                                Text("确认", fontSize = fontSize.sp,
                                    fontWeight = FontWeight.Bold)
                            }
                            YtSecondaryButton(onClick = { editing = false }) {
                                Text("取消", fontSize = fontSize.sp)
                            }
                        }
                    }
                }
            }
        }
        return
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, fontSize = fontSize.sp) },
        placeholder = placeholder?.let { { Text(it, fontSize = fontSize.sp, color = Yt.TextSub) } },
        singleLine = true,
        visualTransformation = if (password) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = if (password) {
            KeyboardOptions(keyboardType = KeyboardType.Password)
        } else {
            KeyboardOptions.Default
        },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Yt.Accent,
            unfocusedBorderColor = Yt.Outline,
            focusedLabelColor = Yt.Accent,
            unfocusedLabelColor = Yt.TextSub,
            focusedTextColor = Yt.TextMain,
            unfocusedTextColor = Yt.TextMain,
            cursorColor = Yt.Accent,
            focusedContainerColor = Yt.Card,
            unfocusedContainerColor = Yt.Card
        ),
        modifier = modifier
    )
}

/** 地址脱敏展示：只显示协议+域名+路径，query（可能含 token）打码 */
private fun maskUrlForDisplay(url: String): String {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return url
    val host = uri.host ?: return url.substringBefore('?')
    val port = if (uri.port > 0) ":${uri.port}" else ""
    val query = if (!uri.rawQuery.isNullOrBlank()) "?•••" else ""
    return "${uri.scheme}://$host$port${uri.path.orEmpty()}$query"
}

/** 打开文件选择器/外跳前标记：本次离开不进画中画 */
private fun suppressPip(context: android.content.Context) {
    // LocalContext 可能是 ContextWrapper，逐层解包找 MainActivity
    var ctx: android.content.Context? = context
    while (ctx is android.content.ContextWrapper) {
        if (ctx is MainActivity) break
        ctx = ctx.baseContext
    }
    // 顺带标记外跳：本次退后台不计家长锁重锁计时（挑文件/分享/看下载页
    // 不是离开 App，回来不应被重锁）；MainActivity.onStop 也会再调一次
    (ctx as? MainActivity)?.let { it.suppressPip = true; it.markExternalUiOpened() }
}

@Composable
private fun SourceRow(
    source: SourceConfig,
    big: Boolean,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    deleteFocus: FocusRequester? = null
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(horizontal = 18.dp, vertical = if (big) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(if (big) 46.dp else 38.dp).clip(RoundedCornerShape(12.dp))
                .background(Yt.Accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                YtIcons.Layers,
                contentDescription = null, tint = Yt.Accent,
                modifier = Modifier.size(if (big) 24.dp else 20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(source.name, color = Yt.TextMain,
                fontSize = if (big) 21.sp else 17.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (source.url.startsWith(Store.LOCAL_PREFIX)) "本地文件导入"
                else maskUrlForDisplay(source.url),
                color = Yt.TextSub,
                fontSize = if (big) 16.sp else 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        YtSwitch(
            checked = source.enabled,
            onCheckedChange = onToggle
        )
        // 按订阅地址+名称记确认状态：删一条后列表移位不会串到下一条误删
        var confirmDelete by rememberSaveable(source.url, source.name) { mutableStateOf(false) }
        // 确认删除态时返回键先取消确认（不直接退出设置页），防误触返回丢了整页位置
        BackHandler(enabled = confirmDelete) { confirmDelete = false }
        if (confirmDelete) {
            YtSecondaryButton(
                onClick = onDelete, shape = RoundedCornerShape(12.dp),
                modifier = if (deleteFocus != null) {
                    Modifier.focusRequester(deleteFocus)
                } else Modifier
            ) {
                Text("确认删除", color = Yt.Error,
                    fontSize = if (big) 17.sp else 14.sp, fontWeight = FontWeight.Bold)
            }
            YtSecondaryButton(onClick = { confirmDelete = false },
                shape = RoundedCornerShape(12.dp)) {
                Text("取消", fontSize = if (big) 17.sp else 14.sp)
            }
        } else {
            YtIconButton(
                onClick = { confirmDelete = true },
                modifier = if (deleteFocus != null) {
                    Modifier.focusRequester(deleteFocus)
                } else Modifier
            ) {
                Icon(Icons.Filled.Delete, contentDescription = "删除", tint = Yt.Error)
            }
        }
    }
}

@Composable
private fun SectionTitle(icon: ImageVector, title: String, big: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = Yt.Accent,
            modifier = Modifier.size(if (big) 26.dp else 20.dp))
        Spacer(Modifier.width(10.dp))
        Text(title, color = Yt.TextMain,
            fontSize = if (big) 25.sp else 19.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AboutBlock(state: AppState, big: Boolean, version: String = AppState.CURRENT_VERSION) {
    val fs = if (big) 18 else 14
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("云幕直播 $version", color = Yt.TextMain, fontSize = (fs + 3).sp,
                fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Text(
                "GPL-3.0", color = Yt.OnAccent, fontSize = (fs - 2).sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Yt.Accent)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text(
            "YunMu Live · 一屏万象，云端直连",
            color = Yt.Accent, fontSize = fs.sp, fontWeight = FontWeight.Bold
        )
        Text(
            "开源许可证：GNU General Public License v3.0（GPL-3.0），完整文本见仓库 LICENSE。",
            color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 7).sp
        )
        Text(
            "当前 ${state.channels.size} 个频道" +
                if (state.skippedScriptTotal > 0)
                    "，已跳过 ${state.skippedScriptTotal} 条脚本频道（javascript:// 不执行）" else "",
            color = Yt.TextSub, fontSize = fs.sp
        )
        Text(
            "权限：仅联网（INTERNET、ACCESS_NETWORK_STATE）。不申请存储、悬浮窗、定位、电话状态。",
            color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 7).sp
        )
        Text(
            "直播源多为 HTTP 明文，源服务器能看到你的 IP 和所看频道；频道可用性与合法性取决于订阅源本身。",
            color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 7).sp
        )
        Text(
            "4K 频道需足够带宽与设备解码能力（建议 25Mbps 以上宽带）；卡顿时可切换到同频道高清线路。" +
                "频道名带 4K 标记不代表实际分辨率，以播放信息中的分辨率为准。",
            color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 7).sp
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(Yt.Outline.copy(alpha = 0.6f)))
        UpdateCheckBlock(state, big)
    }
}

/** 发布页白名单（展示侧收紧）：只允许 github.com 及其子域的 https 发布页。
 * 核心白名单在 Features.kt（UpdateCheck.isAllowedReleaseUrl），只放行
 * github.com 域（githubusercontent.com 已同步收紧，不再放行）；
 * 但「打开下载页」按下去的应该是发布页不是直链文件，
 * 这里再卡一道：非 github.com 发布页一律不外跳，防 version.json 被篡改后
 * 把用户引到第三方下载站。 */
private fun isSafeReleasePageUrl(url: String): Boolean {
    val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
    if (parsed.scheme != "https") return false
    val host = parsed.host?.lowercase(java.util.Locale.ROOT) ?: return false
    return host == "github.com" || host.endsWith(".github.com")
}

/** 检查更新：手动检查 + 启动自动检查开关 + 新版本说明与下载页入口 */
@Composable
private fun UpdateCheckBlock(state: AppState, big: Boolean) {
    val context = LocalContext.current
    var autoCheck by rememberSaveable(state.autoCheckUpdateEnabled) {
        mutableStateOf(state.autoCheckUpdateEnabled)
    }
    // 下载页地址未通过白名单时的提示（不外跳）
    var blockedUrlMsg by remember { mutableStateOf<String?>(null) }
    val fs = if (big) 18 else 14
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("启动时自动检查更新", color = Yt.TextMain,
                fontSize = (fs + 1).sp, fontWeight = FontWeight.SemiBold)
            Text("查询国内镜像与 GitHub 发布页版本号，不自动下载安装。",
                color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 6).sp)
        }
        YtSwitch(
            checked = autoCheck,
            onCheckedChange = { autoCheck = it; state.updateAutoCheckUpdate(it) }
        )
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 不用 enabled=false 防重复点击：TV 上焦点元素被禁用会丢焦点，
        // 焦点搜索跳到第一个可聚焦元素（订阅源分类），看起来像跳页。
        YtPrimaryButton(
            onClick = { if (!state.updateChecking) state.checkForUpdate() },
            shape = RoundedCornerShape(14.dp)
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(
                if (state.updateChecking) "正在检查…" else "检查更新",
                fontSize = (fs + 1).sp, fontWeight = FontWeight.Bold
            )
        }
        state.updateMessage?.let { msg ->
            Text(msg, color = Yt.TextSub, fontSize = fs.sp,
                lineHeight = (fs + 6).sp, modifier = Modifier.weight(1f))
        }
    }
    state.updateInfo?.takeIf { it.isNewer }?.let { info ->
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(Yt.Accent.copy(alpha = 0.12f))
                .border(1.dp, Yt.Accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "有新版本 ${info.tag}" +
                    if (info.name.isNotBlank() && info.name != info.tag) " · ${info.name}" else "",
                color = Yt.Accent, fontSize = (fs + 2).sp, fontWeight = FontWeight.Bold
            )
            if (info.notes.isNotBlank()) {
                Text(
                    info.notes.take(600),
                    color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 6).sp,
                    maxLines = 8, overflow = TextOverflow.Ellipsis
                )
            }
            YtPrimaryButton(
                onClick = {
                    // 下载页只允许 github.com 发布页；白名单外的地址不外跳，
                    // 只在界面上提示（version.json 被篡改也引不走用户）
                    if (!isSafeReleasePageUrl(info.htmlUrl)) {
                        blockedUrlMsg = "下载页地址不在白名单内，已阻止打开，请到 GitHub 发布页手动查看。"
                        return@YtPrimaryButton
                    }
                    blockedUrlMsg = null
                    suppressPip(context) // 跳浏览器下载不进画中画
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl))
                        )
                    }
                },
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("打开下载页", fontSize = (fs + 1).sp, fontWeight = FontWeight.Bold)
            }
            blockedUrlMsg?.let { msg ->
                Text(msg, color = Yt.Warning, fontSize = fs.sp, lineHeight = (fs + 6).sp)
            }
        }
    }
}


/** 版权与免责声明全文（与 files/云幕直播-项目介绍与声明.md 同步，许可证为 GPL-3.0） */
private val DeclarationSections = listOf(
    "隐私说明" to listOf(
        "本应用不收集、不上传任何个人信息，不含广告与统计 SDK。订阅地址、收藏、观看记录仅保存在设备本地。播放时，直播源服务器会看到你的 IP 地址与所观看的频道，这是网络播放的正常行为；使用明文 HTTP 源时，同一网络内可被监听，请自行评估风险。"
    ),
    "版权声明" to listOf(
        "云幕直播的源代码版权归其作者所有，按所附开源许可证授权使用（见仓库中的 LICENSE 文件）。",
        "本应用中使用的第三方开源组件（包括但不限于 AndroidX、Jetpack Compose、Media3 ExoPlayer）版权归其各自权利人所有，遵循其各自的开源许可证（主要为 Apache License 2.0）。",
        "「云幕直播」名称与图标为本项目标识，未经许可不得用于冒充本项目的分发版本。频道名称、台标及节目内容涉及的商标与版权归其各自权利人所有，本项目与任何电视台、内容提供商无隶属或合作关系。"
    ),
    "免责声明" to listOf(
        "1. 本软件仅为媒体播放工具，不提供、不存储、不分发任何直播或点播内容，也不内置任何订阅地址。频道列表与播放内容全部来自用户自行添加的订阅源，其内容、可用性与合法性由订阅源维护者与内容提供方负责，本项目不对其作任何保证。",
        "2. 用户自行添加的订阅源及其播放内容，由用户自行判断其来源与合法性，并承担相应责任。请仅播放你有权观看的内容，遵守所在国家或地区的法律法规。",
        "3. 本软件不提供绕过付费墙、DRM 或其他技术保护措施的功能；订阅中包含的脚本频道会被自动跳过、不予执行。",
        "4. 本软件按「现状」提供，不作任何明示或暗示的担保，包括但不限于适销性、特定用途适用性与不侵权的担保。因使用或无法使用本软件造成的任何直接或间接损失（包括流量费用、设备问题、数据丢失），作者不承担责任。",
        "5. 直播源的可用性、画质与节目单准确性取决于第三方服务器，可能随时变更或失效，与本软件无关。",
        "6. 如权利人认为本项目仓库中的内容侵犯其合法权益，请通过仓库 Issue 或作者联系方式告知，我们将在核实后及时处理。"
    ),
    "许可证（GPL-3.0）" to listOf(
        "本项目采用 GNU General Public License v3.0（GPL-3.0）开源。你可以使用、复制、修改与分发本软件；分发本软件或其衍生作品时，须以相同许可证（GPL-3.0）开源，并保留版权声明与许可证文本。完整许可证文本见仓库 LICENSE 文件。软件按「现状」提供，不附带任何担保。"
    )
)

@Composable
private fun DeclarationParagraph(text: String, big: Boolean) {
    var focused by remember { mutableStateOf(false) }
    Text(
        text,
        color = if (big && focused) Yt.OnSelected else Yt.TextSub,
        fontSize = if (big) 19.sp else 15.sp,
        lineHeight = if (big) 29.sp else 23.sp,
        modifier = Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (big && focused) Yt.Selected else Yt.Transparent)
            .border(
                if (big && focused) 3.dp else 0.dp,
                if (big && focused) Yt.Cream else Yt.Transparent,
                RoundedCornerShape(12.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .then(if (big) Modifier.focusable() else Modifier)
            .padding(horizontal = if (big) 14.dp else 0.dp, vertical = if (big) 10.dp else 0.dp)
    )
}

/** 版权与免责声明正文；TV 端每段可聚焦，方向键逐段滚动阅读 */
@Composable
private fun DeclarationBlock(big: Boolean) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(if (big) 22.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(if (big) 14.dp else 10.dp)
    ) {
        DeclarationSections.forEach { (title, paragraphs) ->
            Text(
                title, color = Yt.Accent,
                fontSize = if (big) 23.sp else 18.sp, fontWeight = FontWeight.Bold
            )
            paragraphs.forEach { DeclarationParagraph(it, big) }
        }
    }
}

/** 二维码绘制（自写编码器，含静区） */
@Composable
private fun QrCodeView(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) { QrEncoder.encode(text) }
    Canvas(modifier.background(Yt.QrBg)) {
        val m = matrix ?: return@Canvas
        val quiet = 4
        val cell = size.minDimension / (m.size + quiet * 2)
        for (y in m.indices) for (x in m.indices) {
            if (m[y][x]) {
                drawRect(
                    color = Yt.QrFg,
                    topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                    size = Size(cell + 0.5f, cell + 0.5f)
                )
            }
        }
    }
}

/**
 * 扫码添加订阅弹窗：启动临时推送服务并显示二维码。
 * 服务不随组合销毁停止：旋转/重建等组合被 dispose 时服务继续跑，
 * 只在用户明确取消/返回/放弃/完成（closeNow）、收到订阅或 5 分钟超时后关闭；
 * 收到推送后先在本界面确认（名称+脱敏地址）再保存，不自动入库；
 * 保存后明确显示成功再由用户关闭。
 */
@Composable
private fun PushAddDialog(form: SettingsForm, big: Boolean, onClose: () -> Unit) {
    var pushUrl by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("正在启动…") }
    var remainSec by remember { mutableIntStateOf(300) }
    // 待确认的推送（未保存）与保存成功标记
    var pending by remember { mutableStateOf<Pair<String, String>?>(null) }
    var savedName by remember { mutableStateOf<String?>(null) }
    val cancelFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    val server = remember {
        PushServer(
            onReceived = { name, url ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    // 只暂存待确认，不直接保存；服务随即关闭不再收第二条
                    pending = name to url
                    status = "收到一条订阅，请确认后添加。"
                }
            },
            onClosed = { reason ->
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    if (reason != "已收到订阅" && reason != "已取消" && pending == null) {
                        form.message = reason
                        onClose()
                    }
                }
            }
        )
    }
    fun closeNow() {
        // 取消/关闭立即停服务关 socket，不等弹窗 dispose
        server.stop()
        onClose()
    }
    DisposableEffect(Unit) {
        val url = server.start()
        if (url == null) {
            status = "没找到局域网地址，请确认设备已连 Wi-Fi/网线。"
        } else {
            pushUrl = url
            status = "用手机扫码，或在浏览器打开下方地址，粘贴订阅地址发送。"
        }
        // 注意：onDispose 里不调 server.stop()。组合销毁（旋转、父组合重建、
        // 弹窗短暂离屏）不是用户取消，停服务会让正在扫码的手机推不过来；
        // 停服务只走用户明确取消的 closeNow、收到订阅或 5 分钟超时这三条路
        // （PushServer 自身超时后会关 socket 并回调 onClosed）。
        onDispose { }
    }
    LaunchedEffect(pushUrl, pending) {
        if (pushUrl != null && pending == null && savedName == null) {
            while (remainSec > 0) {
                delay(1000)
                remainSec--
            }
        }
    }
    // 弹窗初始焦点：等待时落取消键，待确认时落确认添加键
    LaunchedEffect(pending, savedName) {
        delay(80)
        runCatching {
            if (pending != null && savedName == null) confirmFocus.requestFocus()
            else cancelFocus.requestFocus()
        }
    }
    BackHandler { closeNow() }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { closeNow() },
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
    Box(
        Modifier.fillMaxSize().background(Yt.Bg.copy(alpha = 0.72f)).padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = if (big) 520.dp else 340.dp)
                .clip(RoundedCornerShape(26.dp)).background(Yt.Panel)
                .border(1.dp, Yt.Outline, RoundedCornerShape(26.dp))
                .clickable(
                    interactionSource = remember {
                        androidx.compose.foundation.interaction.MutableInteractionSource()
                    },
                    indication = null
                ) { }
                .padding(if (big) 28.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("扫码添加订阅", color = Yt.TextMain,
                fontSize = if (big) 26.sp else 22.sp, fontWeight = FontWeight.Bold)
            Text(status, color = Yt.TextSub,
                fontSize = if (big) 19.sp else 15.sp, lineHeight = if (big) 27.sp else 21.sp)
            val pendingNow = pending
            when {
                savedName != null -> {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = Yt.Live,
                        modifier = Modifier.size(if (big) 48.dp else 40.dp))
                    Text("已添加「$savedName」，正在刷新频道。",
                        color = Yt.TextMain, fontSize = if (big) 20.sp else 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    YtPrimaryButton(
                        onClick = { closeNow() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.focusRequester(cancelFocus)
                    ) {
                        Text("完成", fontSize = if (big) 20.sp else 16.sp,
                            fontWeight = FontWeight.Bold)
                    }
                }
                pendingNow != null -> {
                    val (name, url) = pendingNow
                    Text(name.ifBlank { "（未命名订阅）" }, color = Yt.TextMain,
                        fontSize = if (big) 21.sp else 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(maskUrlForDisplay(url), color = Yt.Accent,
                        fontSize = if (big) 17.sp else 13.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // 上限/重复在确认前就明说，确认键点了也会被表单校验拦截
                    form.checkAddable(url)?.let { warn ->
                        Text(warn, color = Yt.Warning,
                            fontSize = if (big) 17.sp else 14.sp)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        YtPrimaryButton(
                            onClick = {
                                if (form.addPushedSource(name, url)) {
                                    savedName = name.ifBlank { "订阅源" }
                                    status = "添加成功。"
                                } else {
                                    status = form.message
                                    pending = null
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.focusRequester(confirmFocus)
                        ) {
                            Text("确认添加", fontSize = if (big) 20.sp else 16.sp,
                                fontWeight = FontWeight.Bold)
                        }
                        YtSecondaryButton(
                            onClick = { closeNow() },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.focusRequester(cancelFocus)
                        ) {
                            Text("放弃", fontSize = if (big) 20.sp else 16.sp)
                        }
                    }
                }
                else -> {
                    pushUrl?.let { url ->
                        QrCodeView(
                            url,
                            Modifier.size(if (big) 260.dp else 240.dp)
                                .clip(RoundedCornerShape(16.dp))
                        )
                        Text(url, color = Yt.Accent, fontSize = if (big) 19.sp else 14.sp,
                            fontWeight = FontWeight.SemiBold)
                        Text(
                            "手机需与本设备在同一局域网 · ${remainSec / 60}分${remainSec % 60}秒后自动关闭",
                            color = Yt.TextSub, fontSize = if (big) 17.sp else 13.sp
                        )
                    }
                    YtSecondaryButton(
                        onClick = { closeNow() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.focusRequester(cancelFocus)
                    ) {
                        Text("取消", fontSize = if (big) 20.sp else 16.sp)
                    }
                }
            }
        }
    }
    }
}

/**
 * 订阅列表：key 用地址+名称+同名序号（重复源也不串行）；
 * TV 删除一行后焦点落到相邻行删除键（删末行落上一行），不跳回分类栏。
 */
@Composable
private fun SourceList(form: SettingsForm, big: Boolean) {
    val deleteFocusers = remember { mutableMapOf<String, FocusRequester>() }
    var pendingFocusIndex by remember { mutableStateOf<Int?>(null) }
    val keys = run {
        val seen = mutableMapOf<String, Int>()
        form.sources.map { src ->
            val base = src.url + "|" + src.name
            val n = seen[base] ?: 0
            seen[base] = n + 1
            "$base#$n"
        }
    }
    LaunchedEffect(keys) {
        val targetIndex = pendingFocusIndex ?: return@LaunchedEffect
        pendingFocusIndex = null
        if (big) {
            delay(60)
            // 按删除后的新列表取相邻行（重复源 key 序号会变，按下标最稳）
            val target = keys.getOrNull(targetIndex) ?: keys.lastOrNull()
            if (target != null) {
                runCatching { deleteFocusers[target]?.requestFocus() }
            }
        }
    }
    form.sources.forEachIndexed { i, src ->
        val rowKey = keys[i]
        key(rowKey) {
            SourceRow(
                src, big = big,
                onToggle = { form.toggleSource(src, it) },
                onDelete = {
                    // 先记下删除后应聚焦的相邻行，再删（顺序其余行不变）
                    pendingFocusIndex = i
                    form.deleteSource(src)
                },
                deleteFocus = deleteFocusers.getOrPut(rowKey) { FocusRequester() }
            )
        }
    }
}

/** 订阅区便捷添加按钮：扫码推送 + 本地文件导入（SAF，无存储权限） */
@Composable
private fun SourceAddButtons(form: SettingsForm, big: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showPush by rememberSaveable { mutableStateOf(false) }
    val pushButtonFocus = remember { FocusRequester() }
    var pushWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(showPush) {
        // 扫码弹窗关闭后焦点回到「扫码添加」按钮
        if (!showPush && pushWasOpen && big) {
            delay(60)
            runCatching { pushButtonFocus.requestFocus() }
        }
        pushWasOpen = showPush
    }
    // 已达上限时添加入口直接提示，不打开扫码/文件选择器白忙
    fun atLimit(): Boolean {
        if (form.sources.size >= SettingsForm.MAX_SOURCES) {
            form.message = "订阅源已达上限 ${SettingsForm.MAX_SOURCES} 个，请先删除不用的再添加。"
            return true
        }
        return false
    }
    fun handlePicked(uri: Uri?) {
        if (uri == null) return
        // 读文件走 IO 线程，不卡主线程；回主线程再改表单状态
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val name = queryDisplayName(context, uri)
                        ?.substringBeforeLast(".")?.ifBlank { null } ?: "本地文件"
                    val bytes = readLimited(context, uri, 10 * 1024 * 1024)
                        ?: error("无法读取文件")
                    val text = bytes.toString(Charsets.UTF_8)
                    if (!text.contains("#EXTINF") && !text.contains(",#genre#") &&
                        !text.contains("://")
                    ) error("不是有效的 m3u/txt 订阅文件")
                    name to text
                }
            }.onSuccess { (name, text) ->
                form.addLocalSource(name, text)
            }.onFailure { form.message = "文件导入失败：${it.message}" }
        }
    }
    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { handlePicked(it) }
    // 部分电视没有系统文件选择器（DocumentsUI 被裁剪），OpenDocument 直接抛
    // ActivityNotFound；退到 GetContent，电视自带文件管理器通常能响应这个。
    val getContentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { handlePicked(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        YtPrimaryButton(
            onClick = { if (!atLimit()) showPush = true },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.focusRequester(pushButtonFocus)
        ) {
            Text("扫码添加", fontSize = if (big) 19.sp else 15.sp,
                fontWeight = FontWeight.Bold)
        }
        YtSecondaryButton(
            onClick = {
                if (atLimit()) return@YtSecondaryButton
                suppressPip(context) // 打开文件选择器不进画中画
                runCatching {
                    fileLauncher.launch(arrayOf("*/*"))
                }.onFailure {
                    runCatching { getContentLauncher.launch("*/*") }
                        .onFailure {
                            form.message = "这台设备没有文件选择器，可用扫码添加，或把订阅地址粘贴到上方手动添加。"
                        }
                }
            },
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("从文件导入",
                fontSize = if (big) 19.sp else 15.sp, fontWeight = FontWeight.Bold)
        }
    }
    if (showPush) {
        PushAddDialog(form, big) { showPush = false }
    }
}

/** 流式限长读取，超限立即报错不全量入内存 */
private fun readLimited(
    context: android.content.Context, uri: Uri, limit: Int
): ByteArray? = context.contentResolver.openInputStream(uri)?.use { input ->
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) error("文件超过 ${limit / 1024 / 1024}MB")
        out.write(buf, 0, n)
    }
    out.toByteArray()
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    }.getOrNull()

/** 备份与恢复：导出/导入 JSON（SAF），导入覆盖前确认 */
@Composable
private fun BackupSection(state: AppState, form: SettingsForm, big: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 含完整备份文本，不做 rememberSaveable，避免进 savedState
    var pendingImport by remember { mutableStateOf<Pair<String, Backup.Summary>?>(null) }
    val importButtonFocus = remember { FocusRequester() }
    val importCancelFocus = remember { FocusRequester() }
    var importWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(pendingImport) {
        if (pendingImport != null) {
            // 恢复确认弹窗初始焦点落「取消」，防遥控器误按覆盖
            delay(80)
            runCatching { importCancelFocus.requestFocus() }
        } else if (importWasOpen && big) {
            delay(60)
            runCatching { importButtonFocus.requestFocus() }
        }
        importWasOpen = pendingImport != null
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 导出组装+写文件走 IO 线程
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val json = Backup.export(state.store, state.favorites, state.recent)
                    context.contentResolver.openOutputStream(uri)?.use {
                        it.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("无法写入文件")
                }
            }.onSuccess {
                form.message = "备份已导出（订阅、收藏、设置、好线路）。"
            }.onFailure { form.message = "导出失败：${it.message}" }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 读备份+校验走 IO 线程
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = readLimited(context, uri, 20 * 1024 * 1024)
                        ?: error("无法读取文件")
                    val text = bytes.toString(Charsets.UTF_8)
                    val summary = Backup.inspect(text) ?: error("不是云幕直播的备份文件")
                    text to summary
                }
            }.onSuccess { pendingImport = it }
                .onFailure { form.message = "导入失败：${it.message}" }
        }
    }
    Text(
        "把订阅源、EPG 地址、收藏、最近观看、设置与记住的好线路导出为 JSON 文件，" +
            "换机或重装后可恢复。注意：备份包含订阅地址，" +
            "请妥善保管，不要分享给他人。",
        color = Yt.TextSub, fontSize = if (big) 18.sp else 14.sp,
        lineHeight = if (big) 26.sp else 20.sp
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        YtPrimaryButton(
            onClick = {
                suppressPip(context)
                runCatching { exportLauncher.launch("yunmu-backup.json") }
                    .onFailure { form.message = "这台设备没有文件选择器，无法导出。" }
            },
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("导出备份", fontSize = if (big) 19.sp else 15.sp,
                fontWeight = FontWeight.Bold)
        }
        YtSecondaryButton(
            onClick = {
                suppressPip(context)
                runCatching { importLauncher.launch(arrayOf("*/*")) }
                    .onFailure { form.message = "这台设备没有文件选择器，无法导入。" }
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.focusRequester(importButtonFocus)
        ) {
            Text("导入恢复",
                fontSize = if (big) 19.sp else 15.sp, fontWeight = FontWeight.Bold)
        }
    }
    pendingImport?.let { (text, summary) ->
        Box(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                .background(Yt.Bg.copy(alpha = 0.72f)).padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                Modifier.fillMaxWidth().widthIn(max = if (big) 640.dp else 330.dp)
                    .clip(RoundedCornerShape(24.dp)).background(Yt.Panel)
                    .border(1.dp, Yt.Outline, RoundedCornerShape(24.dp))
                    .padding(if (big) 34.dp else 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("恢复备份？", color = Yt.TextMain,
                    fontSize = if (big) 28.sp else 21.sp, fontWeight = FontWeight.Bold)
                Text(
                    "备份时间 ${summary.exportedAt}，含 ${summary.sourceCount} 个订阅源、" +
                        "${summary.favoriteCount} 个收藏。恢复会覆盖当前的订阅、收藏与设置。",
                    color = Yt.TextSub, fontSize = if (big) 19.sp else 15.sp,
                    lineHeight = if (big) 27.sp else 21.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    YtPrimaryButton(
                        onClick = {
                            pendingImport = null
                            // 恢复写入走 IO 线程，完成后回主线程同步界面状态
                            scope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        Backup.import(state.store, text)
                                    }
                                }.onSuccess { count ->
                                    form.reloadFromStore()
                                    state.applyRestoredBackup()
                                    // 本地源缺失等警告一并提示，不静默丢源
                                    val warnings = Backup.lastImportWarnings
                                    form.message = "已恢复 $count 个订阅源，正在刷新…" +
                                        if (warnings.isEmpty()) ""
                                        else "（${warnings.joinToString("；")}）"
                                }.onFailure {
                                    form.message = "恢复失败：${it.message}"
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("确认恢复", fontSize = if (big) 20.sp else 16.sp,
                            fontWeight = FontWeight.Bold)
                    }
                    YtSecondaryButton(
                        onClick = { pendingImport = null },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.focusRequester(importCancelFocus)
                    ) {
                        Text("取消",
                            fontSize = if (big) 20.sp else 16.sp)
                    }
                }
            }
        }
    }
}

/** EPG 自动采用开关 + 当前来源说明（双端共用） */
@Composable
private fun EpgAutoRow(state: AppState, form: SettingsForm, big: Boolean) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(horizontal = 18.dp, vertical = if (big) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("自动采用订阅的 EPG 地址", color = Yt.TextMain,
                fontSize = if (big) 21.sp else 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "订阅 m3u 带节目单地址时自动使用；下方手动填写的优先，清空手动地址则回到自动。" +
                    "节目单有本地缓存，断网也能看。",
                color = Yt.TextSub, fontSize = if (big) 17.sp else 13.sp,
                lineHeight = if (big) 24.sp else 18.sp
            )
            Text(
                "当前节目单来源：${state.epgUrlOrigin}" +
                    if (state.epgUrlInUse.isNotBlank()) {
                        "\n${maskUrlForDisplay(state.epgUrlInUse)}"
                    } else "",
                color = Yt.Accent, fontSize = if (big) 17.sp else 13.sp,
                lineHeight = if (big) 24.sp else 18.sp
            )
            Text(
                "自动采用的节目单地址若为局域网/私有地址会被拒绝（只接受公开地址），" +
                    "节目单出不来时请把地址手动填到下方 EPG 地址栏，手动填写允许私有地址。",
                color = Yt.TextSub, fontSize = if (big) 17.sp else 13.sp,
                lineHeight = if (big) 24.sp else 18.sp
            )
            // 自动 EPG 因私有地址被拒时直接提示：用户不用猜为什么节目单是空的
            if (state.epgPrivateBlocked) {
                Text(
                    "当前自动采用的节目单地址指向私有网络，已被拒绝。请把该地址手动填到下方 EPG 地址栏（手动填写允许私有地址）。",
                    color = Yt.Error, fontSize = if (big) 17.sp else 13.sp,
                    lineHeight = if (big) 24.sp else 18.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }
        YtSwitch(
            checked = form.epgAutoEnabled,
            onCheckedChange = { form.applyEpgAutoEnabled(it) }
        )
    }
}

/** TV 设置：左侧分类导航 + 右侧大字内容，焦点清晰 */
@Composable
fun TvSettings(state: AppState, onSaveRefresh: () -> Unit, onBack: () -> Unit) {
    val form = remember { SettingsForm(state.store) { state.onSourcesChanged() } }
    // 退出设置自动保存文本字段（EPG/UA/Referer），不用记得点「保存并刷新」；
    // saveAll 内先同步外部变更，备份恢复后旧表单不写回覆盖
    DisposableEffect(form) { onDispose { form.saveAll() } }
    // 周期同步外部变更（备份恢复等），表单当场跟随，不等退出才发现
    LaunchedEffect(form) {
        while (true) {
            delay(1000)
            form.syncExternalChanges()
        }
    }
    var section by rememberSaveable { mutableIntStateOf(0) }
    val sections = listOf("订阅源", "节目单", "请求头", "播放", "家长锁", "备份恢复", "关于", "版权与免责")
    // 打开设置初始焦点落当前分类（旋转/重建后恢复到原分类），遥控器立刻可操作
    val sectionFocusers = remember { sections.map { FocusRequester() } }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching {
            sectionFocusers[section.coerceIn(sections.indices)].requestFocus()
        }
    }
    // 右侧内容滚动：切分类回顶，不停留在上一分类的滚动位置
    val contentScroll = rememberScrollState()
    LaunchedEffect(section) { contentScroll.scrollTo(0) }

    Row(Modifier.fillMaxSize().background(Yt.Bg).padding(36.dp)) {
        Column(Modifier.width(284.dp).fillMaxHeight()) {
            Text("云幕直播", color = Yt.TextMain, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text("设置", color = Yt.Accent, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(20.dp))
            // 分类导航可滚动：9 个分类在电视密度下超过一屏，
            // 不滚动时「关于/版权与免责」会被挤出可视区（v0.5.3 修复）。
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
            sections.forEachIndexed { i, name ->
                var focused by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(
                            if (focused || section == i) Yt.Selected else Yt.BtnBg
                        )
                        .border(
                            if (focused) 3.dp else if (section == i) 2.dp else 1.dp,
                            if (focused || section == i) Yt.Cream else Yt.BtnBorder,
                            RoundedCornerShape(16.dp)
                        )
                        .onFocusChanged { focused = it.isFocused } // 焦点只高亮，确认键才切页，避免路过分类就跳页丢位置
                        .focusRequester(sectionFocusers[i])
                        .focusable()
                        .clickable { section = i }
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(10.dp).clip(RoundedCornerShape(5.dp))
                            .background(if (focused || section == i) Yt.OnSelected else Yt.Outline)
                    )
                    Spacer(Modifier.width(14.dp))
                    Text(name, color = if (focused || section == i) Yt.OnSelected else Yt.BtnText,
                        fontSize = 22.sp,
                        fontWeight = if (section == i) FontWeight.Bold else FontWeight.Normal)
                }
            }
            }
            Spacer(Modifier.height(12.dp))
            Text("上下移动 · 确认切换分类 · 返回键回到播放", color = Yt.TextSub, fontSize = 16.sp)
        }
        Spacer(Modifier.width(44.dp))
        Column(
            Modifier.weight(1f).fillMaxHeight().verticalScroll(contentScroll),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            when (section) {
                0 -> {
                    SectionTitle(YtIcons.Layers, "订阅源（m3u / txt）", big = true)
                    if (form.sources.isEmpty()) {
                        Text(
                            "还没有订阅源。本应用不提供内容，请在下方添加自己的 M3U/TXT 订阅地址，" +
                                "例如 https://example.com/iptv.m3u，添加后频道会自动刷新。",
                            color = Yt.TextSub, fontSize = 19.sp, lineHeight = 28.sp
                        )
                    }
                    SourceList(form, big = true)
                    SourceAddForm(form, big = true)
                    SourceAddButtons(form, big = true)
                    Text("扫码添加：手机扫码粘贴地址推送过来，不用遥控器打字；" +
                        "文件导入：从 U 盘/本地文件选 m3u/txt。",
                        color = Yt.TextSub, fontSize = 17.sp, lineHeight = 24.sp)
                }
                1 -> {
                    SectionTitle(Icons.Filled.Info, "节目单 EPG（XMLTV，可留空）", big = true)
                    EpgAutoRow(state, form, big = true)
                    YtTextField(form.epgUrl, { form.updateEpgUrl(it) }, "EPG 地址",
                        Modifier.fillMaxWidth(), fontSize = 19,
                        placeholder = "https://example.com/epg.xml（可留空）",
                        clickToEdit = true)
                    Text("节目单用于显示当前/下一节目和节目指南里的当天节目表，加载失败不影响播放。",
                        color = Yt.TextSub, fontSize = 18.sp, lineHeight = 26.sp)
                }
                2 -> {
                    SectionTitle(Icons.Filled.Info, "全局请求头", big = true)
                    YtTextField(form.globalUa, { form.updateGlobalUa(it) },
                        "User-Agent（频道自带时优先用频道的）", Modifier.fillMaxWidth(), fontSize = 19,
                        clickToEdit = true)
                    YtTextField(form.globalReferer, { form.updateGlobalReferer(it) },
                        "Referer（可留空）", Modifier.fillMaxWidth(), fontSize = 19,
                        clickToEdit = true)
                    Text("只在与播放地址同站时发送，跨站不发送；留空则不发送。",
                        color = Yt.TextSub, fontSize = 17.sp, lineHeight = 24.sp)
                }
                3 -> {
                    SectionTitle(Icons.Filled.Info, "播放", big = true)
                    TvPlaybackSettings(state)
                }
                4 -> {
                    SectionTitle(Icons.Filled.Lock, "家长锁", big = true)
                    ParentalLockSection(state, big = true)
                }
                5 -> {
                    SectionTitle(Icons.Filled.Info, "备份与恢复", big = true)
                    BackupSection(state, form, big = true)
                }
                6 -> {
                    SectionTitle(Icons.Filled.Info, "关于", big = true)
                    AboutBlock(state, big = true, version = AppState.CURRENT_VERSION)
                    Text(
                        "遥控器只需方向键、确认和返回：左右换台，确认打开选台列表，" +
                            "播放中按下呼出快捷工具条（节目指南/收藏/回切/刷新/比例/静音/切线路/设置），" +
                            "返回分层关闭。菜单键也可直达设置，音量键由电视控制。",
                        color = Yt.TextSub, fontSize = 18.sp, lineHeight = 27.sp
                    )
                }
                else -> {
                    SectionTitle(Icons.Filled.Info, "版权与免责声明", big = true)
                    Text("方向键上下逐段滚动阅读，返回键回到播放。",
                        color = Yt.TextSub, fontSize = 17.sp)
                    DeclarationBlock(big = true)
                }
            }
            if (form.message.isNotEmpty()) {
                Text(form.message, color = Yt.Warning, fontSize = 19.sp)
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                YtPrimaryButton(
                    onClick = { form.saveAll(notify = false); onSaveRefresh() },
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("保存并刷新", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
                YtSecondaryButton(onClick = onBack, shape = RoundedCornerShape(16.dp)) {
                    Text("返回播放", fontSize = 21.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** TV 播放设置：启动直达上次频道 / 面板自动关闭时长 / 画面比例（即改即存） */
@Composable
private fun TvPlaybackSettings(state: AppState) {
    val store = state.store
    var startLast by rememberSaveable(store.startLastChannel) {
        mutableStateOf(store.startLastChannel)
    }
    var panelTimeout by rememberSaveable(store.tvPanelTimeoutSec) {
        mutableIntStateOf(store.tvPanelTimeoutSec)
    }
    var aspect by rememberSaveable(store.tvAspectMode) {
        mutableIntStateOf(store.tvAspectMode)
    }

    fun aspectLabel(mode: Int) = when (mode) {
        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL -> "铺满"
        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "裁剪"
        else -> "适应"
    }

    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("启动直达上次频道", color = Yt.TextMain, fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold)
            Text("关闭后每次打开从第一个频道开始", color = Yt.TextSub, fontSize = 17.sp)
        }
        YtSwitch(
            checked = startLast,
            onCheckedChange = { startLast = it; store.startLastChannel = it }
        )
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("自动切换线路", color = Yt.TextMain, fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold)
            Text("卡顿或加载超时自动换到下一条线路，并记住好线路",
                color = Yt.TextSub, fontSize = 17.sp)
        }
        YtSwitch(
            checked = state.autoSwitchEnabled,
            onCheckedChange = { state.updateAutoSwitchEnabled(it) }
        )
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("解码方式：兼容优先", color = Yt.TextMain, fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold)
            Text("关=硬件优先（流畅省电）；开=优先系统软件解码，治花屏、没声音，切换后自动重播当前频道",
                color = Yt.TextSub, fontSize = 17.sp, lineHeight = 24.sp)
        }
        YtSwitch(
            checked = state.preferSoftwareDecoder,
            onCheckedChange = { state.updatePreferSoftwareDecoder(it) }
        )
    }
    TvSettingCycleRow(
        label = "频道面板自动关闭",
        value = if (panelTimeout <= 0) "不自动关闭" else "$panelTimeout 秒无操作",
        onClick = {
            panelTimeout = when (panelTimeout) {
                10 -> 15; 15 -> 30; 30 -> 60; 60 -> 0; else -> 10
            }
            store.tvPanelTimeoutSec = panelTimeout
        }
    )
    TvSettingCycleRow(
        label = "画面比例",
        value = aspectLabel(aspect),
        onClick = {
            aspect = when (aspect) {
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT ->
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL ->
                    androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            store.tvAspectMode = aspect
        }
    )
    Text("画面比例也可在频道面板顶部点「画面比例」按钮切换。以上设置即改即存。",
        color = Yt.TextSub, fontSize = 17.sp, lineHeight = 25.sp)
}

@Composable
private fun TvSettingCycleRow(label: String, value: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (focused) Yt.Selected else Yt.BtnBg)
            .border(
                if (focused) 3.dp else 1.dp,
                if (focused) Yt.Cream else Yt.BtnBorder,
                RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = if (focused) Yt.OnSelected else Yt.BtnText, fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(value, color = if (focused) Yt.OnSelected else Yt.Accent, fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(12.dp))
        Text("确认切换", color = if (focused) Yt.OnSelected else Yt.TextSub, fontSize = 16.sp)
    }
}

/** 手机设置：表单卡片式 */
@Composable
fun PhoneSettings(state: AppState, onSaveRefresh: () -> Unit, onBack: () -> Unit) {
    val form = remember { SettingsForm(state.store) { state.onSourcesChanged() } }
    // 退出设置自动保存文本字段（EPG/UA/Referer），切标签/返回都不丢；
    // saveAll 内先同步外部变更，备份恢复后旧表单不写回覆盖
    DisposableEffect(form) { onDispose { form.saveAll() } }
    LaunchedEffect(form) {
        while (true) {
            delay(1000)
            form.syncExternalChanges()
        }
    }
    var showDeclaration by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showDeclaration) { showDeclaration = false }
    if (showDeclaration) {
        Column(Modifier.fillMaxSize().background(Yt.Bg)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                YtIconButton(onClick = { showDeclaration = false }) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回设置", tint = Yt.TextMain)
                }
                Text("版权与免责声明", color = Yt.TextMain, fontSize = 22.sp,
                    fontWeight = FontWeight.Bold)
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                DeclarationBlock(big = false)
                Spacer(Modifier.height(24.dp))
            }
        }
        return
    }
    // imePadding：软键盘弹出时表单上移，输入框和保存按钮不被键盘遮住
    Column(Modifier.fillMaxSize().background(Yt.Bg).imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            YtIconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = Yt.TextMain)
            }
            Text("设置", color = Yt.TextMain, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SectionTitle(YtIcons.Layers, "订阅源（m3u / txt）", big = false)
            if (form.sources.isEmpty()) {
                Text(
                    "还没有订阅源。本应用不提供内容，请在下方添加自己的 M3U/TXT 订阅地址，" +
                        "例如 https://example.com/iptv.m3u，添加后频道会自动刷新。",
                    color = Yt.TextSub, fontSize = 15.sp, lineHeight = 22.sp
                )
            }
            SourceList(form, big = false)
            SourceAddForm(form, big = false)

            SourceAddButtons(form, big = false)

            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Info, "节目单 EPG（XMLTV，可留空）", big = false)
            EpgAutoRow(state, form, big = false)
            YtTextField(form.epgUrl, { form.updateEpgUrl(it) }, "EPG 地址", Modifier.fillMaxWidth(),
                placeholder = "https://example.com/epg.xml（可留空）")

            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Info, "全局请求头", big = false)
            YtTextField(form.globalUa, { form.updateGlobalUa(it) },
                "User-Agent（频道自带时优先用频道的）", Modifier.fillMaxWidth())
            YtTextField(form.globalReferer, { form.updateGlobalReferer(it) },
                "Referer（可留空）", Modifier.fillMaxWidth())
            Text("只在与播放地址同站时发送，跨站不发送；留空则不发送。",
                color = Yt.TextSub, fontSize = 13.sp, lineHeight = 18.sp)

            if (form.message.isNotEmpty()) {
                Text(form.message, color = Yt.Warning, fontSize = 15.sp)
            }
            YtPrimaryButton(
                onClick = { form.saveAll(notify = false); onSaveRefresh() },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("保存并刷新", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }

            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Info, "播放", big = false)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自动切换线路", color = Yt.TextMain, fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("卡顿或加载超时自动换到下一条线路，并记住好线路",
                        color = Yt.TextSub, fontSize = 13.sp, lineHeight = 19.sp)
                }
                YtSwitch(
                    checked = state.autoSwitchEnabled,
                    onCheckedChange = { state.updateAutoSwitchEnabled(it) }
                )
            }

            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("解码方式：兼容优先", color = Yt.TextMain, fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("关=硬件优先；开=优先系统软件解码，治花屏、没声音",
                        color = Yt.TextSub, fontSize = 13.sp, lineHeight = 19.sp)
                }
                YtSwitch(
                    checked = state.preferSoftwareDecoder,
                    onCheckedChange = { state.updatePreferSoftwareDecoder(it) }
                )
            }

            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Lock, "家长锁", big = false)
            ParentalLockSection(state, big = false)

            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Info, "备份与恢复", big = false)
            BackupSection(state, form, big = false)


            Spacer(Modifier.height(6.dp))
            SectionTitle(Icons.Filled.Info, "关于", big = false)
            AboutBlock(state, big = false, version = AppState.CURRENT_VERSION)
            YtSecondaryButton(
                onClick = { showDeclaration = true },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Icon(Icons.Filled.Info, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("版权与免责声明（GPL-3.0）",
                    fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** EPG 日期标签：今天 / 明天 / 后天 / 周X(M月d日) */
internal fun epgDayLabel(offset: Int): String = when (offset) {
    -1 -> "昨天"
    0 -> "今天"
    1 -> "明天"
    2 -> "后天"
    else -> {
        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, offset)
        val week = listOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")[
            cal.get(java.util.Calendar.DAY_OF_WEEK) - 1]
        "$week(${cal.get(java.util.Calendar.MONTH) + 1}月" +
            "${cal.get(java.util.Calendar.DAY_OF_MONTH)}日)"
    }
}

/** 节目播出时刻标签，如 12月17日 20:00 */
internal fun programmeWhenLabel(programme: Programme): String {
    val cal = java.util.Calendar.getInstance().apply { timeInMillis = programme.startMs }
    return "${cal.get(java.util.Calendar.MONTH) + 1}月" +
        "${cal.get(java.util.Calendar.DAY_OF_MONTH)}日 ${fmtTime(programme.startMs)}"
}

internal fun sortModeLabel(mode: Int): String = when (mode) {
    1 -> "名称"
    2 -> "收藏优先"
    else -> "默认"
}

/**
 * 点击节目的统一动作：正在播→直播；已播且可回看→回看；
 * 已播不可回看/未来节目→提示。返回 true 表示已开始播放。
 */
internal fun handleProgrammeAction(
    state: AppState,
    channel: Channel,
    programme: Programme,
    onToast: (String) -> Unit
): Boolean {
    val now = System.currentTimeMillis()
    return when {
        now in programme.startMs until programme.stopMs -> {
            state.playChannel(channel)
            true
        }
        programme.stopMs <= now -> {
            if (state.canCatchup(channel)) {
                if (state.playCatchup(channel, programme)) {
                    true
                } else {
                    // 被家长锁拦截时 PIN 弹窗会接管，不再叠加失败提示
                    if (!state.isLocked(channel)) {
                        onToast("回看启动失败，请稍后再试")
                    }
                    false
                }
            } else {
                onToast("「${programme.title}」已播出，此频道不支持回看")
                false
            }
        }
        else -> {
            val added = state.toggleReminder(channel, programme)
            onToast(if (added)
                "已预约「${programme.title}」，${programmeWhenLabel(programme)} 开始前提醒（应用运行中）"
            else "已取消预约「${programme.title}」")
            false
        }
    }
}

/** 节目状态标记：正在播 / 可回看 / 已播 / 未播 */
internal fun programmeBadge(state: AppState, channel: Channel, programme: Programme): String {
    val now = System.currentTimeMillis()
    return when {
        now in programme.startMs until programme.stopMs -> "正在播"
        programme.stopMs <= now ->
            if (state.canCatchup(channel)) "可回看" else "已播"
        else -> "未播"
    }
}

/**
 * 4 位 PIN 输入弹窗（TV / 手机共享）。
 * TV：屏幕数字键盘方向键选择 + 遥控器数字键直输；手机：系统数字键盘。
 * 输满 4 位自动调用 onPin 校验：返回 null 表示成功（调用方负责关闭弹窗），
 * 返回错误文案则显示提示并清空重输。
 */
@Composable
internal fun PinEntryDialog(
    title: String,
    subtitle: String,
    big: Boolean,
    onCancel: () -> Unit,
    onPin: (String) -> String?
) {
    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun submit(pin: String) {
        val err = onPin(pin)
        if (err != null) {
            error = err
            entered = ""
        }
    }
    fun appendDigit(digit: String) {
        if (entered.length >= 4) return
        error = null
        val next = entered + digit
        entered = next
        if (next.length == 4) submit(next)
    }
    BackHandler { onCancel() }
    // 用 Dialog 窗口承载：设置页滚动列、TV 面板、全屏等任意层级都能全屏覆盖
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onCancel,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
    Box(
        Modifier.fillMaxSize().background(Yt.Bg.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember {
                    androidx.compose.foundation.interaction.MutableInteractionSource()
                },
                indication = null
            ) { }
            .then(
                if (big) Modifier.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        val digit = when (event.key) {
                            Key.Zero -> "0"; Key.One -> "1"; Key.Two -> "2"
                            Key.Three -> "3"; Key.Four -> "4"; Key.Five -> "5"
                            Key.Six -> "6"; Key.Seven -> "7"; Key.Eight -> "8"
                            Key.Nine -> "9"
                            else -> null
                        }
                        when {
                            digit != null -> { appendDigit(digit); true }
                            event.key == Key.Backspace -> {
                                entered = entered.dropLast(1); true
                            }
                            else -> false
                        }
                    }
                } else Modifier
            )
            .imePadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = if (big) 560.dp else 340.dp)
                .clip(RoundedCornerShape(26.dp)).background(Yt.Panel)
                .border(1.dp, Yt.Outline, RoundedCornerShape(26.dp))
                .padding(if (big) 36.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (big) 16.dp else 12.dp)
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null, tint = Yt.Accent,
                modifier = Modifier.size(if (big) 44.dp else 34.dp))
            Text(title, color = Yt.TextMain,
                fontSize = if (big) 30.sp else 21.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Yt.TextSub,
                fontSize = if (big) 19.sp else 14.sp,
                lineHeight = if (big) 27.sp else 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(4) { i ->
                    Box(
                        Modifier.size(if (big) 26.dp else 20.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(
                                if (i < entered.length) Yt.Accent
                                else Yt.Outline.copy(alpha = 0.45f)
                            )
                            .border(
                                1.dp,
                                if (i < entered.length) Yt.Accent else Yt.Outline,
                                RoundedCornerShape(13.dp)
                            )
                    )
                }
            }
            error?.let {
                Text(it, color = Yt.Error, fontSize = if (big) 19.sp else 14.sp,
                    fontWeight = FontWeight.SemiBold)
            }
            if (big) {
                val firstKeyFocus = remember { FocusRequester() }
                // PIN 弹窗初始焦点落数字键盘中心键（5），方向键立刻可用
                LaunchedEffect(Unit) {
                    delay(80)
                    runCatching { firstKeyFocus.requestFocus() }
                }
                listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9")
                ).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { digit ->
                            PinKey(
                                label = digit,
                                focusRequester = if (digit == "5") firstKeyFocus else null
                            ) { appendDigit(digit) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    PinKey(label = "清空") { entered = ""; error = null }
                    PinKey(label = "0") { appendDigit("0") }
                    PinKey(label = "删除") { entered = entered.dropLast(1) }
                }
                Text("方向键选数字、确认输入，也可直接按遥控器数字键；返回键取消。",
                    color = Yt.TextSub, fontSize = 16.sp)
            } else {
                val pinFieldFocus = remember { FocusRequester() }
                // PIN 弹窗打开即聚焦输入框并弹数字键盘，不用再点一下
                LaunchedEffect(Unit) {
                    delay(80)
                    runCatching { pinFieldFocus.requestFocus() }
                }
                OutlinedTextField(
                    value = entered,
                    onValueChange = { value ->
                        val digits = value.filter { it.isDigit() }.take(4)
                        error = null
                        entered = digits
                        if (digits.length == 4) submit(digits)
                    },
                    label = { Text("4 位数字 PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Yt.Accent,
                        unfocusedBorderColor = Yt.Outline,
                        focusedLabelColor = Yt.Accent,
                        unfocusedLabelColor = Yt.TextSub,
                        focusedTextColor = Yt.TextMain,
                        unfocusedTextColor = Yt.TextMain,
                        cursorColor = Yt.Accent,
                        focusedContainerColor = Yt.Card,
                        unfocusedContainerColor = Yt.Card
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(pinFieldFocus)
                )
            }
            YtSecondaryButton(onClick = onCancel, shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("取消", fontSize = if (big) 20.sp else 16.sp)
            }
        }
    }
    }
}

@Composable
private fun PinKey(
    label: String,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier.width(118.dp).height(72.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (focused) Yt.Selected else Yt.BtnBg)
            .border(
                if (focused) 3.dp else 1.dp,
                if (focused) Yt.Cream else Yt.BtnBorder,
                RoundedCornerShape(16.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusable()
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (focused) Yt.OnSelected else Yt.BtnText, fontSize = 27.sp, fontWeight = FontWeight.Bold)
    }
}

/** 添加订阅表单：手动输入 M3U/TXT 订阅地址（双端共用；扫码/文件导入在订阅区另有按钮） */
@Composable
private fun SourceAddForm(form: SettingsForm, big: Boolean) {
    val fs = if (big) 19 else 16
    if (big) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            YtTextField(form.newName, { form.newName = it }, "新源名称",
                Modifier.width(300.dp), fontSize = fs, clickToEdit = true)
            YtTextField(form.newUrl, { form.newUrl = it }, "订阅地址",
                Modifier.weight(1f), fontSize = fs,
                placeholder = "https://example.com/iptv.m3u", clickToEdit = true)
        }
    } else {
        YtTextField(form.newName, { form.newName = it }, "新源名称",
            Modifier.fillMaxWidth(), fontSize = fs)
        YtTextField(form.newUrl, { form.newUrl = it }, "订阅地址",
            Modifier.fillMaxWidth(), fontSize = fs,
            placeholder = "https://example.com/iptv.m3u")
    }
    YtPrimaryButton(
        onClick = { form.addSource() },
        shape = RoundedCornerShape(14.dp),
        modifier = if (big) Modifier else Modifier.fillMaxWidth()
    ) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("添加订阅源", fontSize = fs.sp, fontWeight = FontWeight.Bold)
    }
}

/** 家长锁设置节：设置/修改/关闭 PIN、锁定设置页、锁定分组（双端共用） */
@Composable
private fun ParentalLockSection(state: AppState, big: Boolean) {
    var flow by remember { mutableStateOf<String?>(null) }
    var stage by remember { mutableIntStateOf(0) }
    var firstPin by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var lockSettings by remember(state.lockSettingsEnabled) {
        mutableStateOf(state.lockSettingsEnabled)
    }
    // 待解锁分组（验 PIN 通过后才真正解锁）
    var pendingUnlockGroup by remember { mutableStateOf<String?>(null) }
    val primaryFocus = remember { FocusRequester() }
    var flowWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(flow) {
        // PIN 弹窗关闭后焦点回到家长锁主按钮，不丢到分类栏
        if (flow == null && flowWasOpen && big) {
            delay(60)
            runCatching { primaryFocus.requestFocus() }
        }
        flowWasOpen = flow != null
    }
    val fs = if (big) 19 else 15

    fun startFlow(name: String) {
        flow = name
        stage = 0
        firstPin = ""
        message = ""
    }

    Text(
        if (state.pinEnabled) "家长锁已开启：被锁频道/分组播放前需输入 PIN。"
        else "用 4 位 PIN 锁定频道、分组或设置页，防止孩子误看误改。",
        color = Yt.TextSub, fontSize = fs.sp, lineHeight = (fs + 7).sp
    )
    if (!state.pinEnabled) {
        YtPrimaryButton(
            onClick = { startFlow("set") },
            shape = RoundedCornerShape(14.dp),
            modifier = (if (big) Modifier else Modifier.fillMaxWidth())
                .focusRequester(primaryFocus)
        ) {
            Icon(Icons.Filled.Lock, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("设置家长锁 PIN", fontSize = fs.sp, fontWeight = FontWeight.Bold)
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            YtPrimaryButton(
                onClick = { startFlow("change") },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.focusRequester(primaryFocus)
            ) {
                Icon(Icons.Filled.Lock, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("修改 PIN", fontSize = fs.sp, fontWeight = FontWeight.Bold)
            }
            YtSecondaryButton(
                onClick = { startFlow("disable") },
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text("关闭家长锁", fontSize = fs.sp,
                    fontWeight = FontWeight.Bold)
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Yt.Card)
                .padding(horizontal = 18.dp, vertical = if (big) 16.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("锁定设置页", color = Yt.TextMain,
                    fontSize = (fs + 1).sp, fontWeight = FontWeight.SemiBold)
                Text("进入设置前需输入 PIN（本次运行解锁后不再重复询问）。",
                    color = Yt.TextSub, fontSize = (fs - 2).sp, lineHeight = (fs + 4).sp)
            }
            YtSwitch(
                checked = lockSettings,
                onCheckedChange = { enabled ->
                    if (enabled) {
                        lockSettings = true
                        state.updateLockSettingsEnabled(true)
                    } else {
                        // 关闭锁定设置页属于解锁操作：先验 PIN，通过才关
                        startFlow("unlockSettings")
                    }
                }
            )
        }
        Text("锁定分组（整组频道播放前需输入 PIN）", color = Yt.TextMain,
            fontSize = (fs + 1).sp, fontWeight = FontWeight.SemiBold)
        val lockableGroups = remember(state.channels) {
            state.groups().filter { it !in listOf("全部", "收藏", "最近", "已隐藏") }
        }
        if (lockableGroups.isEmpty()) {
            Text("还没有订阅分组，添加订阅源后可在这里锁定分组。",
                color = Yt.TextSub, fontSize = fs.sp)
        }
        lockableGroups.forEach { group ->
          key(group) {
            val locked = state.lockedGroups.contains(group)
            var focused by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(if (big && focused) Yt.Selected else Yt.BtnBg)
                    .border(
                        if (big && focused) 3.dp else 1.dp,
                        if (big && focused) Yt.Cream else Yt.BtnBorder,
                        RoundedCornerShape(16.dp)
                    )
                    .onFocusChanged { focused = it.isFocused }
                    .focusable()
                    .clickable {
                        if (locked) {
                            // 解锁分组先验 PIN，通过才解锁
                            pendingUnlockGroup = group
                            startFlow("unlockGroup")
                        } else {
                            state.toggleLockedGroup(group)
                        }
                    }
                    .padding(horizontal = 18.dp, vertical = if (big) 15.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Filled.Lock, contentDescription = null,
                    tint = if (big && focused) Yt.OnSelected else if (locked) Yt.Accent else Yt.TextSub.copy(alpha = 0.5f),
                    modifier = Modifier.size(if (big) 24.dp else 20.dp)
                )
                Spacer(Modifier.width(12.dp))
                Text(group, color = if (big && focused) Yt.OnSelected else Yt.BtnText, fontSize = (fs + 1).sp,
                    fontWeight = if (locked) FontWeight.Bold else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (locked) {
                    Icon(Icons.Filled.Check, contentDescription = "已锁定",
                        tint = Yt.Accent, modifier = Modifier.size(if (big) 24.dp else 20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("已锁定", color = Yt.Accent, fontSize = fs.sp,
                        fontWeight = FontWeight.Bold)
                } else {
                    Text("未锁定", color = Yt.TextSub, fontSize = fs.sp)
                }
            }
          }
        }
    }
    if (message.isNotEmpty()) {
        Text(message, color = Yt.Accent, fontSize = fs.sp, fontWeight = FontWeight.SemiBold)
    }
    Text(
        "锁定单个频道：手机长按频道选「锁定频道」，TV 在频道面板顶部点「锁定频道」。" +
            "解锁只在本次运行内有效，重启应用后恢复锁定。" +
            "忘记 PIN 无法找回，只能清除应用数据后重新设置（订阅与收藏也会被清除）。",
        color = Yt.TextSub, fontSize = (fs - 1).sp, lineHeight = (fs + 6).sp
    )

    flow?.let { currentFlow ->
        val title = when (currentFlow) {
            "set" -> "设置家长锁 PIN"
            "change" -> "修改 PIN"
            "unlockGroup" -> "解锁分组"
            "unlockSettings" -> "关闭锁定设置页"
            else -> "关闭家长锁"
        }
        val subtitle = when {
            currentFlow == "set" && stage == 0 -> "请输入新的 4 位数字 PIN。"
            currentFlow == "set" -> "请再次输入相同的 PIN 确认。"
            currentFlow == "change" && stage == 0 -> "请输入原来的 PIN。"
            currentFlow == "change" && stage == 1 -> "请输入新的 4 位数字 PIN。"
            currentFlow == "change" -> "请再次输入新 PIN 确认。"
            currentFlow == "unlockGroup" ->
                "输入 PIN 后解锁分组「${pendingUnlockGroup ?: ""}」。"
            currentFlow == "unlockSettings" ->
                "输入 PIN 后关闭「锁定设置页」，进入设置将不再询问。"
            else -> "输入 PIN 后关闭家长锁，锁定的频道与分组将全部解锁。"
        }
        key(currentFlow, stage) {
            PinEntryDialog(
                title = title,
                subtitle = subtitle,
                big = big,
                onCancel = { flow = null; pendingUnlockGroup = null },
                onPin = { pin ->
                    when (currentFlow) {
                        "set" -> when {
                            stage == 0 -> { firstPin = pin; stage = 1; null }
                            pin != firstPin -> {
                                stage = 0; firstPin = ""
                                "两次输入不一致，请重新设置"
                            }
                            state.setPin(pin) -> {
                                flow = null; message = "家长锁已开启。"; null
                            }
                            else -> "设置失败，请重试"
                        }
                        "change" -> when {
                            stage == 0 ->
                                if (state.verifyPin(pin)) { stage = 1; null }
                                else "原 PIN 不正确"
                            stage == 1 -> { firstPin = pin; stage = 2; null }
                            pin != firstPin -> {
                                stage = 1; firstPin = ""
                                "两次输入不一致，请重新输入新 PIN"
                            }
                            state.setPin(pin) -> {
                                flow = null; message = "PIN 已修改。"; null
                            }
                            else -> "修改失败，请重试"
                        }
                        "unlockGroup" ->
                            if (state.verifyPin(pin)) {
                                pendingUnlockGroup?.let { group ->
                                    if (state.lockedGroups.contains(group)) {
                                        state.toggleLockedGroup(group)
                                    }
                                    message = "已解锁分组「$group」。"
                                }
                                pendingUnlockGroup = null
                                flow = null
                                null
                            } else {
                                "PIN 不正确"
                            }
                        "unlockSettings" ->
                            if (state.verifyPin(pin)) {
                                lockSettings = false
                                state.updateLockSettingsEnabled(false)
                                flow = null
                                message = "已关闭锁定设置页。"
                                null
                            } else {
                                "PIN 不正确"
                            }
                        else ->
                            if (state.verifyPin(pin)) {
                                state.clearPin()
                                flow = null
                                message = "家长锁已关闭。"
                                null
                            } else {
                                "PIN 不正确"
                            }
                    }
                }
            )
        }
    }
}
