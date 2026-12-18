package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 订阅预检纯函数测试（第4项）：格式判定与抽测采样不发网络，
 * 可在 JVM 单元测试里直接验证；拉取/抽测本身需真机网络，不进单测。
 */
class SourcePrecheckTest {

    private fun m3u(vararg names: String): String = buildString {
        append("#EXTM3U\n")
        names.forEachIndexed { i, name ->
            append("#EXTINF:-1 group-title=\"分组$i\",$name\n")
            append("https://example.com/$i.m3u8\n")
        }
    }

    @Test
    fun `formatProblem passes when channels parse`() {
        val text = m3u("CCTV1", "湖南卫视")
        assertNull(SourcePrecheck.formatProblem(text, PlaylistParser.parse(text)))
    }

    @Test
    fun `formatProblem rejects empty content`() {
        val text = "   \n"
        assertNotNull(SourcePrecheck.formatProblem(text, PlaylistParser.parse(text)))
    }

    @Test
    fun `formatProblem distinguishes empty m3u from html error page`() {
        val emptyM3u = "#EXTM3U\n"
        val emptyReason = SourcePrecheck.formatProblem(emptyM3u, PlaylistParser.parse(emptyM3u))
        assertTrue(emptyReason!!.contains("为空"))

        val html = "<html><body>验证码</body></html>"
        val htmlReason = SourcePrecheck.formatProblem(html, PlaylistParser.parse(html))
        assertTrue(htmlReason!!.contains("HTML"))
    }

    @Test
    fun `formatProblem rejects unrecognized format`() {
        val text = "hello world\nno commas here\n"
        val reason = SourcePrecheck.formatProblem(text, PlaylistParser.parse(text))
        assertTrue(reason!!.contains("无法识别"))
    }

    @Test
    fun `sampleStreamUrls picks first middle last channels`() {
        val channels = PlaylistParser.parse(m3u("A", "B", "C", "D", "E")).channels
        assertEquals(
            listOf(
                "https://example.com/0.m3u8",
                "https://example.com/2.m3u8",
                "https://example.com/4.m3u8"
            ),
            SourcePrecheck.sampleStreamUrls(channels)
        )
    }

    @Test
    fun `sampleStreamUrls takes all when fewer than sample size`() {
        val channels = PlaylistParser.parse(m3u("A", "B")).channels
        assertEquals(2, SourcePrecheck.sampleStreamUrls(channels).size)
    }

    @Test
    fun `sampleStreamUrls returns empty without channels`() {
        assertTrue(SourcePrecheck.sampleStreamUrls(emptyList()).isEmpty())
    }

    @Test
    fun `isOkHttpStatus accepts 2xx and 3xx only`() {
        assertTrue(SourcePrecheck.isOkHttpStatus(200))
        assertTrue(SourcePrecheck.isOkHttpStatus(206))
        assertTrue(SourcePrecheck.isOkHttpStatus(302))
        assertFalse(SourcePrecheck.isOkHttpStatus(404))
        assertFalse(SourcePrecheck.isOkHttpStatus(500))
    }

    @Test
    fun `probeStreamUrl skips non http schemes without network`() {
        val outcome = SourcePrecheck.probeStreamUrl("rtmp://example.com/live/a")
        assertTrue(outcome is ProbeOutcome.Skipped)
    }

    @Test
    fun `classifyValidationFailure marks DNS failure as failed not skipped`() {
        // 域名不存在是确定死链：抽测记不通（全死才拒、部分死只警告），
        // 不能当“无法抽测”悄悄跳过，否则域名写错的源添加时不吭声
        val outcome = SourcePrecheck.classifyValidationFailure(
            java.net.UnknownHostException("DNS 解析失败：ali-m-l-cztv.com")
        )
        assertTrue(outcome is ProbeOutcome.Failed)
        assertEquals(
            "DNS 解析失败",
            (outcome as ProbeOutcome.Failed).reason
        )
    }

    @Test
    fun `classifyValidationFailure marks malformed address as failed`() {
        val outcome = SourcePrecheck.classifyValidationFailure(
            IllegalStateException("地址格式错误，已拒绝：http://[::1")
        )
        assertTrue(outcome is ProbeOutcome.Failed)
    }

    @Test
    fun `classifyValidationFailure keeps private address refusal as skipped`() {
        // 私有地址拒绝是安全策略不是源坏了，仍记跳过、不判死
        val outcome = SourcePrecheck.classifyValidationFailure(
            IllegalStateException("域名解析到私有地址，已拒绝（DNS 重绑定防护）：example.com")
        )
        assertTrue(outcome is ProbeOutcome.Skipped)
    }

    @Test
    fun `classifyValidationFailure skips other errors`() {
        val outcome = SourcePrecheck.classifyValidationFailure(
            IllegalStateException("地址指向私有网络，已拒绝：10.0.0.1")
        )
        assertTrue(outcome is ProbeOutcome.Skipped)
    }
}
