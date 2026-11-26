package de.atvremote.protocol

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.random.Random

class AirPlayAuthRequired(msg: String) : Exception(msg)

/** HAP "IP" session encryption: 1024-byte frames, 2-byte LE length as AAD, 8-byte counter nonce. */
private class HapCipher(private val outKey: ByteArray, private val inKey: ByteArray) {
    private var outCounter = 0L
    private var inCounter = 0L

    private fun nonce(c: Long): ByteArray {
        val n = ByteArray(12)
        for (i in 0 until 8) n[4 + i] = ((c ushr (8 * i)) and 0xFF).toByte()
        return n
    }

    fun encrypt(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var off = 0
        while (off < data.size) {
            val n = minOf(1024, data.size - off)
            val len = byteArrayOf((n and 0xFF).toByte(), (n shr 8).toByte())
            out.write(len)
            out.write(Crypto.chachaEncrypt(outKey, nonce(outCounter++), data.copyOfRange(off, off + n), len))
            off += n
        }
        return out.toByteArray()
    }

    /** Reads one encrypted frame from the stream and returns the plaintext. */
    fun readFrame(input: InputStream): ByteArray {
        val len = readFully(input, 2)
        val n = (len[0].toInt() and 0xFF) or ((len[1].toInt() and 0xFF) shl 8)
        val block = readFully(input, n + 16)
        return Crypto.chachaDecrypt(inKey, nonce(inCounter++), block, len)
    }
}

private fun readFully(input: InputStream, n: Int): ByteArray {
    val b = ByteArray(n)
    var off = 0
    while (off < n) {
        val r = input.read(b, off, n - off)
        if (r < 0) throw IOException("Verbindung getrennt")
        off += r
    }
    return b
}

/** A byte stream over a socket that is optionally HAP-encrypted. */
private class HapStream(private val socket: Socket) {
    private val rawIn = socket.getInputStream()
    private val rawOut: OutputStream = socket.getOutputStream()
    var cipher: HapCipher? = null
    private var buf = ByteArray(0)
    private var pos = 0

    fun write(data: ByteArray) {
        val c = cipher
        rawOut.write(if (c != null) c.encrypt(data) else data)
        rawOut.flush()
    }

    private fun fill() {
        val c = cipher
        val chunk = if (c != null) c.readFrame(rawIn) else {
            val tmp = ByteArray(8192)
            val r = rawIn.read(tmp)
            if (r < 0) throw IOException("Verbindung getrennt")
            tmp.copyOf(r)
        }
        buf = buf.copyOfRange(pos, buf.size) + chunk
        pos = 0
    }

    fun readLine(): String {
        val sb = StringBuilder()
        while (true) {
            if (pos >= buf.size) fill()
            val ch = buf[pos++].toInt() and 0xFF
            if (ch == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(ch.toChar())
        }
    }

    fun read(n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            if (pos >= buf.size) fill()
            val k = minOf(n - off, buf.size - pos)
            System.arraycopy(buf, pos, out, off, k)
            pos += k; off += k
        }
        return out
    }
}

class HttpMessage(val startLine: String, val headers: Map<String, String>, val body: ByteArray) {
    val code: Int get() = startLine.split(" ").getOrNull(1)?.toIntOrNull() ?: 0
    fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, true) }?.value

    @Suppress("UNCHECKED_CAST")
    fun plist(): Map<String, Any?> = try {
        if (body.isEmpty()) emptyMap() else (BPlist.decode(body) as? Map<String, Any?>) ?: emptyMap()
    } catch (_: Exception) { emptyMap() }
}

private fun readMessage(s: HapStream): HttpMessage {
    val start = s.readLine()
    val headers = LinkedHashMap<String, String>()
    while (true) {
        val l = s.readLine()
        if (l.isEmpty()) break
        val i = l.indexOf(':')
        if (i > 0) headers[l.substring(0, i).trim()] = l.substring(i + 1).trim()
    }
    val len = headers.entries.firstOrNull { it.key.equals("Content-Length", true) }?.value?.toIntOrNull() ?: 0
    return HttpMessage(start, headers, if (len > 0) s.read(len) else ByteArray(0))
}

data class PlaybackInfo(val duration: Double?, val position: Double?, val rate: Double?, val error: String?)

/**
 * AirPlay 2 sender for "play URL" (video/stream) on Apple TV.
 * Mirrors the flow of pyatv: pair (transient or HAP) -> RTSP SETUP -> event channel ->
 * RECORD -> POST /play -> poll /playback-info.
 */
class AirPlayClient(
    private val host: String,
    private val port: Int,
    private val identity: Identity,
    private val deviceName: String,
    private val log: (String) -> Unit = {},
) {
    private lateinit var socket: Socket
    private lateinit var stream: HapStream
    private val lock = Any()
    private var cseq = 0
    private val sessionId = Random.nextLong(0, 0xFFFFFFFFL)
    private val dacpId = "%016X".format(Random.nextLong())
    private val activeRemote = Random.nextLong(0, 0xFFFFFFFFL).toString()
    private val appleSessionId = UUID.randomUUID().toString().lowercase()
    private var shared: ByteArray? = null
    private var timing: DatagramSocket? = null
    private var events: Socket? = null
    @Volatile private var closed = false

    val localAddress: String get() = socket.localAddress.hostAddress

    fun connect() {
        socket = Socket()
        socket.connect(InetSocketAddress(host, port), 6000)
        socket.tcpNoDelay = true
        socket.soTimeout = 15000
        stream = HapStream(socket)
    }

    fun close() {
        closed = true
        runCatching { socket.close() }
        runCatching { events?.close() }
        runCatching { timing?.close() }
    }

    private fun send(
        method: String, uri: String, protocol: String, headers: Map<String, Any>, body: ByteArray? = null,
    ): HttpMessage = synchronized(lock) {
        val sb = StringBuilder("$method $uri $protocol\r\n")
        if (headers.keys.none { it.equals("User-Agent", true) }) sb.append("User-Agent: AirPlay/550.10\r\n")
        headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        if (body != null && body.isNotEmpty()) sb.append("Content-Length: ${body.size}\r\n")
        sb.append("\r\n")
        val bytes = sb.toString().toByteArray() + (body ?: ByteArray(0))
        stream.write(bytes)
        readMessage(stream)
    }

    private fun rtsp(method: String, uri: String? = null, headers: Map<String, Any> = emptyMap(), body: ByteArray? = null): HttpMessage {
        val h = LinkedHashMap<String, Any>()
        h["CSeq"] = cseq++
        h["DACP-ID"] = dacpId
        h["Active-Remote"] = activeRemote
        h["Client-Instance"] = dacpId
        h.putAll(headers)
        return send(method, uri ?: "rtsp://$localAddress/$sessionId", "RTSP/1.0", h, body)
    }

    private fun pairPost(path: String, hkp: Int, body: ByteArray?): HttpMessage =
        send("POST", path, "HTTP/1.1", linkedMapOf(
            "User-Agent" to "AirPlay/320.20",
            "Connection" to "keep-alive",
            "X-Apple-HKP" to hkp,
            "Content-Type" to "application/octet-stream",
        ), body)

    private fun tlvOrThrow(m: HttpMessage): Map<Int, ByteArray> {
        if (m.code == 470 || m.code == 403 || m.code == 401) throw AirPlayAuthRequired("Kopplung erforderlich (${m.code})")
        if (m.code !in 200..299) throw IOException("AirPlay Fehler ${m.code}")
        val tlv = Tlv8.decode(m.body)
        tlv[Tlv8.ERROR]?.let { throw AirPlayAuthRequired(Tlv8.errorText(it.firstOrNull()?.toInt() ?: 1)) }
        return tlv
    }

    private fun enableControlEncryption(secret: ByteArray) {
        shared = secret
        stream.cipher = HapCipher(
            Crypto.hkdf(secret, "Control-Salt", "Control-Write-Encryption-Key"),
            Crypto.hkdf(secret, "Control-Salt", "Control-Read-Encryption-Key"),
        )
    }

    // ---------------------------------------------------------------- authentication

    /** Pairing without PIN – works when AirPlay access is "Everyone on the same network". */
    fun authTransient() {
        pairPost("/pair-pin-start", 4, null)
        val m2 = tlvOrThrow(pairPost("/pair-setup", 4, Tlv8.encode(listOf(
            Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1), 0x13 to byteArrayOf(0x10),
        ))))
        val srp = SrpClient("Pair-Setup", "3939", Crypto.randomBytes(32))
        srp.process(m2[Tlv8.PUBLIC_KEY] ?: throw IOException("kein Schlüssel"), m2[Tlv8.SALT] ?: throw IOException("kein Salt"))
        val m4 = tlvOrThrow(pairPost("/pair-setup", 4, Tlv8.encode(listOf(
            Tlv8.STATE to byteArrayOf(3), Tlv8.PUBLIC_KEY to srp.publicKeyBytes(), Tlv8.PROOF to srp.proof,
        ))))
        val proof = m4[Tlv8.PROOF] ?: throw AirPlayAuthRequired("Kopplung abgelehnt")
        if (!srp.verifyServerProof(proof)) throw AirPlayAuthRequired("Kopplung abgelehnt")
        enableControlEncryption(srp.sessionKey)
    }

    private var pinSalt: ByteArray? = null
    private var pinPub: ByteArray? = null

    /** Starts PIN pairing; the Apple TV shows a code. */
    fun pinPairingStart() {
        pairPost("/pair-pin-start", 3, null)
        val m2 = tlvOrThrow(pairPost("/pair-setup", 3, Tlv8.encode(listOf(
            Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1),
        ))))
        pinSalt = m2[Tlv8.SALT]; pinPub = m2[Tlv8.PUBLIC_KEY]
        if (pinSalt == null || pinPub == null) throw IOException("Ungültige Antwort")
    }

    fun pinPairingFinish(pin: String): AtvCredentials {
        val srp = SrpClient("Pair-Setup", pin, Crypto.randomBytes(32))
        srp.process(pinPub!!, pinSalt!!)
        val m4 = tlvOrThrow(pairPost("/pair-setup", 3, Tlv8.encode(listOf(
            Tlv8.STATE to byteArrayOf(3), Tlv8.PUBLIC_KEY to srp.publicKeyBytes(), Tlv8.PROOF to srp.proof,
        ))))
        if (m4[Tlv8.PROOF]?.let { srp.verifyServerProof(it) } != true) throw PairingException("Falscher Code")
        val k = srp.sessionKey
        val deviceX = Crypto.hkdf(k, "Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info")
        val encKey = Crypto.hkdf(k, "Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info")
        val idBytes = identity.pairingId.toByteArray()
        val sig = Crypto.ed25519Sign(identity.seed, deviceX + idBytes + identity.publicKey)
        val inner = Tlv8.encode(listOf(
            Tlv8.IDENTIFIER to idBytes, Tlv8.PUBLIC_KEY to identity.publicKey, Tlv8.SIGNATURE to sig,
            Tlv8.NAME to Opack.pack(mapOf("name" to deviceName)),
        ))
        val m6 = tlvOrThrow(pairPost("/pair-setup", 3, Tlv8.encode(listOf(
            Tlv8.STATE to byteArrayOf(5),
            Tlv8.ENCRYPTED_DATA to Crypto.chachaEncrypt(encKey, "PS-Msg05".toByteArray(), inner),
        ))))
        val dec = Tlv8.decode(Crypto.chachaDecrypt(encKey, "PS-Msg06".toByteArray(), m6[Tlv8.ENCRYPTED_DATA]!!))
        return AtvCredentials(dec[Tlv8.IDENTIFIER]!!, dec[Tlv8.PUBLIC_KEY]!!)
    }

    /** Pair-verify with stored credentials, then enables encryption. */
    fun authVerify(creds: AtvCredentials) {
        val eph = Crypto.X25519KeyPair()
        val m2 = tlvOrThrow(pairPost("/pair-verify", 3, Tlv8.encode(listOf(
            Tlv8.STATE to byteArrayOf(1), Tlv8.PUBLIC_KEY to eph.publicKey,
        ))))
        val atvEph = m2[Tlv8.PUBLIC_KEY] ?: throw AirPlayAuthRequired("Verify fehlgeschlagen")
        val secret = eph.agree(atvEph)
        val key = Crypto.hkdf(secret, "Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val inner = try {
            Tlv8.decode(Crypto.chachaDecrypt(key, "PV-Msg02".toByteArray(), m2[Tlv8.ENCRYPTED_DATA]!!))
        } catch (e: Exception) { throw AirPlayAuthRequired("Verify fehlgeschlagen") }
        val atvId = inner[Tlv8.IDENTIFIER]; val atvSig = inner[Tlv8.SIGNATURE]
        if (atvId == null || atvSig == null || !atvId.contentEquals(creds.atvId) ||
            !Crypto.ed25519Verify(creds.atvLtpk, atvEph + atvId + eph.publicKey, atvSig)
        ) throw AirPlayAuthRequired("Apple TV nicht verifiziert")
        val idBytes = identity.pairingId.toByteArray()
        val sig = Crypto.ed25519Sign(identity.seed, eph.publicKey + idBytes + atvEph)
        tlvOrThrow(pairPost("/pair-verify", 3, Tlv8.encode(listOf(
            Tlv8.STATE to byteArrayOf(3),
            Tlv8.ENCRYPTED_DATA to Crypto.chachaEncrypt(key, "PV-Msg03".toByteArray(),
                Tlv8.encode(listOf(Tlv8.IDENTIFIER to idBytes, Tlv8.SIGNATURE to sig))),
        ))))
        enableControlEncryption(secret)
    }

    // ---------------------------------------------------------------- playback

    private fun startTimingServer(): Int {
        val ds = DatagramSocket(0)
        timing = ds
        thread(name = "airplay-timing", isDaemon = true) {
            val buf = ByteArray(128)
            while (!closed) {
                try {
                    val p = DatagramPacket(buf, buf.size)
                    ds.receive(p)
                    if (p.length < 32) continue
                    val req = p.data
                    val now = ntpNow()
                    val resp = ByteArray(32)
                    resp[0] = req[0]
                    resp[1] = (0x53 or 0x80).toByte()
                    resp[3] = 7
                    System.arraycopy(req, 24, resp, 8, 8) // reference = their send time
                    putLong(resp, 16, now)
                    putLong(resp, 24, now)
                    ds.send(DatagramPacket(resp, 32, p.socketAddress))
                } catch (_: Exception) {
                    if (closed) break
                }
            }
        }
        return ds.localPort
    }

    private fun ntpNow(): Long {
        val us = System.currentTimeMillis() * 1000 + (System.nanoTime() / 1000) % 1000
        val sec = us / 1_000_000
        val frac = ((us % 1_000_000) shl 32) / 1_000_000
        return ((sec + 0x83AA7E80L) shl 32) or frac
    }

    private fun putLong(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) b[off + i] = ((v ushr (8 * (7 - i))) and 0xFF).toByte()
    }

    private fun openEventChannel(port: Int) {
        val secret = shared ?: return
        var sock: Socket? = null
        for (attempt in 0 until 5) {
            try {
                sock = Socket().apply { connect(InetSocketAddress(host, port), 4000) }
                break
            } catch (e: IOException) {
                Thread.sleep(800)
            }
        }
        val s = sock ?: throw IOException("Event-Kanal nicht erreichbar")
        events = s
        val hs = HapStream(s)
        hs.cipher = HapCipher(
            Crypto.hkdf(secret, "Events-Salt", "Events-Read-Encryption-Key"),
            Crypto.hkdf(secret, "Events-Salt", "Events-Write-Encryption-Key"),
        )
        thread(name = "airplay-events", isDaemon = true) {
            try {
                while (!closed) {
                    val req = readMessage(hs)
                    val cs = req.header("CSeq")
                    val server = req.header("Server")
                    val sb = StringBuilder("RTSP/1.0 200 OK\r\nContent-Length: 0\r\nAudio-Latency: 0\r\n")
                    if (server != null) sb.append("Server: $server\r\n")
                    if (cs != null) sb.append("CSeq: $cs\r\n")
                    sb.append("\r\n")
                    hs.write(sb.toString().toByteArray())
                }
            } catch (_: Exception) {}
        }
    }

    /**
     * Starts playback of [url] on the Apple TV. Returns once the Apple TV accepted the request;
     * keep this client open while the media should play.
     */
    fun play(url: String, startPosition: Double = 0.0) {
        val timingPort = startTimingServer()
        val setup = rtsp("SETUP", headers = mapOf("Content-Type" to "application/x-apple-binary-plist"),
            body = BPlist.encode(linkedMapOf(
                "deviceID" to "AA:BB:CC:DD:EE:FF",
                "sessionUUID" to UUID.randomUUID().toString().uppercase(),
                "timingPort" to timingPort,
                "timingProtocol" to "NTP",
                "isMultiSelectAirPlay" to true,
                "groupContainsGroupLeader" to false,
                "macAddress" to "AA:BB:CC:DD:EE:FF",
                "model" to "iPhone14,3",
                "name" to deviceName,
                "osBuildVersion" to "20F66",
                "osName" to "iPhone OS",
                "osVersion" to "16.5",
                "senderSupportsRelay" to false,
                "sourceVersion" to "690.7.1",
                "statsCollectionEnabled" to false,
            )))
        if (setup.code == 470 || setup.code == 403) throw AirPlayAuthRequired("Kopplung erforderlich")
        if (setup.code !in 200..299) throw IOException("SETUP fehlgeschlagen (${setup.code})")
        val eventPort = (setup.plist()["eventPort"] as? Number)?.toInt() ?: 0
        if (eventPort > 0) openEventChannel(eventPort)

        thread(name = "airplay-feedback", isDaemon = true) {
            while (!closed) {
                try { rtsp("POST", "/feedback") } catch (_: Exception) { if (closed) break }
                Thread.sleep(2000)
            }
        }
        rtsp("RECORD")

        val body = BPlist.encode(linkedMapOf(
            "Content-Location" to url,
            "Start-Position-Seconds" to startPosition,
            "uuid" to UUID.randomUUID().toString(),
            "streamType" to 1,
            "mediaType" to "file",
            "mightSupportStorePastisKeyRequests" to true,
            "playbackRestrictions" to 0,
            "secureConnectionMs" to 22,
            "volume" to 1.0,
            "infoMs" to 122,
            "connectMs" to 18,
            "authMs" to 0,
            "bonjourMs" to 0,
            "referenceRestrictions" to 3,
            "SenderMACAddress" to "AA:BB:CC:DD:EE:FF",
            "model" to "iPhone14,3",
            "postAuthMs" to 0,
            "clientBundleID" to "de.atvremote.app",
            "clientProcName" to "de.atvremote.app",
            "osBuildVersion" to "20G1116",
            "rate" to 1.0,
        ))
        var tries = 0
        while (true) {
            val r = send("POST", "/play", "HTTP/1.1", playHeaders(), body)
            if (r.code in 200..299) return
            if (r.code == 500 && ++tries < 3) { Thread.sleep(1000); continue }
            if (r.code == 470 || r.code == 403) throw AirPlayAuthRequired("Kopplung erforderlich")
            throw IOException("Apple TV lehnt Wiedergabe ab (${r.code})")
        }
    }

    private fun playHeaders() = linkedMapOf<String, Any>(
        "User-Agent" to "AirPlay/550.10",
        "Content-Type" to "application/x-apple-binary-plist",
        "X-Apple-ProtocolVersion" to "1",
        "X-Apple-Session-ID" to appleSessionId,
        "X-Apple-Stream-ID" to "1",
    )

    fun playbackInfo(): PlaybackInfo {
        val r = send("GET", "/playback-info", "HTTP/1.1", linkedMapOf("User-Agent" to "AirPlay/550.10", "X-Apple-Session-ID" to appleSessionId))
        val p = r.plist()
        @Suppress("UNCHECKED_CAST")
        val err = (p["error"] as? Map<String, Any?>)?.let { "${it["domain"]} ${it["code"]}" }
        return PlaybackInfo(
            (p["duration"] as? Number)?.toDouble(),
            (p["position"] as? Number)?.toDouble(),
            (p["rate"] as? Number)?.toDouble(),
            err,
        )
    }

    /** 0 = pause, 1 = play (AirPlay video API). */
    fun setRate(rate: Double) {
        send("POST", "/rate?value=$rate", "HTTP/1.1", playHeaders().apply { remove("Content-Type") })
    }

    fun seek(seconds: Double) {
        send("POST", "/scrub?position=$seconds", "HTTP/1.1", playHeaders().apply { remove("Content-Type") })
    }
}
