package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistParserTest {

    @Test
    fun `m3u basic attrs and epg url`() {
        val text = """
            #EXTM3U x-tvg-url="https://example.com/epg.xml"
            #EXTINF:-1 tvg-id="CCTV1" tvg-name="CCTV-1综合" tvg-logo="https://example.com/logo.png" group-title="央视",CCTV-1综合
            https://example.com/cctv1.m3u8
            #EXTINF:-1 group-title="卫视",湖南卫视
            http://example.com/hunan.m3u8
        """.trimIndent()
        val result = PlaylistParser.parse(text, "test")
        assertEquals(2, result.channels.size)
        assertEquals("https://example.com/epg.xml", result.epgUrl)
        val cctv = result.channels[0]
        assertEquals("CCTV-1综合", cctv.name)
        assertEquals("央视", cctv.group)
        assertEquals("CCTV1", cctv.tvgId)
        assertEquals("https://example.com/logo.png", cctv.logo)
        assertEquals(1, cctv.lines.size)
        assertEquals("test", cctv.lines[0].sourceName)
    }

    @Test
    fun `http user agent and referer from attrs and vlcopt`() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="央视" http-user-agent="MyUA/1.0" http-referrer="https://ref.example.com/",频道A
            https://example.com/a.m3u8
            #EXTINF:-1 group-title="央视",频道B
            #EXTVLCOPT:http-user-agent=VlcUA/2.0
            #EXTVLCOPT:http-referrer=https://vlc.example.com/
            https://example.com/b.m3u8
        """.trimIndent()
        val result = PlaylistParser.parse(text)
        assertEquals("MyUA/1.0", result.channels[0].lines[0].userAgent)
        assertEquals("https://ref.example.com/", result.channels[0].lines[0].referer)
        assertEquals("VlcUA/2.0", result.channels[1].lines[0].userAgent)
        assertEquals("https://vlc.example.com/", result.channels[1].lines[0].referer)
    }

    @Test
    fun `javascript channels are skipped and counted`() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",脚本频道
            javascript://https://example.com/evil.js?id=1
            #EXTINF:-1 group-title="央视",正常频道
            https://example.com/ok.m3u8
            #EXTINF:-1 group-title="央视",未知协议
            ftp://example.com/x
        """.trimIndent()
        val result = PlaylistParser.parse(text)
        assertEquals(1, result.channels.size)
        assertEquals("正常频道", result.channels[0].name)
        assertEquals(1, result.skippedScript)
        assertEquals(1, result.skippedOther)
    }

    @Test
    fun `same name channels merge lines and dedupe urls`() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",CCTV-1
            https://example.com/1.m3u8
            #EXTINF:-1 group-title="央视",CCTV1
            https://example.com/2.m3u8
            #EXTINF:-1 group-title="央视",CCTV-1
            https://example.com/1.m3u8
        """.trimIndent()
        val result = PlaylistParser.parse(text)
        assertEquals(1, result.channels.size)
        assertEquals(2, result.channels[0].lines.size)
    }

    @Test
    fun `txt format with genre and multi lines`() {
        val text = """
            央视,#genre#
            CCTV-1,https://example.com/1.m3u8#https://example.com/1b.m3u8
            CCTV-2,https://example.com/2.m3u8
            卫视,#genre#
            湖南卫视,javascript://https://example.com/x.js
            东方卫视,http://example.com/df.m3u8
        """.trimIndent()
        val result = PlaylistParser.parse(text)
        assertEquals(3, result.channels.size)
        assertEquals("央视", result.channels[0].group)
        assertEquals(2, result.channels[0].lines.size)
        assertEquals("卫视", result.channels[2].group)
        assertEquals(1, result.skippedScript)
    }

    @Test
    fun `same channel different resolutions merge and keep resolution per line`() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-name="CCTV1[1080][S]" group-title="央视",CCTV1
            https://example.com/1080.m3u8
            #EXTINF:-1 tvg-name="CCTV1[576][S]" group-title="央视",CCTV1
            https://example.com/576.m3u8
            #EXTINF:-1 tvg-name="CCTV-1" group-title="央视",CCTV-1 (720p)
            https://example.com/720.m3u8
        """.trimIndent()
        val result = PlaylistParser.parse(text)
        // 显示名带 (720p) 的那条也被归到同一频道，不再单独成台
        assertEquals(1, result.channels.size)
        assertEquals(3, result.channels[0].lines.size)
        assertEquals(setOf(1080, 576, 720), result.channels[0].lines.map { it.resolution }.toSet())
        // 频道 key 不含分辨率标记：收藏/回切/EPG 仍按同一频道走，不冲突
        assertEquals("cctv1", result.channels[0].key)
    }

    @Test
    fun `resolution in name does not merge cctv4k into cctv`() {
        assertEquals("cctv4k", normalizeName("CCTV4K"))
        assertEquals("cctv1", normalizeName("CCTV1[1080]"))
        assertEquals("cctv1", normalizeName("CCTV-1 (720p)"))
    }

    @Test
    fun `empty and garbage input does not crash`() {
        assertTrue(PlaylistParser.parse("").channels.isEmpty())
        assertTrue(PlaylistParser.parse("hello world\nfoo,bar").channels.isEmpty())
        val result = PlaylistParser.parse("#EXTM3U\n#EXTINF:-1,无地址频道\n")
        assertTrue(result.channels.isEmpty())
        assertNull(result.epgUrl)
    }
}
