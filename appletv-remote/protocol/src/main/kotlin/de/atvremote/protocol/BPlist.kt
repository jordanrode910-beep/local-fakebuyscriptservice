package de.atvremote.protocol

import java.io.ByteArrayOutputStream

/** Minimal Apple binary property list (bplist00) writer/reader. */
object BPlist {

    // ---------------------------------------------------------------- writer

    fun encode(root: Any?): ByteArray {
        val objects = ArrayList<Any?>()
        val children = HashMap<Int, List<Int>>() // index -> child refs (array or dict keys+values)

        fun add(v: Any?): Int {
            val idx = objects.size
            objects.add(v)
            when (v) {
                is Map<*, *> -> {
                    val keys = v.keys.map { add(it.toString()) }
                    val vals = v.values.map { add(it) }
                    children[idx] = keys + vals
                }
                is List<*> -> children[idx] = v.map { add(it) }
            }
            return idx
        }
        add(root)

        val refSize = if (objects.size < 256) 1 else 2
        val out = ByteArrayOutputStream()
        out.write("bplist00".toByteArray())
        val offsets = IntArray(objects.size)

        fun writeSizedMarker(type: Int, count: Int) {
            if (count < 15) out.write(type or count)
            else { out.write(type or 0xF); writeInt(out, count.toLong()) }
        }
        fun writeRef(r: Int) {
            if (refSize == 1) out.write(r) else { out.write(r shr 8); out.write(r and 0xFF) }
        }

        objects.forEachIndexed { i, v ->
            offsets[i] = out.size()
            when (v) {
                null -> out.write(0x00)
                is Boolean -> out.write(if (v) 0x09 else 0x08)
                is Int, is Long, is Short, is Byte -> writeInt(out, (v as Number).toLong())
                is Float, is Double -> {
                    out.write(0x23)
                    val bits = java.lang.Double.doubleToLongBits((v as Number).toDouble())
                    for (s in 7 downTo 0) out.write(((bits ushr (8 * s)) and 0xFF).toInt())
                }
                is ByteArray -> { writeSizedMarker(0x40, v.size); out.write(v) }
                is String -> {
                    if (v.all { it.code < 128 }) {
                        writeSizedMarker(0x50, v.length); out.write(v.toByteArray(Charsets.US_ASCII))
                    } else {
                        writeSizedMarker(0x60, v.length); out.write(v.toByteArray(Charsets.UTF_16BE))
                    }
                }
                is List<*> -> { writeSizedMarker(0xA0, v.size); children[i]!!.forEach { writeRef(it) } }
                is Map<*, *> -> { writeSizedMarker(0xD0, v.size); children[i]!!.forEach { writeRef(it) } }
                else -> throw IllegalArgumentException("bplist: unsupported ${v::class}")
            }
        }
        val offsetTableStart = out.size()
        val offSize = when {
            offsetTableStart < 0x100 -> 1
            offsetTableStart < 0x10000 -> 2
            else -> 4
        }
        offsets.forEach { o -> for (s in offSize - 1 downTo 0) out.write((o ushr (8 * s)) and 0xFF) }
        // trailer
        repeat(6) { out.write(0) }
        out.write(offSize)
        out.write(refSize)
        writeBE(out, objects.size.toLong(), 8)
        writeBE(out, 0, 8)
        writeBE(out, offsetTableStart.toLong(), 8)
        return out.toByteArray()
    }

    private fun writeInt(out: ByteArrayOutputStream, v: Long) {
        when {
            v in 0..0xFF -> { out.write(0x10); writeBE(out, v, 1) }
            v in 0..0xFFFF -> { out.write(0x11); writeBE(out, v, 2) }
            v in 0..0xFFFFFFFFL -> { out.write(0x12); writeBE(out, v, 4) }
            else -> { out.write(0x13); writeBE(out, v, 8) }
        }
    }

    private fun writeBE(out: ByteArrayOutputStream, v: Long, n: Int) {
        for (s in n - 1 downTo 0) out.write(((v ushr (8 * s)) and 0xFF).toInt())
    }

    // ---------------------------------------------------------------- reader

    fun decode(data: ByteArray): Any? {
        require(data.size >= 40 && String(data, 0, 6) == "bplist") { "keine bplist" }
        val t = data.size - 32
        val offSize = data[t + 6].toInt() and 0xFF
        val refSize = data[t + 7].toInt() and 0xFF
        val numObjects = be(data, t + 8, 8).toInt()
        val top = be(data, t + 16, 8).toInt()
        val tableStart = be(data, t + 24, 8).toInt()
        val offsets = IntArray(numObjects) { be(data, tableStart + it * offSize, offSize).toInt() }

        fun parse(idx: Int, depth: Int): Any? {
            require(depth < 64) { "bplist zu tief" }
            var p = offsets[idx]
            val marker = data[p++].toInt() and 0xFF
            val type = marker shr 4
            val info = marker and 0xF
            fun count(): Int {
                if (info != 0xF) return info
                val m = data[p++].toInt() and 0xFF
                val n = 1 shl (m and 0xF)
                val c = be(data, p, n).toInt(); p += n
                return c
            }
            return when (type) {
                0x0 -> when (marker) { 0x08 -> false; 0x09 -> true; else -> null }
                0x1 -> { val n = 1 shl info; val v = be(data, p, n); if (n == 8) v else v }
                0x2 -> {
                    val n = 1 shl info
                    val bits = be(data, p, n)
                    if (n == 4) java.lang.Float.intBitsToFloat(bits.toInt()).toDouble()
                    else java.lang.Double.longBitsToDouble(bits)
                }
                0x3 -> java.lang.Double.longBitsToDouble(be(data, p, 8)) // date
                0x4 -> { val c = count(); data.copyOfRange(p, p + c) }
                0x5 -> { val c = count(); String(data, p, c, Charsets.US_ASCII) }
                0x6 -> { val c = count(); String(data, p, c * 2, Charsets.UTF_16BE) }
                0x8 -> be(data, p, info + 1) // UID
                0xA -> {
                    val c = count()
                    (0 until c).map { parse(be(data, p + it * refSize, refSize).toInt(), depth + 1) }
                }
                0xD -> {
                    val c = count()
                    val map = LinkedHashMap<String, Any?>()
                    for (i in 0 until c) {
                        val k = parse(be(data, p + i * refSize, refSize).toInt(), depth + 1)
                        val v = parse(be(data, p + (c + i) * refSize, refSize).toInt(), depth + 1)
                        map[k.toString()] = v
                    }
                    map
                }
                else -> null
            }
        }
        return parse(top, 0)
    }

    private fun be(d: ByteArray, off: Int, n: Int): Long {
        var r = 0L
        for (i in 0 until n) r = (r shl 8) or (d[off + i].toLong() and 0xFF)
        return r
    }
}
