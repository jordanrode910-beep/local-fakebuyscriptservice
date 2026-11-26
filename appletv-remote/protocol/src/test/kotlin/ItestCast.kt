import de.atvremote.protocol.*
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

// Usage: ItestCastKt <airplayPort> <test.h264 (annexB with AUD)> <test.mp4> [pin]
fun main(args: Array<String>) {
    val port = args[0].toInt()
    val h264 = File(args[1]).readBytes()
    val mp4 = File(args[2])
    val requirePin = args.getOrNull(3) == "pin"
    val identity = Identity.create()

    // ---- build a live HLS stream from the raw H.264 access units
    val hls = HlsLive(targetSegmentUs = 900_000)
    val aus = splitAccessUnits(h264)
    aus.forEachIndexed { i, au ->
        val key = nalTypes(au).contains(5)
        hls.addFrame(au, i * 33_333L, key)
    }
    println("HLS segments=${hls.segmentCount} AUs=${aus.size}")
    val dump = File(System.getProperty("java.io.tmpdir"), "hls-dump").apply { mkdirs() }
    File(dump, "live.m3u8").writeBytes(hls.playlist()!!)
    for (n in 0 until 20) hls.segment(n)?.let { File(dump, "seg$n.ts").writeBytes(it) }

    val server = MediaServer { }
    server.start()
    hls.attach(server)
    server.put("/video.mp4", object : MediaSource {
        override val mimeType = "video/mp4"
        override val length = mp4.length()
        override fun open(offset: Long): InputStream {
            val raf = RandomAccessFile(mp4, "r"); raf.seek(offset)
            return java.nio.channels.Channels.newInputStream(raf.channel)
        }
    })

    fun session(): AirPlayClient = AirPlayClient("127.0.0.1", port, identity, "Test Handy") { println(it) }.also { it.connect() }

    val c: AirPlayClient
    if (!requirePin) {
        c = session(); c.authTransient(); println("TRANSIENT OK")
        c.play("http://127.0.0.1:${server.port}/live.m3u8")
    } else {
        val t = session()
        try { t.authTransient(); error("should require pin") } catch (e: AirPlayAuthRequired) { println("NEEDS PIN: ${e.message}") }
        t.close()
        val p = session(); p.pinPairingStart(); val creds = p.pinPairingFinish("1111"); p.close()
        println("PIN PAIR OK")
        c = session(); c.authVerify(creds); println("VERIFY OK")
        c.play("http://127.0.0.1:${server.port}/video.mp4")
    }
    println("PLAY OK")
    println("INFO ${c.playbackInfo()}")
    c.setRate(0.0)
    Thread.sleep(6000)
    c.close(); server.stop()
    println("ALL OK")
}

fun splitAccessUnits(d: ByteArray): List<ByteArray> {
    // split on AUD NAL (00 00 00 01 09) and drop the AUD itself
    val starts = ArrayList<Int>()
    var i = 0
    while (i + 4 < d.size) {
        if (d[i] == 0.toByte() && d[i + 1] == 0.toByte() && d[i + 2] == 0.toByte() && d[i + 3] == 1.toByte() && (d[i + 4].toInt() and 0x1F) == 9) starts.add(i)
        i++
    }
    return starts.mapIndexed { k, s ->
        val e = if (k + 1 < starts.size) starts[k + 1] else d.size
        d.copyOfRange(s + 6, e)
    }
}

fun nalTypes(au: ByteArray): Set<Int> {
    val t = HashSet<Int>()
    var i = 0
    while (i + 3 < au.size) {
        if (au[i] == 0.toByte() && au[i + 1] == 0.toByte() && au[i + 2] == 1.toByte()) { t.add(au[i + 3].toInt() and 0x1F); i += 3 } else i++
    }
    return t
}
