package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSwitchPolicyTest {

    @Test
    fun nextUntriedLineSkipsTriedAndWraps() {
        assertEquals(1, AutoSwitchPolicy.nextUntriedLine(0, 3, setOf(0)))
        assertEquals(2, AutoSwitchPolicy.nextUntriedLine(0, 3, setOf(0, 1)))
        // 环形：当前在最后一条，前面还有没试过的
        assertEquals(0, AutoSwitchPolicy.nextUntriedLine(2, 3, setOf(2, 1)))
    }

    @Test
    fun nextUntriedLineReturnsNullWhenAllTriedOrSingle() {
        assertNull(AutoSwitchPolicy.nextUntriedLine(0, 3, setOf(0, 1, 2)))
        assertNull(AutoSwitchPolicy.nextUntriedLine(0, 1, setOf(0)))
        assertNull(AutoSwitchPolicy.nextUntriedLine(0, 0, emptySet()))
    }

    @Test
    fun repeatBufferingNeedsThreeInWindow() {
        val now = 100_000L
        assertFalse(AutoSwitchPolicy.isRepeatBuffering(listOf(now - 5_000, now - 1_000), now))
        assertTrue(
            AutoSwitchPolicy.isRepeatBuffering(
                listOf(now - 20_000, now - 5_000, now - 1_000), now
            )
        )
        // 窗口外的旧缓冲不计数
        assertFalse(
            AutoSwitchPolicy.isRepeatBuffering(
                listOf(now - 40_000, now - 35_000, now - 1_000), now
            )
        )
    }

    @Test
    fun cooldownWindow() {
        val last = 50_000L
        assertTrue(AutoSwitchPolicy.inCooldown(last, last + 5_000))
        assertFalse(AutoSwitchPolicy.inCooldown(last, last + AutoSwitchPolicy.COOLDOWN_MS))
        assertFalse(AutoSwitchPolicy.inCooldown(0L, last))
        assertEquals(
            AutoSwitchPolicy.COOLDOWN_MS - 5_000,
            AutoSwitchPolicy.cooldownRemainingMs(last, last + 5_000)
        )
        assertEquals(0L, AutoSwitchPolicy.cooldownRemainingMs(last, last + 99_000))
    }

    @Test
    fun audioCodecDisplayNameMapsMp2FromMimeAndCodecs() {
        // TS 里 MP2 按帧头报 audio/mpeg-L2；HLS 里可能只在 CODECS 写 mp2
        assertEquals("MP2", AudioCodecPolicy.displayName("audio/mpeg-L2", null))
        assertEquals("MP2", AudioCodecPolicy.displayName("audio/mpeg", "mp2"))
        assertEquals("MP1", AudioCodecPolicy.displayName("audio/mpeg-L1", null))
        // 同 mime 不同层不能混：audio/mpeg 无 codecs 时是 MP3
        assertEquals("MP3", AudioCodecPolicy.displayName("audio/mpeg", null))
        assertEquals("AC3", AudioCodecPolicy.displayName("audio/ac3", null))
        assertEquals("EAC3", AudioCodecPolicy.displayName("audio/eac3", null))
        assertEquals("DTS", AudioCodecPolicy.displayName("audio/vnd.dts", null))
        assertEquals("AAC", AudioCodecPolicy.displayName("audio/mp4a-latm", null))
        assertEquals("未知编码", AudioCodecPolicy.displayName(null, null))
    }

    @Test
    fun audioCodecIsMp2() {
        assertTrue(AudioCodecPolicy.isMp2("audio/mpeg-L2", null))
        assertTrue(AudioCodecPolicy.isMp2("audio/mpeg", "mp2"))
        assertFalse(AudioCodecPolicy.isMp2("audio/mpeg", null))
        assertFalse(AudioCodecPolicy.isMp2("audio/mpeg", "mp4a.40.2"))
        assertFalse(AudioCodecPolicy.isMp2("audio/mp4a-latm", null))
    }

    @Test
    fun mpegAudioLabelsAreFfmpegMp3Decodable() {
        // FFmpeg 只开 mp3 一个解码器，但它按帧头 layer 分支处理
        // Layer I/II/III，所以 MP1/MP2/MP3 都算 MPEG 音频可软解
        assertTrue(AudioCodecPolicy.isMpegAudio("MP1"))
        assertTrue(AudioCodecPolicy.isMpegAudio("MP2"))
        assertTrue(AudioCodecPolicy.isMpegAudio("MP3"))
        assertFalse(AudioCodecPolicy.isMpegAudio("AC3"))
        assertFalse(AudioCodecPolicy.isMpegAudio("DTS"))
        assertFalse(AudioCodecPolicy.isMpegAudio("AAC"))
    }

    @Test
    fun shouldAutoSwitchForUnsupportedMp2Gate() {
        // MP2 + FFmpeg 软解可用 → 不切线，软解直接出声（2026-12-18 改方案）
        assertFalse(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(listOf("MP2"), true)
        )
        assertFalse(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(
                listOf("MP1", "MP2"), true
            )
        )
        // MP2 + 软解不可用（原生库没编进本版）→ 仍切线，总比静音强
        assertTrue(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(listOf("MP2"), false)
        )
        // AC3/DTS：FFmpeg 只开 mp3，解不了 → 切线，与软解可用与否无关
        assertTrue(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(listOf("AC3"), true)
        )
        assertTrue(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(listOf("DTS"), true)
        )
        // 混合：MP2 + AC3 → 有一条解不了 → 切
        assertTrue(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(listOf("MP2", "AC3"), true)
        )
        // 空列表 → 不切
        assertFalse(
            AudioCodecPolicy.shouldAutoSwitchForUnsupported(emptyList(), true)
        )
    }

    @Test
    fun nextUntriedLineDifferentHostSkipsSameHost() {
        // 当前 a.com 失败：下一条同 host 不试，直接跳到 b.com
        assertEquals(
            2,
            AutoSwitchPolicy.nextUntriedLineDifferentHost(
                0, listOf("a.com", "a.com", "b.com", "a.com"), setOf(0)
            )
        )
        // 环形：当前在 b.com，后面只有 a.com，绕回前面也没有其他 host
        // （下标 0 的 a.com 与下标 3 的 a.com 都不是 b.com，应选最近的 3）
        assertEquals(
            3,
            AutoSwitchPolicy.nextUntriedLineDifferentHost(
                2, listOf("a.com", "a.com", "b.com", "a.com"), setOf(2)
            )
        )
    }

    @Test
    fun nextUntriedLineDifferentHostReturnsNullWhenAllSameHost() {
        // 全是同一 host：DNS 失败时没有可切的不同 host，不烧线
        assertNull(
            AutoSwitchPolicy.nextUntriedLineDifferentHost(
                0, listOf("a.com", "a.com", "a.com"), setOf(0)
            )
        )
        assertNull(
            AutoSwitchPolicy.nextUntriedLineDifferentHost(0, listOf("a.com"), setOf(0))
        )
    }

    @Test
    fun nextUntriedLineDifferentHostSkipsTriedDifferentHost() {
        // 不同 host 但已试过也跳过，取下一个不同 host
        assertEquals(
            2,
            AutoSwitchPolicy.nextUntriedLineDifferentHost(
                0, listOf("a.com", "b.com", "c.com"), setOf(0, 1)
            )
        )
        // 不同 host 全部试过返回 null
        assertNull(
            AutoSwitchPolicy.nextUntriedLineDifferentHost(
                0, listOf("a.com", "b.com", "c.com"), setOf(0, 1, 2)
            )
        )
    }

    @Test
    fun severeDroppedFramesNeedsThreshold() {
        assertFalse(AutoSwitchPolicy.isSevereDroppedFrames(59))
        assertTrue(AutoSwitchPolicy.isSevereDroppedFrames(60))
        assertTrue(AutoSwitchPolicy.isSevereDroppedFrames(600))
    }

    @Test
    fun nextUntriedLinePreferLowerResPicksHighestLower() {
        // 当前 1080p：未试线路里最高低于 1080p 的是 720p，不是顺序下一条
        assertEquals(
            1,
            AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
                0, listOf(1080, 720, 1080), setOf(0)
            )
        )
        // 当前 720p：低于它的只有 480p
        assertEquals(
            2,
            AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
                1, listOf(1080, 720, 480), setOf(1)
            )
        )
        // 没有更低档时按顺序取下一条未试线路
        assertEquals(
            0,
            AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
                2, listOf(1080, 720, 480), setOf(2)
            )
        )
        // 分辨率未知时退化为顺序选线
        assertEquals(
            1,
            AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
                0, listOf(0, 0, 0), setOf(0)
            )
        )
        // 全部试过返回 null
        assertNull(
            AutoSwitchPolicy.nextUntriedLinePreferLowerRes(
                0, listOf(1080, 720), setOf(0, 1)
            )
        )
    }
}
