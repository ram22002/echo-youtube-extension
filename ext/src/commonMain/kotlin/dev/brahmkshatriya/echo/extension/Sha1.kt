package dev.brahmkshatriya.echo.extension

/**
 * Pure-Kotlin SHA-1 (FIPS 180-4) used for YouTube Music SAPISIDHASH authentication headers
 * across all KMP/Wasm-WASI targets without JVM java.security dependencies.
 */
internal object Sha1 {
    private val hexChars = "0123456789abcdef".toCharArray()

    fun hex(input: String): String = toHex(digest(input.encodeToByteArray()))

    private fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hexChars[v ushr 4]
            out[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return out.concatToString()
    }

    private fun digest(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8L
        val paddedLen = ((input.size + 9 + 63) / 64) * 64
        val msg = ByteArray(paddedLen)
        input.copyInto(msg)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[paddedLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xFFL).toByte()
        }

        var h0 = 0x67452301
        var h1 = -0x10325477 // 0xEFCDAB89
        var h2 = -0x67452302 // 0x98BADCFE
        var h3 = 0x10325476
        var h4 = -0x3c2d1e10 // 0xC3D2E1F0

        val w = IntArray(80)
        var offset = 0
        while (offset < msg.size) {
            for (i in 0 until 16) {
                val idx = offset + i * 4
                w[i] = ((msg[idx].toInt() and 0xFF) shl 24) or
                    ((msg[idx + 1].toInt() and 0xFF) shl 16) or
                    ((msg[idx + 2].toInt() and 0xFF) shl 8) or
                    (msg[idx + 3].toInt() and 0xFF)
            }
            for (i in 16 until 80) {
                w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
            }

            var a = h0
            var b = h1
            var c = h2
            var d = h3
            var e = h4

            for (i in 0 until 80) {
                val (f, k) = when (i) {
                    in 0..19 -> ((b and c) or (b.inv() and d)) to 0x5A827999
                    in 20..39 -> (b xor c xor d) to 0x6ED9EBA1
                    in 40..59 -> ((b and c) or (b and d) or (c and d)) to -0x70e44324 // 0x8F1BBCDC
                    else -> (b xor c xor d) to -0x359d3e2a // 0xCA62C1D6
                }
                val temp = a.rotateLeft(5) + f + e + k + w[i]
                e = d
                d = c
                c = b.rotateLeft(30)
                b = a
                a = temp
            }

            h0 += a
            h1 += b
            h2 += c
            h3 += d
            h4 += e
            offset += 64
        }

        val out = ByteArray(20)
        intToBytes(h0, out, 0)
        intToBytes(h1, out, 4)
        intToBytes(h2, out, 8)
        intToBytes(h3, out, 12)
        intToBytes(h4, out, 16)
        return out
    }

    private fun intToBytes(value: Int, out: ByteArray, offset: Int) {
        out[offset] = (value ushr 24).toByte()
        out[offset + 1] = (value ushr 16).toByte()
        out[offset + 2] = (value ushr 8).toByte()
        out[offset + 3] = value.toByte()
    }
}
