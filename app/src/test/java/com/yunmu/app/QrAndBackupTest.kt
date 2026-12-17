package com.yunmu.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndBackupTest {

    @Test
    fun qrVersionAndSize() {
        // 字节模式 M 级：14 字节以内版本 1（21×21），推送地址约 36 字符版本 3（29×29）
        assertEquals(21, QrEncoder.encode("HELLO")!!.size)
        assertEquals(29, QrEncoder.encode("http://192.168.1.5:54321/?t=abcd1234")!!.size)
        assertEquals(41, QrEncoder.encode("C".repeat(106))!!.size)
        assertNull(QrEncoder.encode("C".repeat(107)))
    }

    @Test
    fun qrFinderAndDarkModule() {
        val m = QrEncoder.encode("http://192.168.1.5:54321/?t=abcd1234")!!
        // 左上定位图案外框与中心
        assertTrue(m[0][0] && m[0][6] && m[6][0] && m[3][3])
        assertTrue(!m[1][1] && !m[5][5])
        // 暗模块固定为深色
        assertTrue(m[m.size - 8][8])
    }

    @Test
    fun qrDeterministic() {
        val a = QrEncoder.encode("yunmu-test")!!
        val b = QrEncoder.encode("yunmu-test")!!
        assertTrue(a.contentDeepEquals(b))
        assertNotNull(a)
    }

    @Test
    fun backupInspectValidatesTagAndVersion() {
        val good = """{"app":"yunmu-live-backup","version":1,"exportedAt":"2026-12-16 18:00",
            "sources":[{"name":"a","url":"https://example.com/x.m3u","enabled":true}],
            "favorites":["cctv1","cctv2"]}"""
        val summary = Backup.inspect(good)
        assertNotNull(summary)
        assertEquals(1, summary!!.sourceCount)
        assertEquals(2, summary.favoriteCount)
        assertNull(Backup.inspect("""{"app":"other","version":1,"sources":[]}"""))
        assertNull(Backup.inspect("""{"app":"yunmu-live-backup","version":99,"sources":[]}"""))
        assertNull(Backup.inspect("not json"))
        assertNull(Backup.inspect("""{"app":"yunmu-live-backup","version":1}"""))
    }
}
