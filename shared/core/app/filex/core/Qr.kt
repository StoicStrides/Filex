package app.filex.core

/**
 * Turns a short text into a QR code, as rows of dark and light. Only what Filex needs: up to 106 bytes, with enough to
 * spare that a scratch or a reflection doesn't matter.
 */
object Qr {
    /** For versions 1 to 6 at level M: how many bytes of data in each block, for each block, and how many to repair them with. */
    private val BLOCKS = listOf(listOf(16) to 10, listOf(28) to 16, listOf(44) to 26, listOf(32, 32) to 18, listOf(43, 43) to 24, listOf(27, 27, 27, 27) to 16)

    fun of(text: String): Array<BooleanArray> {
        val bytes = text.toByteArray()
        val version = BLOCKS.indexOfFirst { (blocks, _) -> blocks.sum() >= bytes.size + 2 } + 1
        require(version > 0) { "too long for a code" }
        val (blocks, extra) = BLOCKS[version - 1]
        val data = data(bytes, blocks.sum())
        var from = 0
        val parts = blocks.map { n -> data.copyOfRange(from, from + n).also { from += n } }
        val repairs = parts.map { repair(it, extra) }
        val all = ArrayList<Int>()
        for (i in 0 until blocks.max()) for (p in parts) if (i < p.size) all += p[i]
        for (i in 0 until extra) for (r in repairs) all += r[i]
        return (0..7).map { mask -> draw(version, all, mask) }.minBy(::penalty)
    }

    private fun data(bytes: ByteArray, room: Int): IntArray {
        val bits = ArrayList<Boolean>()
        fun put(v: Int, n: Int) { for (i in n - 1 downTo 0) bits += v shr i and 1 == 1 }
        put(4, 4)
        put(bytes.size, 8)
        bytes.forEach { put(it.toInt() and 255, 8) }
        put(0, minOf(4, room * 8 - bits.size))
        while (bits.size % 8 != 0) bits += false
        val out = IntArray(room)
        for (i in out.indices) out[i] = if (i < bits.size / 8) (0..7).fold(0) { v, k -> v * 2 + if (bits[i * 8 + k]) 1 else 0 } else if ((i - bits.size / 8) % 2 == 0) 0xEC else 0x11
        return out
    }

    // --- Repairing: Reed-Solomon over 256 numbers ------------------------------------------

    private fun times(a: Int, b: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = z shl 1 xor (z ushr 7) * 0x11D
            z = z xor (b ushr i and 1) * a
        }
        return z
    }

    private fun repair(data: IntArray, n: Int): IntArray {
        val by = IntArray(n).also { it[n - 1] = 1 }
        var root = 1
        repeat(n) {
            for (i in 0 until n) by[i] = times(by[i], root) xor if (i + 1 < n) by[i + 1] else 0
            root = times(root, 2)
        }
        val rest = IntArray(n)
        for (d in data) {
            val f = d xor rest[0]
            rest.copyInto(rest, 0, 1, n)
            rest[n - 1] = 0
            for (i in 0 until n) rest[i] = rest[i] xor times(by[i], f)
        }
        return rest
    }

    // --- Drawing ---------------------------------------------------------------------------

    private fun draw(version: Int, all: List<Int>, mask: Int): Array<BooleanArray> {
        val size = 17 + 4 * version
        val dark = Array(size) { BooleanArray(size) }
        val taken = Array(size) { BooleanArray(size) }
        fun set(x: Int, y: Int, on: Boolean) {
            if (x !in 0 until size || y !in 0 until size) return
            dark[y][x] = on
            taken[y][x] = true
        }
        for (i in 0 until size) {
            set(6, i, i % 2 == 0)
            set(i, 6, i % 2 == 0)
        }
        for ((cx, cy) in listOf(3 to 3, size - 4 to 3, 3 to size - 4)) for (dy in -4..4) for (dx in -4..4) maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)).let { set(cx + dx, cy + dy, it != 2 && it != 4) }
        if (version > 1) for (dy in -2..2) for (dx in -2..2) set(size - 7 + dx, size - 7 + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
        // Level M is 0, so only the mask is in there.
        var rest = mask
        repeat(10) { rest = rest shl 1 xor (rest ushr 9) * 0x537 }
        val format = mask shl 10 or rest xor 0x5412
        fun bit(i: Int) = format ushr i and 1 == 1
        for (i in 0..5) set(8, i, bit(i))
        set(8, 7, bit(6)); set(8, 8, bit(7)); set(7, 8, bit(8))
        for (i in 9..14) set(14 - i, 8, bit(i))
        for (i in 0..7) set(size - 1 - i, 8, bit(i))
        for (i in 8..14) set(8, size - 15 + i, bit(i))
        set(8, size - 8, true)

        var i = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (v in 0 until size) for (j in 0..1) {
                val x = right - j
                val y = if ((right + 1) and 2 == 0) size - 1 - v else v
                if (taken[y][x]) continue
                val on = i < all.size * 8 && all[i / 8] ushr (7 - i % 8) and 1 == 1
                i++
                dark[y][x] = on != flips(mask, x, y)
            }
            right -= 2
        }
        return dark
    }

    private fun flips(mask: Int, x: Int, y: Int) = when (mask) {
        0 -> (x + y) % 2
        1 -> y % 2
        2 -> x % 3
        3 -> (x + y) % 3
        4 -> (x / 3 + y / 2) % 2
        5 -> x * y % 2 + x * y % 3
        6 -> (x * y % 2 + x * y % 3) % 2
        else -> ((x + y) % 2 + x * y % 3) % 2
    } == 0

    /** How hard it would be to read: long runs, blocks, and too much of either. */
    private fun penalty(d: Array<BooleanArray>): Int {
        val n = d.size
        var sum = 0
        for (turned in listOf(false, true)) for (a in 0 until n) {
            var run = 0
            for (b in 0 until n) {
                fun at(k: Int) = if (turned) d[k][a] else d[a][k]
                run = if (b > 0 && at(b) == at(b - 1)) run + 1 else 1
                if (run == 5) sum += 3 else if (run > 5) sum++
                if (b >= 10) {
                    val line = (0..10).joinToString("") { if (at(b - 10 + it)) "1" else "0" }
                    if (line == "10111010000" || line == "00001011101") sum += 40
                }
            }
        }
        for (y in 1 until n) for (x in 1 until n) if (d[y][x] == d[y - 1][x] && d[y][x] == d[y][x - 1] && d[y][x] == d[y - 1][x - 1]) sum += 3
        return sum + kotlin.math.abs(d.sumOf { r -> r.count { it } } * 20 - n * n * 10) / (n * n) * 10
    }
}
