package com.ryn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.6：跨引擎回退梯子整台 30 秒预算（AutoSwitch.kt TuningBudget） */
class TuningBudgetTest {

    @Test
    fun remainingFullWhenNotStarted() {
        assertEquals(TuningBudget.BUDGET_MS, TuningBudget.remainingMs(0L, 50_000L))
        assertEquals(30_000L, TuningBudget.BUDGET_MS)
    }

    @Test
    fun remainingDecreasesWithElapsed() {
        assertEquals(20_000L, TuningBudget.remainingMs(100_000L, 110_000L))
        assertEquals(1L, TuningBudget.remainingMs(100_000L, 129_999L))
    }

    @Test
    fun remainingFloorsAtZero() {
        assertEquals(0L, TuningBudget.remainingMs(100_000L, 130_000L))
        assertEquals(0L, TuningBudget.remainingMs(100_000L, 999_999L))
    }

    @Test
    fun exhaustedOnlyAfterBudgetAndOnlyWhenStarted() {
        assertTrue(TuningBudget.exhausted(100_000L, 130_000L))
        assertTrue(TuningBudget.exhausted(100_000L, 200_000L))
        assertFalse(TuningBudget.exhausted(100_000L, 129_999L))
        assertFalse(TuningBudget.exhausted(0L, 999_999L))
    }

    @Test
    fun capDelayNeverExceedsRemaining() {
        assertEquals(10_000L, TuningBudget.capDelayMs(100_000L, 115_000L, 10_000L))
        assertEquals(15_000L, TuningBudget.capDelayMs(100_000L, 115_000L, 20_000L))
        assertEquals(0L, TuningBudget.capDelayMs(100_000L, 135_000L, 10_000L))
        // 未起表不改原超时
        assertEquals(20_000L, TuningBudget.capDelayMs(0L, 115_000L, 20_000L))
    }
}

/** v1.0.6：EPG 自动匹配（Data.kt EpgAutoMatch） */
class EpgAutoMatchTest {

    @Test
    fun stripTypeSuffixPeelsOneWordOnly() {
        assertEquals("cctv1", EpgAutoMatch.stripTypeSuffix("cctv1综合"))
        assertEquals("cctv1", EpgAutoMatch.stripTypeSuffix("cctv1新闻"))
        assertEquals("cctv1", EpgAutoMatch.stripTypeSuffix("cctv1台"))
        assertEquals("cctv1", EpgAutoMatch.stripTypeSuffix("cctv1"))
        // 只剥一层，不把「综合新闻」剥两次
        assertEquals("cctv1综合", EpgAutoMatch.stripTypeSuffix("cctv1综合新闻"))
    }

    @Test
    fun singleNonDigitEditAcceptsOneTypo() {
        assertTrue(EpgAutoMatch.singleNonDigitEdit("湖南卫视", "湖南卫仕"))
        assertTrue(EpgAutoMatch.singleNonDigitEdit("湖南卫视", "湖南卫视台"))
        assertFalse(EpgAutoMatch.singleNonDigitEdit("湖南卫视", "湖南卫视"))
    }

    @Test
    fun singleNonDigitEditRejectsDigitDifferences() {
        // 数字差异一律不算：CCTV-4 与 CCTV-5 不是笔误
        assertFalse(EpgAutoMatch.singleNonDigitEdit("cctv4", "cctv5"))
        // 数字后多一个 k 是分辨率后缀，不是笔误
        assertFalse(EpgAutoMatch.singleNonDigitEdit("cctv4", "cctv4k"))
        // 短名（长度 <4）一字之差误伤太大，不判
        assertFalse(EpgAutoMatch.singleNonDigitEdit("abc", "abd"))
        assertFalse(EpgAutoMatch.singleNonDigitEdit("tv", "tu"))
        // 省名只差第 2 字（湖南/湖北、山东/山西）：宁可漏配不错配
        assertFalse(EpgAutoMatch.singleNonDigitEdit("湖南卫视", "湖北卫视"))
        assertFalse(EpgAutoMatch.singleNonDigitEdit("山东卫视", "山西卫视"))
        // 两处差异不算
        assertFalse(EpgAutoMatch.singleNonDigitEdit("湖南卫视", "湖北电视"))
    }

    @Test
    fun matchTypeSuffix() {
        assertEquals(
            "cctv1",
            EpgAutoMatch.match("cctv1综合", setOf("cctv1", "湖南卫视"))
        )
        // 候选带后缀、频道名不带，也能反向剥
        assertEquals(
            "cctv1综合",
            EpgAutoMatch.match("cctv1", setOf("cctv1综合", "湖南卫视"))
        )
    }

    @Test
    fun matchTypo() {
        assertEquals(
            "湖南卫视",
            EpgAutoMatch.match("湖南卫仕", setOf("湖南卫视", "浙江卫视"))
        )
    }

    @Test
    fun matchReturnsNullWhenAmbiguous() {
        // 「cctv1」规则 1 命中，「cctv1综艺」规则 2 命中（综艺/综合一字之差），
        // 两个不同候选同时命中不猜
        assertNull(
            EpgAutoMatch.match("cctv1综合", setOf("cctv1", "cctv1综艺"))
        )
    }

    @Test
    fun matchReturnsNullWhenNoCandidate() {
        assertNull(EpgAutoMatch.match("浙江卫视", setOf("cctv1", "湖南卫视")))
        assertNull(EpgAutoMatch.match("", setOf("cctv1")))
        assertNull(EpgAutoMatch.match("cctv4", setOf("cctv4k")))
    }
}

/** v1.0.6：解码偏好有效期（Data.kt DecodePrefPolicy） */
class DecodePrefPolicyTest {

    @Test
    fun validWithinSevenDays() {
        val now = 1_000_000_000L
        val day = 24L * 3600_000L
        assertTrue(DecodePrefPolicy.isValid(now - 6 * day, now))
        assertTrue(DecodePrefPolicy.isValid(now - 1_000L, now))
    }

    @Test
    fun expiredAfterSevenDays() {
        val now = 1_000_000_000L
        val day = 24L * 3600_000L
        assertFalse(DecodePrefPolicy.isValid(now - 8 * day, now))
        // 正好满 7 天按过期算（< 有效期才有效）
        assertFalse(DecodePrefPolicy.isValid(now - 7 * day, now))
    }

    @Test
    fun futureTimestampCountsAsValid() {
        val now = 1_000_000_000L
        assertTrue(DecodePrefPolicy.isValid(now + 1_000L, now))
        // 0 时间戳（无记录）按无效
        assertFalse(DecodePrefPolicy.isValid(0L, now))
    }
}

/** v1.0.6：EpgData 模糊查找（精确/归一化直查失败后走 EpgAutoMatch） */
class EpgDataFuzzyTest {

    private val nowMs = 1_000_000L

    private fun epgData(): EpgData {
        val programmes = listOf(
            Programme("新闻联播", 900_000L, 1_100_000L),
            Programme("天气预报", 1_100_000L, 1_200_000L)
        )
        return EpgData(
            byChannelId = mapOf("cctv1" to programmes),
            idToNames = mapOf("cctv1" to listOf("CCTV-1 综合"))
        )
    }

    @Test
    fun fuzzyMatchByNameSuffixFindsProgramme() {
        // 频道名「CCTV1综合台」直查不到（归一化后是 cctv1综合台），
        // 剥掉末尾「台」后与 EPG 侧「cctv1综合」高置信度命中
        val (current, next) = epgData().nowNext(
            Channel(name = "CCTV1综合台", group = "央视"), nowMs
        )
        assertEquals("新闻联播", current?.title)
        assertEquals("天气预报", next?.title)
    }

    @Test
    fun fuzzyMatchByWrongTvgIdFindsProgramme() {
        // 台名完全对不上时，再按 tvg-id 模糊匹配：写错的「CCTV1综合」
        // 剥后缀后命中 EPG 侧「cctv1综合」
        val (current, _) = epgData().nowNext(
            Channel(name = "湖南卫视", group = "卫视", tvgId = "CCTV1综合"), nowMs
        )
        assertEquals("新闻联播", current?.title)
    }

    @Test
    fun noMatchReturnsNull() {
        val (current, next) = epgData().nowNext(
            Channel(name = "浙江卫视", group = "卫视"), nowMs
        )
        assertNull(current)
        assertNull(next)
    }

    @Test
    fun programmesForUsesFuzzyMatch() {
        val list = epgData().programmesFor(
            Channel(name = "CCTV1综合台", group = "央视")
        )
        assertEquals(2, list.size)
        assertEquals("新闻联播", list[0].title)
        assertEquals("天气预报", list[1].title)
    }
}
