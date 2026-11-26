package de.atvremote.protocol

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.random.Random

/** Our own long-term identity (one per phone). */
data class Identity(val pairingId: String, val seed: ByteArray) {
    val publicKey: ByteArray get() = Crypto.ed25519Public(seed)

    companion object {
        fun create() = Identity(UUID.randomUUID().toString().uppercase(), Crypto.randomBytes(32))
    }
}

/** What we learn about an Apple TV during pairing. */
data class AtvCredentials(val atvId: ByteArray, val atvLtpk: ByteArray)

class PairingException(msg: String) : Exception(msg)

/** HID button codes understood by tvOS over the Companion protocol. */
enum class HidCommand(val code: Int) {
    Up(1), Down(2), Left(3), Right(4), Menu(5), Select(6), Home(7),
    VolumeUp(8), VolumeDown(9), Siri(10), Screensaver(11), Sleep(12), Wake(13),
    PlayPause(14), ChannelUp(15), ChannelDown(16), Guide(17), PageUp(18), PageDown(19)
}

/**
 * Minimal Apple "Companion Link" client: pairing with on-screen PIN,
 * pair-verify, encrypted session and HID button presses.
 */
class CompanionClient(
    private val host: String,
    private val port: Int,
    private val identity: Identity,
    private val deviceName: String,
    private val log: (String) -> Unit = {},
) {
    private object Frame {
        const val PS_START = 3
        const val PS_NEXT = 4
        const val PV_START = 5
        const val PV_NEXT = 6
        const val E_OPACK = 8
    }

    private class RawFrame(val header: ByteArray, val payload: ByteArray) {
        val type get() = header[0].toInt() and 0xFF
    }

    private var socket: Socket? = null
    private var out: OutputStream? = null
    private val rawFrames = Channel<RawFrame>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<Map<String, Any?>>>()
    private val sendLock = Any()

    @Volatile private var outKey: ByteArray? = null
    @Volatile private var inKey: ByteArray? = null
    private var outCounter = 0L
    private var inCounter = 0L
    private var xid = Random.nextLong(1, 0x7FFF)

    @Volatile var isConnected = false
        private set
    var onDisconnected: ((Throwable?) -> Unit)? = null

    // pair-setup state
    private var srp: SrpClient? = null

    suspend fun connect() = withContext(Dispatchers.IO) {
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 6000)
        s.tcpNoDelay = true
        s.keepAlive = true
        socket = s
        out = s.getOutputStream()
        isConnected = true
        val input = DataInputStream(s.getInputStream())
        thread(name = "companion-reader", isDaemon = true) {
            var error: Throwable? = null
            try {
                while (true) {
                    val header = ByteArray(4)
                    input.readFully(header)
                    val len = ((header[1].toInt() and 0xFF) shl 16) or
                        ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
                    val payload = ByteArray(len)
                    input.readFully(payload)
                    handleRaw(RawFrame(header, payload))
                }
            } catch (t: Throwable) {
                error = t
            }
            isConnected = false
            rawFrames.close(error)
            pending.values.forEach { it.completeExceptionally(error ?: IOException("Verbindung getrennt")) }
            pending.clear()
            onDisconnected?.invoke(error)
        }
    }

    fun close() {
        isConnected = false
        try { socket?.close() } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- framing

    private fun handleRaw(f: RawFrame) {
        val key = inKey
        if (key == null) {
            rawFrames.trySend(f)
            return
        }
        val plain = if (f.payload.isNotEmpty()) {
            Crypto.chachaDecrypt(key, Crypto.counterNonce(inCounter++), f.payload, f.header)
        } else f.payload
        if (f.type != Frame.E_OPACK || plain.isEmpty()) return
        val msg = try { Opack.unpackMap(plain) } catch (e: Exception) { log("OPACK decode: $e"); return }
        val x = (msg["_x"] as? Number)?.toLong()
        val waiter = if (x != null) pending.remove(x) else null
        if (waiter != null) waiter.complete(msg) else if (msg["_t"] == 1L) log("<< event ${msg["_i"]}")
    }

    private fun sendFrame(type: Int, data: ByteArray) {
        synchronized(sendLock) {
            val key = outKey
            val len = if (key != null && data.isNotEmpty()) data.size + 16 else data.size
            val header = byteArrayOf(type.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte())
            val body = if (key != null && data.isNotEmpty())
                Crypto.chachaEncrypt(key, Crypto.counterNonce(outCounter++), data, header) else data
            val o = out ?: throw IOException("Nicht verbunden")
            o.write(header + body)
            o.flush()
        }
    }

    private suspend fun exchangeAuth(type: Int, payload: Map<String, Any?>): Map<Int, ByteArray> {
        withContext(Dispatchers.IO) { sendFrame(type, Opack.pack(payload)) }
        val resp = withTimeout(30_000) { rawFrames.receive() }
        val msg = Opack.unpackMap(resp.payload)
        val pd = msg["_pd"] as? ByteArray ?: throw PairingException("Keine Pairing-Daten erhalten")
        val tlv = Tlv8.decode(pd)
        tlv[Tlv8.ERROR]?.let { throw PairingException(Tlv8.errorText(it.firstOrNull()?.toInt() ?: 1)) }
        return tlv
    }

    // ---------------------------------------------------------------- pair-setup

    private var atvSalt: ByteArray? = null
    private var atvPub: ByteArray? = null

    /** Step 1: after this the Apple TV shows a 4-digit code on screen. */
    suspend fun startPairing() {
        val tlv = exchangeAuth(
            Frame.PS_START,
            mapOf(
                "_pd" to Tlv8.encode(listOf(Tlv8.METHOD to byteArrayOf(0), Tlv8.STATE to byteArrayOf(1))),
                "_pwTy" to 1,
            )
        )
        atvSalt = tlv[Tlv8.SALT] ?: throw PairingException("Apple TV hat keinen Salt gesendet")
        atvPub = tlv[Tlv8.PUBLIC_KEY] ?: throw PairingException("Apple TV hat keinen Schlüssel gesendet")
    }

    /** Step 2: finish pairing with the code shown on the TV. */
    suspend fun finishPairing(pin: String): AtvCredentials {
        val salt = atvSalt ?: throw PairingException("Pairing nicht gestartet")
        val client = SrpClient("Pair-Setup", pin, Crypto.randomBytes(32))
        client.process(atvPub!!, salt)
        srp = client

        val m4 = exchangeAuth(
            Frame.PS_NEXT,
            mapOf(
                "_pd" to Tlv8.encode(listOf(
                    Tlv8.STATE to byteArrayOf(3),
                    Tlv8.PUBLIC_KEY to client.publicKeyBytes(),
                    Tlv8.PROOF to client.proof,
                )),
                "_pwTy" to 1,
            )
        )
        val serverProof = m4[Tlv8.PROOF] ?: throw PairingException("Falscher Code")
        if (!client.verifyServerProof(serverProof)) throw PairingException("Apple TV Beweis ungültig")

        val k = client.sessionKey
        val deviceX = Crypto.hkdf(k, "Pair-Setup-Controller-Sign-Salt", "Pair-Setup-Controller-Sign-Info")
        val encKey = Crypto.hkdf(k, "Pair-Setup-Encrypt-Salt", "Pair-Setup-Encrypt-Info")
        val idBytes = identity.pairingId.toByteArray()
        val ltpk = identity.publicKey
        val signature = Crypto.ed25519Sign(identity.seed, deviceX + idBytes + ltpk)

        val info = Opack.pack(
            linkedMapOf(
                "altIRK" to Crypto.randomBytes(16),
                "accountID" to UUID.randomUUID().toString().uppercase(),
                "model" to "iPhone10,6",
                "wifiMAC" to Crypto.randomBytes(6),
                "name" to deviceName,
                "mac" to Crypto.randomBytes(6),
            )
        )
        val inner = Tlv8.encode(listOf(
            Tlv8.IDENTIFIER to idBytes,
            Tlv8.PUBLIC_KEY to ltpk,
            Tlv8.SIGNATURE to signature,
            Tlv8.NAME to info,
        ))
        val encrypted = Crypto.chachaEncrypt(encKey, "PS-Msg05".toByteArray(), inner)

        val m6 = exchangeAuth(
            Frame.PS_NEXT,
            mapOf(
                "_pd" to Tlv8.encode(listOf(Tlv8.STATE to byteArrayOf(5), Tlv8.ENCRYPTED_DATA to encrypted)),
                "_pwTy" to 1,
            )
        )
        val enc6 = m6[Tlv8.ENCRYPTED_DATA] ?: throw PairingException("Antwort ohne Daten")
        val dec = try {
            Tlv8.decode(Crypto.chachaDecrypt(encKey, "PS-Msg06".toByteArray(), enc6))
        } catch (e: Exception) {
            throw PairingException("Entschlüsselung fehlgeschlagen")
        }
        val atvId = dec[Tlv8.IDENTIFIER] ?: throw PairingException("Keine Apple TV ID")
        val atvLtpk = dec[Tlv8.PUBLIC_KEY] ?: throw PairingException("Kein Apple TV Schlüssel")
        return AtvCredentials(atvId, atvLtpk)
    }

    // ---------------------------------------------------------------- pair-verify + session

    suspend fun verify(creds: AtvCredentials) {
        val eph = Crypto.X25519KeyPair()
        val m2 = exchangeAuth(
            Frame.PV_START,
            mapOf(
                "_pd" to Tlv8.encode(listOf(Tlv8.STATE to byteArrayOf(1), Tlv8.PUBLIC_KEY to eph.publicKey)),
                "_auTy" to 4,
            )
        )
        val atvEph = m2[Tlv8.PUBLIC_KEY] ?: throw PairingException("Verify: kein Schlüssel")
        val enc = m2[Tlv8.ENCRYPTED_DATA] ?: throw PairingException("Verify: keine Daten")
        val shared = eph.agree(atvEph)
        val sessionKey = Crypto.hkdf(shared, "Pair-Verify-Encrypt-Salt", "Pair-Verify-Encrypt-Info")
        val inner = try {
            Tlv8.decode(Crypto.chachaDecrypt(sessionKey, "PV-Msg02".toByteArray(), enc))
        } catch (e: Exception) {
            throw PairingException("Kopplung ungültig – bitte neu koppeln")
        }
        val atvId = inner[Tlv8.IDENTIFIER]
        val atvSig = inner[Tlv8.SIGNATURE]
        if (atvId == null || atvSig == null || !atvId.contentEquals(creds.atvId) ||
            !Crypto.ed25519Verify(creds.atvLtpk, atvEph + atvId + eph.publicKey, atvSig)
        ) throw PairingException("Apple TV nicht verifiziert – bitte neu koppeln")

        val idBytes = identity.pairingId.toByteArray()
        val signature = Crypto.ed25519Sign(identity.seed, eph.publicKey + idBytes + atvEph)
        val m3 = Tlv8.encode(listOf(Tlv8.IDENTIFIER to idBytes, Tlv8.SIGNATURE to signature))
        val enc3 = Crypto.chachaEncrypt(sessionKey, "PV-Msg03".toByteArray(), m3)
        exchangeAuth(
            Frame.PV_NEXT,
            mapOf("_pd" to Tlv8.encode(listOf(Tlv8.STATE to byteArrayOf(3), Tlv8.ENCRYPTED_DATA to enc3)))
        )
        outCounter = 0; inCounter = 0
        outKey = Crypto.hkdf(shared, "", "ClientEncrypt-main")
        inKey = Crypto.hkdf(shared, "", "ServerEncrypt-main")
    }

    /** Sends the handshake messages tvOS expects before accepting remote input. */
    suspend fun startSession() {
        request("_systemInfo", linkedMapOf(
            "_bf" to 0,
            "_cf" to 512,
            "_clFl" to 128,
            "_i" to identity.pairingId.replace("-", "").take(12).lowercase(),
            "_idsID" to identity.pairingId,
            "_pubID" to fakeMac(),
            "_sf" to 256,
            "_sv" to "170.18",
            "model" to "iPhone10,6",
            "name" to deviceName,
        ))
        runCatching { request("_touchStart", linkedMapOf("_height" to 1000.0, "_tFl" to 0, "_width" to 1000.0)) }
        request("_sessionStart", linkedMapOf(
            "_srvT" to "com.apple.tvremoteservices",
            "_sid" to Random.nextLong(0, 0xFFFFFFFFL),
        ))
        runCatching { request("TVRCSessionStart", linkedMapOf("ProtocolVersionKey" to "1.2"), 3_000) }
    }

    private fun fakeMac(): String {
        val h = Crypto.sha512(identity.seed)
        return (0 until 6).joinToString(":") { "%02X".format(h[it].toInt() and if (it == 0) 0xFE else 0xFF) }
    }

    suspend fun request(identifier: String, content: Map<String, Any?>, timeoutMs: Long = 8_000): Map<String, Any?> {
        val id: Long
        synchronized(sendLock) { id = xid++ }
        val waiter = CompletableDeferred<Map<String, Any?>>()
        pending[id] = waiter
        val msg = linkedMapOf("_i" to identifier, "_t" to 2, "_c" to content, "_x" to id)
        withContext(Dispatchers.IO) { sendFrame(Frame.E_OPACK, Opack.pack(msg)) }
        return try {
            withTimeout(timeoutMs) { waiter.await() }
        } finally {
            pending.remove(id)
        }
    }

    /** Fire-and-forget request (used for button presses to keep latency low). */
    fun send(identifier: String, content: Map<String, Any?>) {
        val id: Long
        synchronized(sendLock) { id = xid++ }
        val msg = linkedMapOf("_i" to identifier, "_t" to 2, "_c" to content, "_x" to id)
        sendFrame(Frame.E_OPACK, Opack.pack(msg))
    }

    /** Opens a URL / deep link (e.g. youtube://…) in the matching app on the Apple TV. */
    suspend fun launchUrl(url: String) = request("_launchApp", linkedMapOf("_urlS" to url), 10_000)

    fun hid(cmd: HidCommand, down: Boolean) {
        send("_hidC", linkedMapOf("_hBtS" to if (down) 1 else 2, "_hidC" to cmd.code))
    }
}
