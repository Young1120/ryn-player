package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class MirrorUrlsTest {

    @Test
    fun rawGithubUrlGetsJsdelivrMirrors() {
        val url = "https://raw.githubusercontent.com/best-fan/iptv-sources/main/cn_all_status.m3u8"
        assertEquals(
            listOf(
                url,
                "https://cdn.jsdelivr.net/gh/best-fan/iptv-sources@main/cn_all_status.m3u8",
                "https://fastly.jsdelivr.net/gh/best-fan/iptv-sources@main/cn_all_status.m3u8"
            ),
            MirrorUrls.candidates(url)
        )
    }

    @Test
    fun rawGithubNestedPathAndQueryPreserved() {
        val url = "https://raw.githubusercontent.com/akiralereal/iptv/main/sub/dir/IPTV.m3u?x=1"
        val candidates = MirrorUrls.candidates(url)
        assertEquals(3, candidates.size)
        assertEquals(
            "https://cdn.jsdelivr.net/gh/akiralereal/iptv@main/sub/dir/IPTV.m3u?x=1",
            candidates[1]
        )
    }

    @Test
    fun githubRawAndBlobUrlsConvert() {
        val raw = "https://github.com/owner/repo/raw/main/list.m3u"
        assertEquals(
            "https://cdn.jsdelivr.net/gh/owner/repo@main/list.m3u",
            MirrorUrls.candidates(raw)[1]
        )
        val blob = "https://github.com/owner/repo/blob/v1.0/epg.xml"
        assertEquals(
            "https://cdn.jsdelivr.net/gh/owner/repo@v1.0/epg.xml",
            MirrorUrls.candidates(blob)[1]
        )
    }

    @Test
    fun nonGithubUrlUnchanged() {
        val url = "https://live.zbds.top/tv/iptv4.m3u"
        assertEquals(listOf(url), MirrorUrls.candidates(url))
        val epg = "http://epg.51zmt.top:8000/e.xml"
        assertEquals(listOf(epg), MirrorUrls.candidates(epg))
    }

    @Test
    fun malformedGithubUrlUnchanged() {
        val short = "https://raw.githubusercontent.com/owner/repo"
        assertEquals(listOf(short), MirrorUrls.candidates(short))
        val repoPage = "https://github.com/owner/repo"
        assertEquals(listOf(repoPage), MirrorUrls.candidates(repoPage))
        assertEquals(listOf("not a url"), MirrorUrls.candidates("not a url"))
    }

    @Test
    fun fetchErrorDescriptionsAreSpecific() {
        assertTrue(FetchErrors.describe(SocketTimeoutException()).contains("超时"))
        assertTrue(FetchErrors.describe(UnknownHostException()).contains("DNS"))
        assertEquals("HTTP 404", FetchErrors.describe(IllegalStateException("HTTP 404")))
    }
}

class PlaybackUrlsTest {
    @Test
    fun mimeTypeInference() {
        assertEquals(PlaybackUrls.MIME_HLS,
            PlaybackUrls.mimeType("http://a.com/ch/1080p.m3u8"))
        assertEquals(PlaybackUrls.MIME_HLS,
            PlaybackUrls.mimeType("https://a.com/live.m3u8?token=abc"))
        // 无后缀 HLS（如芒果 TV 地址）按 HLS 试
        assertEquals(PlaybackUrls.MIME_HLS,
            PlaybackUrls.mimeType("http://hlsal-ldvt.qing.mgtv.com/nn_live/HNWS"))
        assertEquals(PlaybackUrls.MIME_DASH,
            PlaybackUrls.mimeType("https://a.com/live.mpd"))
        assertEquals(null, PlaybackUrls.mimeType("http://a.com/movie.mp4"))
        assertEquals(null, PlaybackUrls.mimeType("http://a.com/live.ts"))
        assertEquals(null, PlaybackUrls.mimeType("rtsp://a.com/live"))
    }

    @Test
    fun hostExtraction() {
        assertEquals("ali-m-l.cztv.com",
            PlaybackUrls.hostOf("http://ali-m-l.cztv.com/ch/1080p.m3u8?x=1"))
        assertEquals("未知服务器", PlaybackUrls.hostOf("not a url"))
    }
}
