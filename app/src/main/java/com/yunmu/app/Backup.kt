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
        val exportedAt: String
    )

    /** 导出为 JSON 文本。localContent 按订阅 url 取本地文件内容（非本地源返回 null）。 */
    fun export(store: Store, favorites: Collection<String>, recent: List<String>): String {
        val sources = JSONArray()
        store.loadSources().forEach { src ->
            val obj = JSONObject()
                .put("name", src.name)
                .put("url", src.url)
                .put("enabled", src.enabled)
            if (store.isLocalSource(src.url)) {
                store.readLocalSource(src.url)?.let { obj.put("content", it) }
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
        for (i in 0 until sources.length()) {
            val o = sources.optJSONObject(i) ?: continue
            val type = o.optString("type")
            val url = o.optString("url")
            val content = o.optString("content")
            if ((type.isBlank() || type == "m3u") &&
                (url.startsWith("http://") || url.startsWith("https://") ||
                    content.isNotBlank())
            ) recoverable++
        }
        if (recoverable == 0) return null
        return Summary(
            sourceCount = recoverable,
            favoriteCount = jsonStringList(root.optJSONArray("favorites")).size,
            exportedAt = root.optString("exportedAt", "未知时间")
        )
    }

    /**
     * 恢复备份，覆盖现有订阅/收藏/设置。调用方须先 inspect 并经用户确认。
     * 返回恢复的订阅数；格式不对抛 IllegalArgumentException。
     */
    fun import(store: Store, text: String): Int {
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: throw IllegalArgumentException("不是有效的备份文件")
        if (root.optString("app") != APP_TAG ||
            root.optInt("version", 0) !in 1..FORMAT_VERSION
        ) throw IllegalArgumentException("不是云幕直播的备份文件")

        val sources = mutableListOf<SourceConfig>()
        val arr = root.optJSONArray("sources") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name", "订阅源")
            val url = o.optString("url")
            val enabled = o.optBoolean("enabled", true)
            val content = o.optString("content")
            // 旧备份的非 m3u 类型账号登录订阅已不支持，忽略其凭证字段并跳过
            val type = o.optString("type")
            when {
                type.isNotBlank() && type != "m3u" -> Unit
                store.isLocalSource(url) && content.isNotBlank() ->
                    sources += store.importLocalSource(name, content).copy(enabled = enabled)
                url.startsWith("http://") || url.startsWith("https://") ->
                    sources += SourceConfig(name, url, enabled)
                // 其他 scheme 一律丢弃，不导入不可信地址
            }
        }
        if (sources.isEmpty()) throw IllegalArgumentException("备份里没有可恢复的订阅源")
        store.saveSources(sources)
        store.epgUrl = root.optString("epgUrl")
        store.epgAutoEnabled = root.optBoolean("epgAutoEnabled", true)
        store.globalUserAgent = root.optString("globalUserAgent")
            .ifBlank { Store.DEFAULT_UA }
        store.globalReferer = root.optString("globalReferer")
        store.saveStringSet("favorites", jsonStringList(root.optJSONArray("favorites")).toSet())
        // 以下字段旧备份可能没有，缺失时按默认（空/0）恢复
        store.saveFavoriteOrder(jsonStringList(root.optJSONArray("favoriteOrder")))
        store.saveHiddenChannels(jsonStringList(root.optJSONArray("hiddenChannels")).toSet())
        store.channelSortMode = root.optInt("channelSortMode", 0)
        store.saveLockedGroups(jsonStringList(root.optJSONArray("lockedGroups")).toSet())
        store.saveLockedChannels(jsonStringList(root.optJSONArray("lockedChannels")).toSet())
        store.saveRecent(jsonStringList(root.optJSONArray("recent")))
        store.savePreferredLines(jsonStringMap(root.optJSONObject("preferredLines")))
        store.saveTrackPrefs(jsonStringMap(root.optJSONObject("trackPrefs")))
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
        root.optJSONArray("reminders")?.let { arr ->
            val records = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                ReminderRecord(
                    channelKey = o.optString("channelKey"),
                    channelName = o.optString("channelName"),
                    title = o.optString("title"),
                    startMs = o.optLong("startMs")
                ).takeIf { it.channelKey.isNotBlank() && it.startMs > 0 }
            }
            store.saveReminders(records)
        }
        return sources.size
    }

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
