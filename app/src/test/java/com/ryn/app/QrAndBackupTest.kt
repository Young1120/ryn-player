package com.ryn.app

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
        val a = QrEncoder.encode("ryn-test")!!
        val b = QrEncoder.encode("ryn-test")!!
        assertTrue(a.contentDeepEquals(b))
        assertNotNull(a)
    }

    @Test
    fun backupInspectValidatesTagAndVersion() {
        val good = """{"app":"ryn-player-backup","version":1,"exportedAt":"2026-12-16 18:00",
            "sources":[{"name":"a","url":"https://example.com/x.m3u","enabled":true}],
            "favorites":["cctv1","cctv2"]}"""
        val summary = Backup.inspect(good)
        assertNotNull(summary)
        assertEquals(1, summary!!.sourceCount)
        assertEquals(2, summary.favoriteCount)
        assertNull(Backup.inspect("""{"app":"other","version":1,"sources":[]}"""))
        assertNull(Backup.inspect("""{"app":"ryn-player-backup","version":99,"sources":[]}"""))
        assertNull(Backup.inspect("not json"))
        assertNull(Backup.inspect("""{"app":"ryn-player-backup","version":1}"""))
    }

    @Test
    fun backupInspectAcceptsLegacyTag() {
        // 改名前（云幕直播）导出的备份 app 为 yunmu-live-backup：新版须能
        // 识别并导入，只认新 tag 会导致旧版备份无法迁移。
        val legacy = """{"app":"yunmu-live-backup","version":1,"exportedAt":"2026-12-22 18:00",
            "sources":[{"name":"a","url":"https://example.com/x.m3u","enabled":true}],
            "favorites":[]}"""
        val summary = Backup.inspect(legacy)
        assertNotNull(summary)
        assertEquals(1, summary!!.sourceCount)
    }

    @Test
    fun backupInspectCountsOnlyImportableSources() {
        // 计数口径须与 import 阶段 1 一致：非 http(s)、非本地地址即使带
        // content，import 也会直接丢弃（不可信地址不导入），inspect 不能
        // 把它计入可恢复数，否则确认弹窗的源数与实际恢复数对不上。
        // http(s) 带 content 仍按地址恢复、空地址带 content 恢复为本地源，
        // 这两类都计入。
        val mixed = """{"app":"ryn-player-backup","version":1,
            "sources":[
              {"name":"ok-http","url":"https://example.com/x.m3u","enabled":true},
              {"name":"http-with-content","url":"https://example.com/y.m3u","content":"#EXTM3U","enabled":true},
              {"name":"weird-with-content","url":"ftp://example.com/z.m3u","content":"#EXTM3U","enabled":true},
              {"name":"local-with-content","url":"","content":"#EXTM3U","enabled":true}
            ]}"""
        val summary = Backup.inspect(mixed)
        assertNotNull(summary)
        assertEquals(3, summary!!.sourceCount)
    }
}
