package com.ryn.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 订阅缓存写入守卫（CacheWriteGuard）：
 * 0 频道新内容不覆盖已有好缓存（截断下载/空响应投毒），
 * 有频道的新内容正常写，首次写入空源也放行。
 */
class CacheWriteGuardTest {

    private val goodCache = """
        #EXTM3U
        #EXTINF:-1 group-title="央视",CCTV-1综合
        https://example.com/cctv1.m3u8
        #EXTINF:-1 group-title="卫视",湖南卫视
        https://example.com/hunan.m3u8
    """.trimIndent()

    private val goodUpdate = """
        #EXTM3U
        #EXTINF:-1 group-title="央视",CCTV-1综合
        https://example.com/cctv1-new.m3u8
    """.trimIndent()

    /** 只有 #EXTM3U 头的空响应：形态校验会放行，但解析 0 频道 */
    private val emptyResponse = "#EXTM3U\n"

    /** 截断下载：EXTINF 后没有地址行，解析 0 频道 */
    private val truncatedResponse = """
        #EXTM3U
        #EXTINF:-1 group-title="央视",CCTV-1综合
    """.trimIndent()

    /** 合法小订阅：TXT 单行“名,地址”，解析 1 频道，不误伤 */
    private val txtSingleLine = "CCTV-1综合,https://example.com/cctv1.m3u8"

    @Test
    fun newContentWithChannelsOverwrites() {
        assertTrue(CacheWriteGuard.shouldOverwrite(goodCache, goodUpdate))
        assertTrue(CacheWriteGuard.shouldOverwrite(goodCache, txtSingleLine))
        assertTrue(CacheWriteGuard.shouldOverwrite(null, goodUpdate))
    }

    @Test
    fun emptyNewContentDoesNotOverwriteGoodCache() {
        assertFalse(CacheWriteGuard.shouldOverwrite(goodCache, emptyResponse))
        assertFalse(CacheWriteGuard.shouldOverwrite(goodCache, truncatedResponse))
    }

    @Test
    fun emptyNewContentAllowedWhenNoCache() {
        assertTrue(CacheWriteGuard.shouldOverwrite(null, emptyResponse))
        assertTrue(CacheWriteGuard.shouldOverwrite(null, truncatedResponse))
    }

    @Test
    fun emptyNewContentAllowedWhenOldAlsoEmpty() {
        assertTrue(CacheWriteGuard.shouldOverwrite(emptyResponse, emptyResponse))
        assertTrue(CacheWriteGuard.shouldOverwrite(emptyResponse, truncatedResponse))
    }

    @Test
    fun blankNewContentNeverOverwrites() {
        assertFalse(CacheWriteGuard.shouldOverwrite(goodCache, ""))
        assertFalse(CacheWriteGuard.shouldOverwrite(null, "   \n"))
    }

    /** 截断下载只剩零头：旧缓存 12 条、新内容 3 条时不覆盖好缓存 */
    @Test
    fun truncatedFewChannelsDoesNotOverwriteGoodCache() {
        val oldCache = (1..12).joinToString("\n") {
            "#EXTINF:-1 group-title=\"央视\",CCTV-$it\nhttps://example.com/cctv$it.m3u8"
        }.let { "#EXTM3U\n$it\n" }
        val truncated = (1..3).joinToString("\n") {
            "#EXTINF:-1 group-title=\"央视\",CCTV-$it\nhttps://example.com/cctv$it.m3u8"
        }.let { "#EXTM3U\n$it\n" }
        assertFalse(CacheWriteGuard.shouldOverwrite(oldCache, truncated))
    }

    /** 数量接近的正常更新照常写：旧 12 条、新 10 条不拦 */
    @Test
    fun closeCountUpdateOverwrites() {
        val oldCache = (1..12).joinToString("\n") {
            "#EXTINF:-1 group-title=\"央视\",CCTV-$it\nhttps://example.com/cctv$it.m3u8"
        }.let { "#EXTM3U\n$it\n" }
        val update = (1..10).joinToString("\n") {
            "#EXTINF:-1 group-title=\"央视\",CCTV-$it\nhttps://example.com/cctv$it.m3u8"
        }.let { "#EXTM3U\n$it\n" }
        assertTrue(CacheWriteGuard.shouldOverwrite(oldCache, update))
    }

    /** 小订阅不触发骤减守卫：旧 2 条、新 1 条照常写 */
    @Test
    fun smallSubscriptionNotBlockedByDropGuard() {
        assertTrue(CacheWriteGuard.shouldOverwrite(goodCache, goodUpdate))
    }
}
