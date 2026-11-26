package de.atvremote.protocol

import java.io.ByteArrayOutputStream

/**
 * Minimal MPEG-TS muxer for a single H.264 video stream.
 */
class TsWriter {
    private val out = ByteArrayOutputStream()
    private val cc = IntArray(0x2000)

    companion object {
        const val PID_PMT = 0x1000
        const val PID_VIDEO = 0x0100
    }

    fun take(): ByteArray = out.toByteArray().also { out.reset() }

    private fun crc32(data: ByteArray, off: Int, len: Int): Int {
        var crc = -1
        for (i in off until off + len) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and 0x80000000.toInt() != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }

    private fun section(pid: Int, table: ByteArray) {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = (0x40 or (pid shr 8)).toByte()
        p[2] = (pid and 0xFF).toByte()
        p[3] = (0x10 or (cc[pid] and 0xF)).toByte(); cc[pid]++
        p[4] = 0 // pointer field
        System.arraycopy(table, 0, p, 5, table.size)
        val crc = crc32(table, 0, table.size)
        val o = 5 + table.size
        p[o] = (crc ushr 24).toByte(); p[o + 1] = (crc ushr 16).toByte(); p[o + 2] = (crc ushr 8).toByte(); p[o + 3] = crc.toByte()
        out.write(p)
    }

    fun writeTables() {
        // PAT
        section(0, byteArrayOf(
            0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0x00, 0x01, (0xE0 or (PID_PMT shr 8)).toByte(), (PID_PMT and 0xFF).toByte(),
        ))
        // PMT: program 1, PCR on video PID, one H.264 stream
        section(PID_PMT, byteArrayOf(
            0x02, 0xB0.toByte(), 0x12, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or (PID_VIDEO shr 8)).toByte(), (PID_VIDEO and 0xFF).toByte(), 0xF0.toByte(), 0x00,
            0x1B, (0xE0 or (PID_VIDEO shr 8)).toByte(), (PID_VIDEO and 0xFF).toByte(), 0xF0.toByte(), 0x00,
        ))
    }

    private fun ts90(us: Long) = us * 9 / 100

    private fun writeTimestamp(b: ByteArrayOutputStream, prefix: Int, t: Long) {
        b.write((prefix shl 4) or (((t shr 30) and 0x07).toInt() shl 1) or 1)
        b.write(((t shr 22) and 0xFF).toInt())
        b.write(((((t shr 15) and 0x7F).toInt()) shl 1) or 1)
        b.write(((t shr 7) and 0xFF).toInt())
        b.write((((t and 0x7F).toInt()) shl 1) or 1)
    }

    /** Writes one access unit (Annex-B NAL units). */
    fun writeVideo(annexB: ByteArray, ptsUs: Long, key: Boolean) {
        val pts = ts90(ptsUs) + 90_000 // small offset, keeps timestamps positive
        val pes = ByteArrayOutputStream()
        pes.write(byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5))
        writeTimestamp(pes, 0x2, pts)
        // access unit delimiter helps Apple's demuxer
        pes.write(byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte()))
        pes.write(annexB)
        val data = pes.toByteArray()

        var off = 0
        var first = true
        while (off < data.size) {
            val p = ByteArray(188)
            p[0] = 0x47
            p[1] = ((if (first) 0x40 else 0) or (PID_VIDEO shr 8)).toByte()
            p[2] = (PID_VIDEO and 0xFF).toByte()
            var headerLen = 4
            val remaining = data.size - off
            val needPcr = first
            val afMin = if (needPcr) 8 else 0
            var payloadSpace = 184 - afMin
            val stuffing = if (remaining < payloadSpace) payloadSpace - remaining else 0
            val hasAf = needPcr || stuffing > 0
            p[3] = ((if (hasAf) 0x30 else 0x10) or (cc[PID_VIDEO] and 0xF)).toByte(); cc[PID_VIDEO]++
            if (hasAf) {
                // adaptation field
                var afLen: Int
                if (needPcr) {
                    afLen = 7 + stuffing
                    p[4] = afLen.toByte()
                    p[5] = ((if (key) 0x40 else 0) or 0x10).toByte() // RAI + PCR flag
                    val pcr = pts - 9000 // PCR slightly before PTS
                    p[6] = (pcr shr 25).toByte()
                    p[7] = (pcr shr 17).toByte()
                    p[8] = (pcr shr 9).toByte()
                    p[9] = (pcr shr 1).toByte()
                    p[10] = (((pcr and 1).toInt() shl 7) or 0x7E).toByte()
                    p[11] = 0
                    for (i in 12 until 12 + stuffing) p[i] = 0xFF.toByte()
                    headerLen = 12 + stuffing
                } else {
                    // stuffing only (stuffing >= 1)
                    afLen = stuffing - 1
                    p[4] = afLen.toByte()
                    if (afLen > 0) {
                        p[5] = 0
                        for (i in 6 until 5 + afLen) p[i] = 0xFF.toByte()
                    }
                    headerLen = 5 + afLen
                }
            }
            payloadSpace = 188 - headerLen
            System.arraycopy(data, off, p, headerLen, payloadSpace)
            off += payloadSpace
            out.write(p)
            first = false
        }
    }
}

/**
 * Live HLS stream built from H.264 access units (e.g. from MediaCodec screen capture).
 * Exposes /live.m3u8 and /seg<N>.ts through a [MediaServer].
 */
class HlsLive(private val targetSegmentUs: Long = 900_000, private val keep: Int = 6) {
    private class Segment(val seq: Int, val data: ByteArray, val durationUs: Long)

    private val segments = ArrayDeque<Segment>()
    private var writer = TsWriter()
    private var segStartUs = -1L
    private var lastPtsUs = 0L
    private var seq = 0
    private var config: ByteArray? = null
    private val lock = Any()

    /** SPS + PPS in Annex-B (MediaCodec BUFFER_FLAG_CODEC_CONFIG output). */
    fun setConfig(spsPps: ByteArray) { config = spsPps }

    fun addFrame(annexB: ByteArray, ptsUs: Long, key: Boolean) = synchronized(lock) {
        if (segStartUs < 0) {
            if (!key) return
            startSegment(ptsUs)
        } else if (key && ptsUs - segStartUs >= targetSegmentUs) {
            finishSegment(ptsUs)
            startSegment(ptsUs)
        }
        val payload = if (key && config != null) config!! + annexB else annexB
        writer.writeVideo(payload, ptsUs, key)
        lastPtsUs = ptsUs
    }

    private fun startSegment(ptsUs: Long) {
        writer = TsWriter()
        writer.writeTables()
        segStartUs = ptsUs
    }

    private fun finishSegment(endUs: Long) {
        val dur = maxOf(1000L, endUs - segStartUs)
        segments.addLast(Segment(seq++, writer.take(), dur))
        while (segments.size > keep) segments.removeFirst()
    }

    val segmentCount: Int get() = synchronized(lock) { segments.size }

    fun playlist(): ByteArray? = synchronized(lock) {
        if (segments.size < 2) return null
        // Show only the newest few segments so the player starts close to live.
        val list = segments.toList().takeLast(4)
        val target = (list.maxOf { it.durationUs } + 999_999) / 1_000_000
        val sb = StringBuilder()
        sb.append("#EXTM3U\n#EXT-X-VERSION:3\n")
        sb.append("#EXT-X-TARGETDURATION:$target\n")
        sb.append("#EXT-X-MEDIA-SEQUENCE:${list.first().seq}\n")
        list.forEach { sb.append("#EXTINF:%.3f,\nseg%d.ts\n".format(java.util.Locale.US, it.durationUs / 1e6, it.seq)) }
        sb.toString().toByteArray()
    }

    fun segment(n: Int): ByteArray? = synchronized(lock) { segments.firstOrNull { it.seq == n }?.data }

    fun attach(server: MediaServer) {
        server.put("/live.m3u8", BytesSource("application/vnd.apple.mpegurl") { playlist() })
        server.putPrefix("/seg") { path ->
            val n = path.removePrefix("/seg").removeSuffix(".ts").toIntOrNull() ?: return@putPrefix null
            val data = segment(n) ?: return@putPrefix null
            BytesSource("video/mp2t") { data }
        }
    }
}
