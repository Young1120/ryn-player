package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class FeaturesTest {

    // ---------- 回看 Catchup ----------

    /** 本地时区固定时刻：2026-12-10 20:30:15 */
    private fun fixedStartMs(): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, 10, 20, 30, 15)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun catchupTemplateReplacement() {
        val start = fixedStartMs()
        val stop = start + 3600_000L // 1 小时节目
        val now = start + 2L * 24 * 3600_000L
        val line = StreamLine(
            url = "http://example.com/live/1.m3u8",
            catchupDays = 7,
            catchupSource = "http://example.com/catchup?utc={utc}&ts={timestamp}" +
                "&s=\${start}&dur={duration}&dmin={durationMin}&lutc={lutc}" +
                "&date={Y}-{m}-{d} {H}:{M}:{S}&fmt={start:yyyy-MM-dd:HH-mm}",
            catchupType = "default"
        )
        val url = Catchup.buildUrl(line, start, stop, now)
        assertEquals(
            "http://example.com/catchup?utc=${start / 1000}&ts=${start / 1000}" +
                "&s=${start / 1000}&dur=3600&dmin=60&lutc=${now / 1000}" +
                "&date=2026-12-10 20:30:15&fmt=2026-12-10:20-30",
            url
        )
    }

    @Test
    fun catchupAppendStyle() {
        val start = fixedStartMs()
        val stop = start + 1800_000L
        val now = start + 24L * 3600_000L
        val plain = StreamLine(
            url = "http://example.com/live/1.m3u8",
            catchupDays = 3,
            catchupType = "append"
        )
        assertEquals(
            "http://example.com/live/1.m3u8?utc=${start / 1000}&lutc=${now / 1000}",
            Catchup.buildUrl(plain, start, stop, now)
        )
        // 原地址已有查询串时用 & 连接；default 类型同样按 append 处理
        val withQuery = StreamLine(
            url = "http://example.com/live/1.m3u8?token=abc",
            catchupDays = 3,
            catchupType = "default"
        )
        assertEquals(
            "http://example.com/live/1.m3u8?token=abc&utc=${start / 1000}&lutc=${now / 1000}",
            Catchup.buildUrl(withQuery, start, stop, now)
        )
    }

    @Test
    fun catchupFlussonicStyle() {
        val start = fixedStartMs()
        val stop = start + 3600_000L
        val now = start + 24L * 3600_000L
        val line = StreamLine(
            url = "http://example.com/live/1/index.m3u8",
            catchupDays = 2,
            catchupType = "flussonic-hls"
        )
        assertEquals(
            "http://example.com/live/1/index.m3u8?from=${start / 1000}&duration=3600",
            Catchup.buildUrl(line, start, stop, now)
        )
    }

    @Test
    fun catchupRejectsUnfinishedExpiredAndUnsupported() {
        val start = fixedStartMs()
        val now = start + 24L * 3600_000L
        val line = StreamLine(
            url = "http://example.com/live/1.m3u8",
            catchupDays = 1,
            catchupType = "append"
        )
        // 节目未结束（结束时间在未来）
        assertNull(Catchup.buildUrl(line, now - 1800_000L, now + 1800_000L, now))
        // 开始时间早于保留天数（1 天前）之前
        assertNull(
            Catchup.buildUrl(line, now - 2L * 24 * 3600_000L, now - 2L * 24 * 3600_000L + 3600_000L, now)
        )
        // 线路不支持回看
        val plain = StreamLine(url = "http://example.com/live/1.m3u8")
        assertFalse(Catchup.isSupported(plain))
        assertNull(Catchup.buildUrl(plain, start, start + 3600_000L, now))
        assertTrue(Catchup.isSupported(line))
        assertTrue(
            Catchup.isSupported(
                StreamLine(url = "http://example.com/x", catchupSource = "http://example.com/c?utc={utc}")
            )
        )
    }

    // ---------- 节目搜索 ----------

    @Test
    fun programmeSearchOrdersCurrentFirstAndDedupes() {
        val now = 1_800_000_000_000L
        val hour = 3600_000L
        val day = 24 * hour
        val channel = Channel(name = "CCTV-1", group = "央视", tvgId = "cctv1")
        val current = Programme("晚间新闻", now - hour / 2, now + hour / 2)
        val epg = EpgData(
            byChannelId = mapOf(
                "cctv1" to listOf(
                    Programme("新闻联播重播", now - 2 * day, now - 2 * day + hour),
                    current,
                    current, // 重复条目应去重
                    Programme("新闻周刊", now + day, now + day + hour),
                    Programme("旧新闻", now - 8 * day, now - 8 * day + hour),
                    Programme("远期新闻", now + 8 * day, now + 8 * day + hour),
                    Programme("天气预报", now - hour / 2, now + hour / 2)
                )
            ),
            idToNames = emptyMap()
        )
        val hits = ProgrammeSearch.search(listOf(channel), epg, "新闻", now)
        assertEquals(
            listOf("晚间新闻", "新闻联播重播", "新闻周刊"),
            hits.map { it.programme.title }
        )
        assertTrue(hits.all { it.channel == channel })
        // limit 截断
        assertEquals(2, ProgrammeSearch.search(listOf(channel), epg, "新闻", now, limit = 2).size)
    }

    @Test
    fun programmeSearchEdgeCases() {
        val now = 1_800_000_000_000L
        val channel = Channel(name = "News Channel", group = "国际", tvgId = "news")
        val epg = EpgData(
            byChannelId = mapOf(
                "news" to listOf(Programme("News Tonight", now + 3600_000L, now + 7200_000L))
            ),
            idToNames = emptyMap()
        )
        // 忽略大小写
        assertEquals(1, ProgrammeSearch.search(listOf(channel), epg, "NEWS", now).size)
        assertTrue(ProgrammeSearch.search(listOf(channel), epg, "  ", now).isEmpty())
        assertTrue(ProgrammeSearch.search(listOf(channel), null, "news", now).isEmpty())
        assertTrue(ProgrammeSearch.search(listOf(channel), epg, "不存在的节目", now).isEmpty())
    }

    // ---------- 更新检查 ----------

    @Test
    fun versionComparison() {
        assertTrue(UpdateCheck.isNewerVersion("v0.4.9", "0.4.8"))
        assertTrue(UpdateCheck.isNewerVersion("0.5", "0.4.9"))
        assertTrue(UpdateCheck.isNewerVersion("1.0.0", "0.9.9"))
        assertFalse(UpdateCheck.isNewerVersion("v0.4.8", "0.4.8"))
        assertFalse(UpdateCheck.isNewerVersion("0.4.8", "v0.4.8"))
        assertFalse(UpdateCheck.isNewerVersion("0.4.7", "0.4.8"))
        assertFalse(UpdateCheck.isNewerVersion("0.4", "0.4.0"))
    }

    @Test
    fun parseRelease() {
        val json = """
            {"tag_name":"v0.4.9","name":"云幕直播 v0.4.9","body":"修复若干问题",
             "html_url":"https://github.com/Young1120/yunmu-live/releases/tag/v0.4.9"}
        """.trimIndent()
        val release = UpdateCheck.parseRelease(json, "0.4.8")
        assertEquals("v0.4.9", release?.tag)
        assertEquals("云幕直播 v0.4.9", release?.name)
        assertEquals("修复若干问题", release?.notes)
        assertEquals(
            "https://github.com/Young1120/yunmu-live/releases/tag/v0.4.9",
            release?.htmlUrl
        )
        assertTrue(release?.isNewer == true)
        assertFalse(UpdateCheck.parseRelease(json, "0.4.9")?.isNewer == true)
        assertNull(UpdateCheck.parseRelease("""{"name":"无标签"}""", "0.4.8"))
        assertNull(UpdateCheck.parseRelease("bad", "0.4.8"))
        assertEquals(
            "https://api.github.com/repos/Young1120/yunmu-live/releases/latest",
            UpdateCheck.latestReleaseUrl()
        )
    }

    @Test
    fun updateEndpointsMirrorFirst() {
        val eps = UpdateCheck.endpoints()
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Young1120/yunmu-live@main/version.json", eps[0]
        )
        assertEquals(
            "https://fastly.jsdelivr.net/gh/Young1120/yunmu-live@main/version.json", eps[1]
        )
        assertEquals(
            "https://api.github.com/repos/Young1120/yunmu-live/releases/latest", eps[2]
        )
    }

    @Test
    fun parseVersionJsonAndFailureClassify() {
        val json = """{"version":"0.5.9","name":"云幕直播 v0.5.9","notes":"说明",
            "url":"https://github.com/Young1120/yunmu-live/releases"}"""
        val r = UpdateCheck.parseVersionJson(json, "0.5.8")
        assertEquals("v0.5.9", r?.tag)
        assertTrue(r?.isNewer == true)
        assertFalse(UpdateCheck.parseVersionJson(json, "0.5.9")?.isNewer == true)
        assertNull(UpdateCheck.parseVersionJson("""{"name":"无版本"}""", "0.5.8"))
        assertEquals(r?.tag, UpdateCheck.parseEndpoint(eps0(), json, "0.5.8")?.tag)
        assertTrue(
            UpdateCheck.failureMessage(listOf("HTTP 404（服务器返回错误状态）"))
                .contains("暂无发布")
        )
        assertTrue(
            UpdateCheck.failureMessage(listOf("连接超时", "HTTP 404")).contains("网络连不上")
        )
    }

    @Test
    fun failureMessageDistinguishesParseFailureFrom404() {
        // 解析失败（200 但内容损坏）不再标成 HTTP 404：单端点解析失败、
        // 与 404 混在一起时都应提示版本信息损坏，而不是“暂无发布”
        assertTrue(
            UpdateCheck.failureMessage(listOf("版本信息解析失败"))
                .contains("版本信息损坏")
        )
        assertTrue(
            UpdateCheck.failureMessage(listOf("HTTP 404", "版本信息解析失败"))
                .contains("版本信息损坏")
        )
        assertTrue(
            UpdateCheck.failureMessage(listOf("HTTP 404（服务器返回错误状态）"))
                .contains("暂无发布")
        )
    }

    private fun eps0() = UpdateCheck.endpoints()[0]

    // ---------- 订阅刷新 RefreshPolicy ----------

    @Test
    fun refreshKeepsPlayingChannelIndex() {
        val d = RefreshPolicy.decide("b", listOf("a", "b", "c"), hasMedia = true)
        assertEquals(1, d.index)
        assertFalse(d.autoplay)
        assertFalse(d.playingRemoved)
    }

    @Test
    fun refreshPlayingChannelRemovedKeepsPlaying() {
        val d = RefreshPolicy.decide("old", listOf("a", "b"), hasMedia = true)
        assertEquals(-1, d.index)
        assertFalse(d.autoplay)
        assertTrue(d.playingRemoved)
    }

    @Test
    fun refreshFirstLoadAutoplaysFirst() {
        val d = RefreshPolicy.decide(null, listOf("a", "b"), hasMedia = false)
        assertEquals(0, d.index)
        assertTrue(d.autoplay)
        assertFalse(d.playingRemoved)
    }

    @Test
    fun refreshEmptyListClearsIndex() {
        val d = RefreshPolicy.decide("old", emptyList(), hasMedia = true)
        assertEquals(-1, d.index)
        assertFalse(d.autoplay)
        assertTrue(d.playingRemoved)
    }

    // ---------- 自用版上游源补加 UpstreamSourcePlan ----------

    private fun upstreamSample() = listOf(
        "vbskycn iptv4" to "https://live.zbds.top/tv/iptv4.m3u",
        "best-fan 全量" to "https://cdn.jsdelivr.net/gh/best-fan/iptv-sources@main/cn_all_status.m3u8",
        "CNTV-V4" to "https://peterhchina.github.io/iptv/CNTV-V4.m3u"
    )

    @Test
    fun upstreamToAddSkipsExistingAndRemoved() {
        val toAdd = UpstreamSourcePlan.toAdd(
            upstreamSample(),
            existingNormalized = setOf("https://live.zbds.top/tv/iptv4.m3u"),
            removedNormalized = setOf("https://peterhchina.github.io/iptv/CNTV-V4.m3u")
        )
        // 已在订阅里的不补；用户删掉的不补；只补剩下的那一个
        assertEquals(1, toAdd.size)
        assertEquals("best-fan 全量", toAdd[0].first)
    }

    @Test
    fun upstreamNormalizeIgnoresCaseAndTrailingSlash() {
        assertEquals(
            "https://live.zbds.top/tv/iptv4.m3u",
            UpstreamSourcePlan.normalize("HTTPS://LIVE.ZBDS.TOP/tv/iptv4.m3u/")
        )
    }

    @Test
    fun upstreamNormalizeKeepsQueryTrailingSlash() {
        // 与 AppState.normalizeSourceUrl 同款：只剥 path 尾斜杠，query 原样保留；
        // 旧的手写版会把 query 尾的斜杠也剥掉，两处对不上
        assertEquals(
            "https://example.com/x.m3u?a=b/",
            UpstreamSourcePlan.normalize("https://example.com/x.m3u?a=b/")
        )
    }

    @Test
    fun upstreamRemovedByUserIsAddedMinusExisting() {
        val removed = UpstreamSourcePlan.removedByUser(
            addedNormalized = setOf("https://a.example/x.m3u", "https://b.example/y.m3u"),
            existingNormalized = setOf("https://a.example/x.m3u")
        )
        assertEquals(setOf("https://b.example/y.m3u"), removed)
    }

    @Test
    fun upstreamAlreadyPresentOnlyCountsInTable() {
        // 升级用户手动加过的上游源（已在订阅表里）要补记入 added，
        // 否则以后删掉会被当成缺失重新补加；不在表里的不算
        val present = UpstreamSourcePlan.alreadyPresent(
            upstreamSample(),
            existingNormalized = setOf("https://live.zbds.top/tv/iptv4.m3u")
        )
        assertEquals(setOf("https://live.zbds.top/tv/iptv4.m3u"), present)
    }

    // ---------- 删除频道 ChannelDeletePolicy ----------

    @Test
    fun deletePlayingChannelGoesToNext() {
        assertEquals(3, ChannelDeletePolicy.nextIndex(listOf(0, 1, 3, 5), 1))
    }

    @Test
    fun deleteLastChannelWrapsToFirst() {
        assertEquals(0, ChannelDeletePolicy.nextIndex(listOf(0, 2, 4), 4))
    }

    @Test
    fun deleteOnlyChannelReturnsNull() {
        assertNull(ChannelDeletePolicy.nextIndex(emptyList(), 0))
    }
}
