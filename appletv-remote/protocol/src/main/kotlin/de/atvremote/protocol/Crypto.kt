package de.atvremote.protocol

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA512Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/** HAP TLV8 encoding. */
object Tlv8 {
    const val METHOD = 0x00
    const val IDENTIFIER = 0x01
    const val SALT = 0x02
    const val PUBLIC_KEY = 0x03
    const val PROOF = 0x04
    const val ENCRYPTED_DATA = 0x05
    const val STATE = 0x06
    const val ERROR = 0x07
    const val BACK_OFF = 0x08
    const val SIGNATURE = 0x0A
    const val NAME = 0x11

    fun encode(items: List<Pair<Int, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        for ((type, value) in items) {
            if (value.isEmpty()) {
                out.write(type); out.write(0); continue
            }
            var off = 0
            while (off < value.size) {
                val n = minOf(255, value.size - off)
                out.write(type); out.write(n); out.write(value, off, n)
                off += n
            }
        }
        return out.toByteArray()
    }

    fun decode(data: ByteArray): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        var p = 0
        var last = -1
        while (p + 2 <= data.size) {
            val type = data[p].toInt() and 0xFF
            val len = data[p + 1].toInt() and 0xFF
            val chunk = data.copyOfRange(p + 2, minOf(data.size, p + 2 + len))
            p += 2 + len
            result[type] = if (type == last && result.containsKey(type)) result[type]!! + chunk else chunk
            last = type
        }
        return result
    }

    fun errorText(code: Int): String = when (code) {
        1 -> "Unbekannter Fehler"
        2 -> "Falscher Code"
        3 -> "Zu viele Versuche – bitte kurz warten"
        4 -> "Max. Anzahl gekoppelter Geräte erreicht"
        5 -> "Zu viele Versuche"
        6 -> "Apple TV ist beschäftigt"
        else -> "Fehler $code"
    }
}

object Crypto {
    val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun hkdf(ikm: ByteArray, salt: String, info: String, length: Int = 32): ByteArray {
        val gen = HKDFBytesGenerator(SHA512Digest())
        gen.init(HKDFParameters(ikm, salt.toByteArray(), info.toByteArray()))
        return ByteArray(length).also { gen.generateBytes(it, 0, length) }
    }

    /** Pads short (string) nonces with leading zeros to 12 bytes, like HAP does. */
    fun padNonce(nonce: ByteArray): ByteArray =
        if (nonce.size >= 12) nonce else ByteArray(12 - nonce.size) + nonce

    fun counterNonce(counter: Long): ByteArray {
        val n = ByteArray(12)
        for (i in 0 until 8) n[i] = ((counter ushr (8 * i)) and 0xFF).toByte()
        return n
    }

    fun chachaEncrypt(key: ByteArray, nonce: ByteArray, plain: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = ChaCha20Poly1305()
        c.init(true, AEADParameters(KeyParameter(key), 128, padNonce(nonce), aad))
        val out = ByteArray(c.getOutputSize(plain.size))
        val n = c.processBytes(plain, 0, plain.size, out, 0)
        c.doFinal(out, n)
        return out
    }

    fun chachaDecrypt(key: ByteArray, nonce: ByteArray, cipher: ByteArray, aad: ByteArray? = null): ByteArray {
        val c = ChaCha20Poly1305()
        c.init(false, AEADParameters(KeyParameter(key), 128, padNonce(nonce), aad))
        val out = ByteArray(c.getOutputSize(cipher.size))
        val n = c.processBytes(cipher, 0, cipher.size, out, 0)
        c.doFinal(out, n)
        return out
    }

    fun ed25519Public(seed: ByteArray): ByteArray =
        Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    fun ed25519Sign(seed: ByteArray, msg: ByteArray): ByteArray {
        val s = Ed25519Signer()
        s.init(true, Ed25519PrivateKeyParameters(seed, 0))
        s.update(msg, 0, msg.size)
        return s.generateSignature()
    }

    fun ed25519Verify(pub: ByteArray, msg: ByteArray, sig: ByteArray): Boolean {
        val s = Ed25519Signer()
        s.init(false, Ed25519PublicKeyParameters(pub, 0))
        s.update(msg, 0, msg.size)
        return s.verifySignature(sig)
    }

    class X25519KeyPair {
        private val priv = X25519PrivateKeyParameters(random)
        val publicKey: ByteArray = priv.generatePublicKey().encoded
        fun agree(otherPub: ByteArray): ByteArray {
            val a = X25519Agreement()
            a.init(priv)
            return ByteArray(a.agreementSize).also { a.calculateAgreement(X25519PublicKeyParameters(otherPub, 0), it, 0) }
        }
    }
}

/**
 * SRP-6a client (RFC 5054 3072-bit group, SHA-512) as used by HAP pair-setup.
 * Mirrors the behaviour of the `srptools` library used by pyatv.
 */
class SrpClient(private val username: String, private val password: String, privateKey: ByteArray) {

    companion object {
        val N = BigInteger(
            "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AAAC42DAD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7ABF5AE8CDB0933D71E8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200CBBE117577A615D6C770988C0BAD946E208E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
            16
        )
        val g: BigInteger = BigInteger.valueOf(5)
        private val N_LEN = (N.bitLength() + 7) / 8

        fun toBytes(v: BigInteger): ByteArray {
            val b = v.toByteArray()
            return if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b
        }

        fun pad(v: BigInteger): ByteArray {
            val b = toBytes(v)
            return if (b.size >= N_LEN) b else ByteArray(N_LEN - b.size) + b
        }

        fun num(b: ByteArray) = BigInteger(1, b)
    }

    private val a = num(privateKey)
    val publicA: BigInteger = g.modPow(a, N)

    lateinit var sessionKey: ByteArray
        private set
    lateinit var proof: ByteArray
        private set
    private lateinit var expectedServerProof: ByteArray

    fun process(serverPublic: ByteArray, salt: ByteArray) {
        val B = num(serverPublic)
        require(B.mod(N) != BigInteger.ZERO) { "Ungültiger Server-Schlüssel" }
        val k = num(Crypto.sha512(toBytes(N), pad(g)))
        val u = num(Crypto.sha512(pad(publicA), pad(B)))
        val x = num(Crypto.sha512(salt, Crypto.sha512("$username:$password".toByteArray())))
        val base = B.subtract(k.multiply(g.modPow(x, N))).mod(N)
        val S = base.modPow(a.add(u.multiply(x)), N)
        sessionKey = Crypto.sha512(toBytes(S))

        val hN = Crypto.sha512(toBytes(N))
        val hg = Crypto.sha512(toBytes(g))
        val hxor = ByteArray(hN.size) { (hN[it].toInt() xor hg[it].toInt()).toByte() }
        proof = Crypto.sha512(
            hxor, Crypto.sha512(username.toByteArray()), salt,
            toBytes(publicA), toBytes(B), sessionKey
        )
        expectedServerProof = Crypto.sha512(toBytes(publicA), proof, sessionKey)
    }

    fun publicKeyBytes(): ByteArray = toBytes(publicA)

    fun verifyServerProof(serverProof: ByteArray) = serverProof.contentEquals(expectedServerProof)
}
