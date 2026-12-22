package com.yunmu.app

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
}
