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
}
