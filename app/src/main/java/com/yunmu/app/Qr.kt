package com.yunmu.app

/**
 * 最小 QR 编码器：字节模式、纠错等级 M、版本 1–6、固定掩码 0。
 *
 * 离线依赖仓库没有 zxing，为扫码添加订阅手写实现。掩码固定为 0 是合法的
 * （解码端按格式信息里的掩码号还原），省去掩码评分。版本 6-M 字节容量
 * 106 字节，足够放局域网推送地址（约 40 字符）。
 * 正确性已用 zxing-cpp 解码验证（版本 1–6 含中文均可扫出原文）。
 */
object QrEncoder {

    // 版本 -> (总码字, 每块纠错码字, 块数, 每块数据码字)；M 级 1–6 版块大小均等
    private val SPECS = mapOf(
        1 to intArrayOf(26, 10, 1, 16),
        2 to intArrayOf(44, 16, 1, 28),
        3 to intArrayOf(70, 26, 1, 44),
        4 to intArrayOf(100, 18, 2, 32),
        5 to intArrayOf(134, 24, 2, 43),
        6 to intArrayOf(172, 16, 4, 27)
    )
    private val ALIGNMENT = mapOf(
        2 to intArrayOf(6, 18), 3 to intArrayOf(6, 22), 4 to intArrayOf(6, 26),
        5 to intArrayOf(6, 30), 6 to intArrayOf(6, 34)
    )
    private val REMAINDER_BITS = mapOf(1 to 0, 2 to 7, 3 to 7, 4 to 7, 5 to 7, 6 to 7)

    /** 编码为模块矩阵，true = 深色模块。不含静区，绘制时自行留边。超长返回 null。 */
    fun encode(text: String): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..6).firstOrNull { v ->
            val dataCw = SPECS.getValue(v)[2] * SPECS.getValue(v)[3]
            4 + 8 + bytes.size * 8 <= dataCw * 8
        } ?: return null
        val (totalCw, ecPerBlock, blocks, dataPerBlock) = SPECS.getValue(version).toList()
        val dataCwTotal = blocks * dataPerBlock

        // ---- 数据码字：模式(0100) + 长度(8 位) + 数据 + 终止符 + 填充 ----
        val bits = mutableListOf<Boolean>()
        fun put(value: Int, len: Int) {
            for (i in len - 1 downTo 0) bits += ((value shr i) and 1) == 1
        }
        put(0b0100, 4)
        put(bytes.size, 8)
        bytes.forEach { put(it.toInt() and 0xFF, 8) }
        val capacity = dataCwTotal * 8
        repeat(minOf(4, capacity - bits.size)) { bits += false }
        while (bits.size % 8 != 0) bits += false
        val padBytes = intArrayOf(0xEC, 0x11)
        var padIdx = 0
        while (bits.size < capacity) {
            put(padBytes[padIdx % 2], 8); padIdx++
        }
        val dataCodewords = IntArray(dataCwTotal) { i ->
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or if (bits[i * 8 + j]) 1 else 0
            v
        }

        // ---- 分块 + Reed-Solomon 纠错 + 交织 ----
        val dataBlocks = (0 until blocks).map { b ->
            dataCodewords.copyOfRange(b * dataPerBlock, (b + 1) * dataPerBlock)
        }
        val ecBlocks = dataBlocks.map { reedSolomon(it, ecPerBlock) }
        val finalBits = mutableListOf<Boolean>()
        for (i in 0 until dataPerBlock) for (b in 0 until blocks) {
            val cw = dataBlocks[b][i]
            for (j in 7 downTo 0) finalBits += ((cw shr j) and 1) == 1
        }
        for (i in 0 until ecPerBlock) for (b in 0 until blocks) {
            val cw = ecBlocks[b][i]
            for (j in 7 downTo 0) finalBits += ((cw shr j) and 1) == 1
        }
        repeat(REMAINDER_BITS.getValue(version)) { finalBits += false }
        check(finalBits.size == totalCw * 8 + REMAINDER_BITS.getValue(version))

        // ---- 绘制矩阵 ----
        val size = version * 4 + 17
        val modules = Array(size) { BooleanArray(size) }
        val isFunction = Array(size) { BooleanArray(size) }
        fun set(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                modules[y][x] = dark
                isFunction[y][x] = true
            }
        }
        // 定位图案 + 分隔符
        fun finder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                set(cx + dx, cy + dy, dist != 2 && dist != 4)
            }
        }
        finder(3, 3); finder(size - 4, 3); finder(3, size - 4)
        // 时序图案
        for (i in 0 until size) {
            if (!isFunction[6][i]) set(i, 6, i % 2 == 0)
            if (!isFunction[i][6]) set(6, i, i % 2 == 0)
        }
        // 校正图案
        ALIGNMENT[version]?.let { centers ->
            for (cy in centers) for (cx in centers) {
                // 跳过与定位图案重叠的三个角
                if ((cx == centers.first() && cy == centers.first()) ||
                    (cx == centers.first() && cy == centers.last()) ||
                    (cx == centers.last() && cy == centers.first())
                ) continue
                for (dy in -2..2) for (dx in -2..2) {
                    set(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                }
            }
        }
        // 格式信息预留 + 暗模块
        for (i in 0..8) {
            if (!isFunction[8][i]) set(i, 8, false)
            if (!isFunction[i][8]) set(8, i, false)
        }
        for (i in 0 until 8) {
            set(size - 1 - i, 8, false)
            set(8, size - 1 - i, false)
        }
        set(8, size - 8, true) // 暗模块

        // 数据放置：右下起双列之字形，跳过时序列，掩码 0：(行+列) 偶数翻转
        var bitIdx = 0
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            val rows = if (upward) (size - 1 downTo 0) else (0 until size)
            for (row in rows) {
                for (c in intArrayOf(col, col - 1)) {
                    if (!isFunction[row][c]) {
                        var dark = bitIdx < finalBits.size && finalBits[bitIdx]
                        if ((row + c) % 2 == 0) dark = !dark
                        modules[row][c] = dark
                        bitIdx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }

        // 格式信息：纠错 M（00）+ 掩码 0，BCH(15,5) + 掩码 0x5412
        val formatData = 0 // (00 shl 3) or 0
        var rem = formatData
        repeat(10) { rem = (rem shl 1) xor (if (rem shr 9 != 0) 0x537 else 0) }
        val formatBits = ((formatData shl 10) or (rem and 0x3FF)) xor 0x5412
        fun formatBit(i: Int) = ((formatBits shr i) and 1) == 1
        // 第一份：左上
        for (i in 0..5) set(8, i, formatBit(i))
        set(8, 7, formatBit(6))
        set(8, 8, formatBit(7))
        set(7, 8, formatBit(8))
        for (i in 9..14) set(14 - i, 8, formatBit(i))
        // 第二份：右上 + 左下
        for (i in 0..7) set(size - 1 - i, 8, formatBit(i))
        for (i in 8..14) set(8, size - 15 + i, formatBit(i))
        set(8, size - 8, true)

        return modules
    }

    // ---- GF(256) 与 Reed-Solomon（原语多项式 0x11D）----
    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun reedSolomon(data: IntArray, ecLen: Int): IntArray {
        // 生成多项式 ∏(x - α^i), i=0..ecLen-1
        var gen = intArrayOf(1)
        for (i in 0 until ecLen) {
            val next = IntArray(gen.size + 1)
            for (j in gen.indices) {
                next[j] = next[j] xor gfMul(gen[j], GF_EXP[i])
                next[j + 1] = next[j + 1] xor gen[j]
            }
            gen = next
        }
        // 多项式除法取余（gen 为升幂排列，最高次系数在末尾）
        val result = IntArray(ecLen)
        for (byte in data) {
            val factor = byte xor result[0]
            System.arraycopy(result, 1, result, 0, ecLen - 1)
            result[ecLen - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecLen) {
                    // gen[j] 是 x^j 系数；余式位置 j 对应 x^(ecLen-1-j)
                    result[j] = result[j] xor gfMul(gen[ecLen - 1 - j], factor)
                }
            }
        }
        return result
    }
}
