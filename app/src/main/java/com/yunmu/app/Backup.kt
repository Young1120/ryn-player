package com.yunmu.app

import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地备份/恢复：订阅源、EPG 地址、收藏、最近、设置、好线路、音轨记忆导出为 JSON，
 * 经系统文件选择器（SAF）保存/读取。
 * 本地文件导入的订阅会把文件内容一并写入备份，换机恢复后仍可用。
 * 备份含订阅地址，请妥善保管，不要分享给他人。
 * 家长锁 PIN 的 hash/salt 不导出（避免离线破解），恢复后需重新设置 PIN。
 */
object Backup {

    const val APP_TAG = "yunmu-live-backup"
    const val FORMAT_VERSION = 1

    data class Summary(
        val sourceCount: Int,
        val favoriteCount: Int,
        val exportedAt: String,
        /** 备份里本地文件源缺内容、恢复时将被跳过的数量 */
        val missingLocalCount: Int = 0,
        /** 缺失的本地源名称（供恢复前提示用户） */
        val missingLocalSources: List<String> = emptyList()
    )

    /** 恢复结果报告：恢复数 + 缺失本地源等警告（import 的 Int 返回值带不了这些信息） */
    data class ImportReport(
        val sourceCount: Int,
        val missingLocalSources: List<String> = emptyList(),
        val warnings: List<String> = emptyList()
    )

    /** 最近一次 import 的警告（本地源缺失等），供只拿到 Int 返回值的调用方读取提示 */
    var lastImportWarnings: List<String> = emptyList()
        private set

    /** 导出为 JSON 文本。localContent 按订阅 url 取本地文件内容（非本地源返回 null）。 */
    fun export(store: Store, favorites: Collection<String>, recent: List<String>): String {
        val sources = JSONArray()
        store.loadSources().forEach { src ->
            val obj = JSONObject()
                .put("name", src.name)
                .put("url", src.url)
                .put("enabled", src.enabled)
            if (store.isLocalSource(src.url)) {
                val content = store.readLocalSource(src.url)
                if (content != null) {
                    obj.put("content", content)
                } else {
                    // 本地文件已缺失：明确标记，恢复时提示而不是静默丢弃
                    obj.put("contentMissing", true)
                }
            }
            sources.put(obj)
        }
        val root = JSONObject()
            .put("app", APP_TAG)
            .put("version", FORMAT_VERSION)
            .put("exportedAt", java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm", java.util.Locale.ROOT
            ).format(java.util.Date()))
            .put("sources", sources)
            .put("epgUrl", store.epgUrl)
            .put("epgAutoEnabled", store.epgAutoEnabled)
            .put("globalUserAgent", store.globalUserAgent)
            .put("globalReferer", store.globalReferer)
            .put("favorites", JSONArray(favorites.toList()))
            .put(
                "favoriteOrder",
                JSONArray(store.loadFavoriteOrder().ifEmpty { favorites.toList() })
            )
            .put("hiddenChannels", JSONArray(store.loadHiddenChannels().toList()))
            .put("channelSortMode", store.channelSortMode)
            .put("lockedGroups", JSONArray(store.loadLockedGroups().toList()))
            .put("lockedChannels", JSONArray(store.loadLockedChannels().toList()))
            .put("recent", JSONArray(recent))
            .put(
                "reminders", JSONArray().also { arr ->
                    store.loadReminders().forEach { r ->
                        arr.put(
                            JSONObject()
                                .put("channelKey", r.channelKey)
                                .put("channelName", r.channelName)
                                .put("title", r.title)
                                .put("startMs", r.startMs)
                        )
                    }
                }
            )
            .put("preferredLines", JSONObject(store.loadPreferredLines()))
            .put("trackPrefs", JSONObject(store.loadTrackPrefs()))
            .put(
                "settings", JSONObject()
                    .put("autoSwitchLine", store.autoSwitchLine)
                    .put("startLastChannel", store.startLastChannel)
                    .put("tvPanelTimeoutSec", store.tvPanelTimeoutSec)
                    .put("tvAspectMode", store.tvAspectMode)
                    .put("autoCheckUpdate", store.autoCheckUpdate)
                    .put("lockSettings", store.lockSettings)
                    .put("preferSoftwareDecoder", store.preferSoftwareDecoder)
                    // PIN 的 hash/salt 不导出，恢复后需重新设置 PIN
            )
        return root.toString(2)
    }

    /** 只校验与汇总，不写入。格式不对返回 null。 */
    fun inspect(text: String): Summary? {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (root.optString("app") != APP_TAG) return null
        if (root.optInt("version", 0) !in 1..FORMAT_VERSION) return null
        val sources = root.optJSONArray("sources") ?: return null
        var recoverable = 0
        val missingLocal = mutableListOf<String>()
        for (i in 0 until sources.length()) {
            val o = sources.optJSONObject(i) ?: continue
            val type = o.optString("type")
            if (type.isNotBlank() && type != "m3u") continue
            val url = o.optString("url")
            val content = o.optString("content")
            when {
                url.startsWith("http://") || url.startsWith("https://") ||
                    content.isNotBlank() -> recoverable++
                // 本地源但备份里没带内容：恢复不了，记名提示
                url.startsWith(Store.LOCAL_PREFIX) || o.optBoolean("contentMissing") ->
                    missingLocal += o.optString("name", "本地文件")
            }
        }
        if (recoverable == 0) return null
        return Summary(
            sourceCount = recoverable,
            favoriteCount = jsonStringList(root.optJSONArray("favorites")).size,
            exportedAt = root.optString("exportedAt", "未知时间"),
            missingLocalCount = missingLocal.size,
            missingLocalSources = missingLocal
        )
    }

    /**
     * 恢复备份，覆盖现有订阅/收藏/设置。调用方须先 inspect 并经用户确认。
     * 返回恢复的订阅数；格式不对抛 IllegalArgumentException。
     * 本地源缺失等警告见 lastImportWarnings（或用 importWithReport 直接拿报告）。
     */
    fun import(store: Store, text: String): Int = importWithReport(store, text).sourceCount

    /**
     * 原子恢复：
     * 1) 先全部校验并构造恢复计划，校验不过不碰现有数据；
     * 2) 本地源文件先写好（新建文件单独跟踪），写失败删掉新建文件、现有数据不动；
     * 3) 再统一落 prefs，落盘中途异常则回滚旧订阅/设置并删新建文件；
     * 4) 全部成功后才清理旧本地文件与旧缓存（孤儿文件/缓存一并清）。
     * 本地源在备份里缺内容时跳过该源并在报告 warnings 里点名，不静默丢弃。
     */
    fun importWithReport(store: Store, text: String): ImportReport {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: throw IllegalArgumentException("不是有效的备份文件")
        if (root.optString("app") != APP_TAG ||
            root.optInt("version", 0) !in 1..FORMAT_VERSION
        ) throw IllegalArgumentException("不是云幕直播的备份文件")

        // ---- 阶段 1：构造计划（不写任何数据）----
        val planned = mutableListOf<PlannedSource>()
        val missingLocal = mutableListOf<String>()
        val arr = root.optJSONArray("sources") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "订阅源").ifBlank { "订阅源" }
            val url = o.optString("url")
            val enabled = o.optBoolean("enabled", true)
            val content = o.optString("content")
            // 旧备份的非 m3u 类型账号登录订阅已不支持，忽略其凭证字段并跳过
            val type = o.optString("type")
            when {
                type.isNotBlank() && type != "m3u" -> Unit
                content.isNotBlank() && (store.isLocalSource(url) || url.isBlank()) ->
                    planned += PlannedSource(name, url, enabled, content)
                url.startsWith("http://") || url.startsWith("https://") ->
                    planned += PlannedSource(name, url, enabled, null)
                store.isLocalSource(url) || o.optBoolean("contentMissing") ->
                    missingLocal += name
                // 其他 scheme 一律丢弃，不导入不可信地址
            }
        }
        if (planned.isEmpty()) {
            val hint = if (missingLocal.isNotEmpty()) {
                "（本地源「${missingLocal.joinToString("、")}」在备份里缺文件内容，无法恢复）"
            } else ""
            throw IllegalArgumentException("备份里没有可恢复的订阅源$hint")
        }
        val warnings = if (missingLocal.isNotEmpty()) {
            listOf(
                "本地源「${missingLocal.joinToString("、")}」在备份里缺文件内容，已跳过，" +
                    "请重新从文件导入"
            )
        } else emptyList()

        // 预解析其余字段（解析异常在动数据之前暴露）
        val favorites = jsonStringList(root.optJSONArray("favorites")).toSet()
        val favoriteOrder = jsonStringList(root.optJSONArray("favoriteOrder"))
        val hidden = jsonStringList(root.optJSONArray("hiddenChannels")).toSet()
        val lockedGroups = jsonStringList(root.optJSONArray("lockedGroups")).toSet()
        val lockedChannels = jsonStringList(root.optJSONArray("lockedChannels")).toSet()
        val recent = jsonStringList(root.optJSONArray("recent"))
        val preferredLines = jsonStringMap(root.optJSONObject("preferredLines"))
        val trackPrefs = jsonStringMap(root.optJSONObject("trackPrefs"))
        val reminders = root.optJSONArray("reminders")?.let { remArr ->
            (0 until remArr.length()).mapNotNull { i ->
                val o = remArr.optJSONObject(i) ?: return@mapNotNull null
                ReminderRecord(
                    channelKey = o.optString("channelKey"),
                    channelName = o.optString("channelName"),
                    title = o.optString("title"),
                    startMs = o.optLong("startMs")
                ).takeIf { it.channelKey.isNotBlank() && it.startMs > 0 }
            }
        }

        // ---- 旧状态快照（回滚用）----
        val oldSources = store.loadSources()
        val oldEpgUrl = store.epgUrl
        val oldEpgAutoEnabled = store.epgAutoEnabled
        val oldUa = store.globalUserAgent
        val oldReferer = store.globalReferer
        val oldFavorites = store.loadStringSet("favorites")
        val oldFavoriteOrder = store.loadFavoriteOrder()
        val oldHidden = store.loadHiddenChannels()
        val oldSortMode = store.channelSortMode
        val oldLockedGroups = store.loadLockedGroups()
        val oldLockedChannels = store.loadLockedChannels()
        val oldRecent = store.loadRecent()
        val oldPreferred = store.loadPreferredLines()
        val oldTrackPrefs = store.loadTrackPrefs()
        val oldReminders = store.loadReminders()
        val oldSettings = listOf(
            store.autoSwitchLine, store.startLastChannel, store.autoCheckUpdate,
            store.lockSettings, store.preferSoftwareDecoder
        )
        val oldPanelTimeout = store.tvPanelTimeoutSec
        val oldAspectMode = store.tvAspectMode

        // ---- 阶段 2：先写本地源文件 ----
        val createdLocalUrls = mutableListOf<String>()
        val sources = mutableListOf<SourceConfig>()
        try {
            for (p in planned) {
                if (p.localContent != null) {
                    val created = store.importLocalSource(p.name, p.localContent)
                        .copy(enabled = p.enabled)
                    createdLocalUrls += created.url
                    sources += created
                } else {
                    sources += SourceConfig(p.name, p.url, p.enabled)
                }
            }
        } catch (e: Exception) {
            createdLocalUrls.forEach { store.deleteLocalSourceFile(it) }
            throw IllegalArgumentException("恢复本地订阅文件失败：${e.message}", e)
        }

        // ---- 阶段 3：统一落 prefs，异常回滚 ----
        try {
            store.saveSources(sources, deleteRemovedCaches = false)
            store.epgUrl = root.optString("epgUrl")
            store.epgAutoEnabled = root.optBoolean("epgAutoEnabled", true)
            store.globalUserAgent = root.optString("globalUserAgent")
                .ifBlank { Store.DEFAULT_UA }
            store.globalReferer = root.optString("globalReferer")
            store.saveStringSet("favorites", favorites)
            store.saveFavoriteOrder(favoriteOrder)
            store.saveHiddenChannels(hidden)
            store.channelSortMode = root.optInt("channelSortMode", 0)
            store.saveLockedGroups(lockedGroups)
            store.saveLockedChannels(lockedChannels)
            store.saveRecent(recent)
            store.savePreferredLines(preferredLines)
            store.saveTrackPrefs(trackPrefs)
            root.optJSONObject("settings")?.let { s ->
                store.autoSwitchLine = s.optBoolean("autoSwitchLine", true)
                store.startLastChannel = s.optBoolean("startLastChannel", true)
                store.tvPanelTimeoutSec = s.optInt("tvPanelTimeoutSec", 15)
                store.tvAspectMode = s.optInt("tvAspectMode", 0)
                store.autoCheckUpdate = s.optBoolean("autoCheckUpdate", false)
                store.lockSettings = s.optBoolean("lockSettings", false)
                // 旧备份无此字段时保留本机现值，不误改解码方式
                if (s.has("preferSoftwareDecoder")) {
                    store.preferSoftwareDecoder = s.optBoolean("preferSoftwareDecoder", false)
                }
                // PIN 不在备份内，不触碰现有 pin_salt/pin_hash
            }
            // 预约提醒：备份带了才覆盖恢复（旧备份无此字段保留本机预约）
            if (reminders != null) store.saveReminders(reminders)
        } catch (e: Exception) {
            // 回滚旧状态并删掉本次新建的本地文件
            runCatching {
                store.saveSources(oldSources, deleteRemovedCaches = false)
                store.epgUrl = oldEpgUrl
                store.epgAutoEnabled = oldEpgAutoEnabled
                store.globalUserAgent = oldUa
                store.globalReferer = oldReferer
                store.saveStringSet("favorites", oldFavorites)
                store.saveFavoriteOrder(oldFavoriteOrder)
                store.saveHiddenChannels(oldHidden)
                store.channelSortMode = oldSortMode
                store.saveLockedGroups(oldLockedGroups)
                store.saveLockedChannels(oldLockedChannels)
                store.saveRecent(oldRecent)
                store.savePreferredLines(oldPreferred)
                store.saveTrackPrefs(oldTrackPrefs)
                store.saveReminders(oldReminders)
                store.autoSwitchLine = oldSettings[0]
                store.startLastChannel = oldSettings[1]
                store.autoCheckUpdate = oldSettings[2]
                store.lockSettings = oldSettings[3]
                store.preferSoftwareDecoder = oldSettings[4]
                store.tvPanelTimeoutSec = oldPanelTimeout
                store.tvAspectMode = oldAspectMode
            }
            createdLocalUrls.forEach { store.deleteLocalSourceFile(it) }
            throw IllegalArgumentException("恢复失败，已回滚原有数据：${e.message}", e)
        }

        // ---- 阶段 4：成功后清理旧文件与旧缓存 ----
        val newUrls = sources.map { it.url }.toSet()
        oldSources.forEach { old ->
            if (old.url !in newUrls) {
                if (store.isLocalSource(old.url)) store.deleteLocalSourceFile(old.url)
                store.deleteCache(old.url)
            }
        }
        store.pruneOrphanLocalSources(newUrls)
        val keepCaches = newUrls.toMutableSet()
        if (store.epgUrl.isNotBlank()) keepCaches += "epg:" + store.epgUrl
        if (store.epgAutoUrl.isNotBlank()) keepCaches += "epg:" + store.epgAutoUrl
        store.pruneOrphanCaches(keepCaches)

        lastImportWarnings = warnings
        return ImportReport(sources.size, missingLocal, warnings)
    }

    /** 恢复计划中的一条订阅（localContent 非空表示需先写本地文件） */
    private data class PlannedSource(
        val name: String,
        val url: String,
        val enabled: Boolean,
        val localContent: String?
    )

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        // 导入去重（保序）：收藏/最近/顺序等重复项不重复入列
        return (0 until arr.length())
            .mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
            .distinct()
    }

    private fun jsonStringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return obj.keys().asSequence().associateWith { obj.optString(it) }
            .filterValues { it.isNotBlank() }
    }
}
