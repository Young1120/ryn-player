package com.yunmu.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 华视界内置源资产校验：自用版 v1.0.5 起包内 huashijie_playlist.m3u
 * 由 AppState.seedHuashijieSource() 一次性播种为「华视界」本地订阅源。
 * 资产改坏（台数不对、地址重复、混入非华视界地址）时测试先拦住，
 * 不等到出包后真机才发现。
 */
class HuashijiePlaylistTest {

    private fun findAsset(): File {
        val candidates = mutableListOf<File>()
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            candidates += File(dir, "app/src/personal/assets/huashijie_playlist.m3u")
            candidates += File(dir, "src/personal/assets/huashijie_playlist.m3u")
            dir = dir.parentFile
        }
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 huashijie_playlist.m3u，候选：" + candidates.first())
    }

    @Test
    fun `huashijie asset has 51 unique resolve urls`() {
        val text = findAsset().readText(Charsets.UTF_8)
        assertTrue(text.startsWith("#EXTM3U"))
        val lines = text.lines().map { it.trim() }
        val infos = lines.filter { it.startsWith("#EXTINF") }
        val urls = lines.filter { it.startsWith("http") }
        assertEquals(51, infos.size)
        assertEquals(51, urls.size)
        assertEquals(51, urls.toSet().size)
        assertTrue(urls.all { it.startsWith("https://huashijie.tv/live_resolve.php?src=") })
        // 解析链接外层查询串里不能有裸 &：有则说明地址被截断或拼错
        assertTrue(urls.none { it.contains("&") })
        val names = infos.map { it.substringAfterLast(",").trim() }
        assertTrue(names.all { it.isNotEmpty() })
        assertEquals(18, infos.count { it.contains("group-title=\"央视\"") })
        assertEquals(33, infos.count { it.contains("group-title=\"卫视\"") })
        // 与包内旧精简源无重复地址（不同源的同名频道靠多线路共存，地址不能重）
        val defaultAsset = File(findAsset().parentFile, "default_playlist.m3u")
        if (defaultAsset.isFile) {
            val defaultUrls = defaultAsset.readLines(Charsets.UTF_8)
                .map { it.trim() }.filter { it.startsWith("http") }.toSet()
            assertTrue(urls.none { it in defaultUrls })
        }
    }
}
