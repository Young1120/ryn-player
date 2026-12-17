package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ErrorLogTest {

    @Test
    fun sanitizeUrlKeepsOnlyHost() {
        val out = LogSanitizer.sanitize(
            "拉取失败 https://live.example.com:8080/path/list.m3u?token=abc123&x=1 超时"
        )
        assertTrue(out.contains("https://live.example.com:8080/***"))
        assertFalse(out.contains("list.m3u"))
        assertFalse(out.contains("abc123"))
    }

    @Test
    fun sanitizeStripsUserInfoAndSecrets() {
        val out = LogSanitizer.sanitize(
            "http://user:pass123@192.168.1.5:8080/live.m3u password=hunter2 pin=1234 " +
                "Authorization: Bearer abc.def.ghi token: xyz789"
        )
        assertFalse(out.contains("pass123"))
        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("1234"))
        assertFalse(out.contains("abc.def.ghi"))
        assertFalse(out.contains("xyz789"))
        assertTrue(out.contains("192.168.1.5:8080"))
    }

    @Test
    fun sanitizeKeepsPlainText() {
        val text = "频道「CCTV-1」全部 3 条线路均不可用"
        assertEquals(text, LogSanitizer.sanitize(text))
    }

    private fun entry(i: Int, detail: String = "") = LogEntry(
        timeMs = 1_700_000_000_000L + i,
        type = "订阅",
        summary = "第 $i 条",
        detail = detail,
        version = "0.5.2",
        device = "Test / Android 14"
    )

    @Test
    fun trimKeepsLatest200() {
        val entries = (0 until 250).map { entry(it) }
        val trimmed = LogSanitizer.trim(entries)
        assertEquals(LogSanitizer.MAX_ENTRIES, trimmed.size)
        assertEquals("第 50 条", trimmed.first().summary)
        assertEquals("第 249 条", trimmed.last().summary)
    }

    @Test
    fun trimEnforcesByteLimit() {
        // 每条详情约 10KB，100 条远超 512KB，应从最旧开始丢弃
        val big = "x".repeat(10_000)
        val entries = (0 until 100).map { entry(it, big) }
        val trimmed = LogSanitizer.trim(entries)
        val bytes = trimmed.sumOf { LogSanitizer.encodedSize(it) }
        assertTrue(bytes <= LogSanitizer.MAX_BYTES)
        assertEquals("第 99 条", trimmed.last().summary)
        assertTrue(trimmed.size < 100)
    }

    @Test
    fun codecRoundTripWithMultilineStack() {
        val e = entry(1, "java.lang.Exception: boom\n\tat a.B.c(B.kt:1)\n路径 C:\\temp")
        val decoded = ErrorLogCodec.decode(ErrorLogCodec.encode(e))
        assertEquals(e, decoded)
    }

    @Test
    fun codecRejectsGarbage() {
        assertEquals(null, ErrorLogCodec.decode("not a log line"))
        assertEquals(null, ErrorLogCodec.decode(""))
    }
}
