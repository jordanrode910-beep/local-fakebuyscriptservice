package de.atvremote.protocol

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Apple's OPACK binary serialization format (used by the Companion protocol).
 */
object Opack {

    fun pack(value: Any?): ByteArray {
        val out = ByteArrayOutputStream()
        write(out, value)
        return out.toByteArray()
    }

    fun unpack(data: ByteArray): Any? = Reader(data).read()

    @Suppress("UNCHECKED_CAST")
    fun unpackMap(data: ByteArray): Map<String, Any?> =
        (unpack(data) as? Map<String, Any?>) ?: emptyMap()

    // ---------------------------------------------------------------- encoder

    private fun write(o: ByteArrayOutputStream, v: Any?) {
        when (v) {
            null -> o.write(0x04)
            is Boolean -> o.write(if (v) 0x01 else 0x02)
            is Byte -> writeInt(o, v.toLong())
            is Short -> writeInt(o, v.toLong())
            is Int -> writeInt(o, v.toLong())
            is Long -> writeInt(o, v)
            is Float -> {
                o.write(0x35)
                o.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
            }
            is Double -> {
                o.write(0x36)
                o.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(v).array())
            }
            is String -> {
                val b = v.toByteArray(Charsets.UTF_8)
                val n = b.size
                when {
                    n <= 0x20 -> o.write(0x40 + n)
                    n <= 0xFF -> { o.write(0x61); writeLe(o, n.toLong(), 1) }
                    n <= 0xFFFF -> { o.write(0x62); writeLe(o, n.toLong(), 2) }
                    n <= 0xFFFFFF -> { o.write(0x63); writeLe(o, n.toLong(), 3) }
                    else -> { o.write(0x64); writeLe(o, n.toLong(), 4) }
                }
                o.write(b)
            }
            is ByteArray -> {
                val n = v.size
                when {
                    n <= 0x20 -> o.write(0x70 + n)
                    n <= 0xFF -> { o.write(0x91); writeLe(o, n.toLong(), 1) }
                    n <= 0xFFFF -> { o.write(0x92); writeLe(o, n.toLong(), 2) }
                    else -> { o.write(0x93); writeLe(o, n.toLong(), 4) }
                }
                o.write(v)
            }
            is List<*> -> {
                o.write(0xD0 + minOf(v.size, 0xF))
                v.forEach { write(o, it) }
                if (v.size >= 0xF) o.write(0x03)
            }
            is Map<*, *> -> {
                o.write(0xE0 + minOf(v.size, 0xF))
                v.forEach { (k, value) -> write(o, k); write(o, value) }
                if (v.size >= 0xF) o.write(0x03)
            }
            else -> throw IllegalArgumentException("OPACK: unsupported type ${v::class}")
        }
    }

    private fun writeInt(o: ByteArrayOutputStream, v: Long) {
        when {
            v in 0..0x27 -> o.write((0x08 + v).toInt())
            v in 0..0xFF -> { o.write(0x30); writeLe(o, v, 1) }
            v in 0..0xFFFF -> { o.write(0x31); writeLe(o, v, 2) }
            v in 0..0xFFFFFFFFL -> { o.write(0x32); writeLe(o, v, 4) }
            else -> { o.write(0x33); writeLe(o, v, 8) }
        }
    }

    private fun writeLe(o: ByteArrayOutputStream, v: Long, n: Int) {
        for (i in 0 until n) o.write(((v ushr (8 * i)) and 0xFF).toInt())
    }

    // ---------------------------------------------------------------- decoder

    private class Reader(val d: ByteArray) {
        var p = 0
        val objects = ArrayList<Any?>()

        private fun u8(): Int = d[p++].toInt() and 0xFF

        private fun le(n: Int): Long {
            var r = 0L
            for (i in 0 until n) r = r or ((d[p + i].toLong() and 0xFF) shl (8 * i))
            p += n
            return r
        }

        private fun bytes(n: Int): ByteArray {
            require(n >= 0 && p + n <= d.size) { "OPACK: truncated data" }
            val r = d.copyOfRange(p, p + n)
            p += n
            return r
        }

        private fun string(n: Int) = String(bytes(n), Charsets.UTF_8)

        fun read(): Any? {
            val t = u8()
            var add = true
            val v: Any? = when (t) {
                0x01 -> { add = false; true }
                0x02 -> { add = false; false }
                0x04 -> { add = false; null }
                0x05 -> bytes(16) // UUID
                0x06 -> ByteBuffer.wrap(bytes(8)).order(ByteOrder.LITTLE_ENDIAN).double // date
                in 0x08..0x2F -> { add = false; (t - 8).toLong() }
                0x30 -> le(1)
                0x31 -> le(2)
                0x32 -> le(4)
                0x33 -> le(8)
                0x35 -> ByteBuffer.wrap(bytes(4)).order(ByteOrder.LITTLE_ENDIAN).float.toDouble()
                0x36 -> ByteBuffer.wrap(bytes(8)).order(ByteOrder.LITTLE_ENDIAN).double
                in 0x40..0x60 -> string(t - 0x40)
                in 0x61..0x64 -> string(le(t - 0x60).toInt())
                in 0x70..0x90 -> bytes(t - 0x70)
                0x91 -> bytes(le(1).toInt())
                0x92 -> bytes(le(2).toInt())
                0x93 -> bytes(le(4).toInt())
                0x94 -> bytes(le(8).toInt())
                in 0xA0..0xC0 -> { add = false; objects[t - 0xA0] }
                in 0xC1..0xC4 -> { add = false; objects[le(t - 0xC0).toInt()] }
                in 0xD0..0xDF -> {
                    val list = ArrayList<Any?>()
                    if (t == 0xDF) {
                        while (d[p].toInt() and 0xFF != 0x03) list.add(read())
                        p++
                    } else {
                        repeat(t - 0xD0) { list.add(read()) }
                    }
                    list
                }
                in 0xE0..0xEF -> {
                    val map = LinkedHashMap<String, Any?>()
                    if (t == 0xEF) {
                        while (d[p].toInt() and 0xFF != 0x03) {
                            val k = read(); map[k.toString()] = read()
                        }
                        p++
                    } else {
                        repeat(t - 0xE0) { val k = read(); map[k.toString()] = read() }
                    }
                    map
                }
                else -> throw IllegalArgumentException("OPACK: unknown tag 0x%02x".format(t))
            }
            if (add && objects.none { same(it, v) }) objects.add(v)
            return v
        }

        private fun same(a: Any?, b: Any?): Boolean =
            if (a is ByteArray && b is ByteArray) a.contentEquals(b) else a == b
    }
}
