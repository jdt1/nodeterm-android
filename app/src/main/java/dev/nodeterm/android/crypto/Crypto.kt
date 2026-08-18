package dev.nodeterm.android.crypto

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * NaCl primitives matching the desktop's `src/main/remote/e2ee.ts` (tweetnacl):
 * crypto_box (Curve25519 + XSalsa20-Poly1305), wire format `nonce(24) ‖ ciphertext ‖ mac(16)`.
 */
object Crypto {
    private val ls = LazySodiumAndroid(SodiumAndroid())

    const val BOX_PUBLIC_KEY_LEN = 32
    const val BOX_SECRET_KEY_LEN = 32
    const val BOX_NONCE_LEN = 24
    const val BOX_MAC_LEN = 16
    const val SESSION_NONCE_LEN = 16

    data class KeyPair(val publicKey: ByteArray, val secretKey: ByteArray)

    fun genBoxKeyPair(): KeyPair {
        val pk = ByteArray(BOX_PUBLIC_KEY_LEN)
        val sk = ByteArray(BOX_SECRET_KEY_LEN)
        check(ls.cryptoBoxKeypair(pk, sk)) { "cryptoBoxKeypair failed" }
        return KeyPair(pk, sk)
    }

    fun randomBytes(n: Int): ByteArray = ls.randomBytesBuf(n)

    /** ECDH precompute — the STABLE per-device-pair key. Never encrypts traffic directly. */
    fun sharedKey(theirPublic: ByteArray, ourSecret: ByteArray): ByteArray {
        require(theirPublic.size == BOX_PUBLIC_KEY_LEN) { "bad public key length ${theirPublic.size}" }
        val k = ByteArray(32)
        check(ls.cryptoBoxBeforeNm(k, theirPublic, ourSecret)) { "cryptoBoxBeforeNm failed" }
        return k
    }

    /**
     * Per-session traffic key = HKDF-SHA256(ikm = baseShared, salt = hostNonce ‖ clientNonce,
     * info = "nodeterm-relay-session-v2", len = 32). Salt order is host-first in both roles.
     */
    fun deriveSessionKey(baseShared: ByteArray, hostNonce: ByteArray, clientNonce: ByteArray): ByteArray {
        val salt = hostNonce + clientNonce
        return hkdfSha256(baseShared, salt, "nodeterm-relay-session-v2".toByteArray(), 32)
    }

    /** Encrypt with a precomputed shared key. Returns `nonce ‖ ciphertext‖mac`. */
    fun encrypt(plain: ByteArray, shared: ByteArray): ByteArray {
        val nonce = randomBytes(BOX_NONCE_LEN)
        val cipher = ByteArray(plain.size + BOX_MAC_LEN)
        check(ls.cryptoBoxEasyAfterNm(cipher, plain, plain.size.toLong(), nonce, shared)) {
            "cryptoBoxEasyAfterNm failed"
        }
        return nonce + cipher
    }

    /** Decrypt a `nonce ‖ ciphertext ‖ mac` box; null on malformed input or MAC failure. */
    fun decrypt(box: ByteArray, shared: ByteArray): ByteArray? {
        if (box.size < BOX_NONCE_LEN + BOX_MAC_LEN) return null
        val nonce = box.copyOfRange(0, BOX_NONCE_LEN)
        val cipher = box.copyOfRange(BOX_NONCE_LEN, box.size)
        val plain = ByteArray(cipher.size - BOX_MAC_LEN)
        return if (ls.cryptoBoxOpenEasyAfterNm(plain, cipher, cipher.size.toLong(), nonce, shared)) plain else null
    }

    /** 6-digit Short Authentication String from the BASE shared key: SHA-512, fold first 4 bytes BE. */
    fun sasFromSharedKey(shared: ByteArray): String {
        val h = MessageDigest.getInstance("SHA-512").digest(shared)
        val n = ((h[0].toLong() and 0xFF) shl 24) or
            ((h[1].toLong() and 0xFF) shl 16) or
            ((h[2].toLong() and 0xFF) shl 8) or
            (h[3].toLong() and 0xFF)
        val code = (n % 1_000_000).toString().padStart(6, '0')
        return "${code.substring(0, 3)} ${code.substring(3)}"
    }

    /** RFC 5869 HKDF-SHA256 (extract + expand). */
    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        while (pos < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, take)
            pos += take
            counter++
        }
        return out
    }

    /** Generate an Ed25519 keypair and format the public half as an OpenSSH `ssh-ed25519` line. */
    fun genSshEd25519(comment: String): Pair<String, ByteArray> {
        val pk = ByteArray(32)
        val sk = ByteArray(64)
        check(ls.cryptoSignKeypair(pk, sk)) { "cryptoSignKeypair failed" }
        val alg = "ssh-ed25519".toByteArray(Charsets.US_ASCII)
        val blob = ByteArray(4 + alg.size + 4 + pk.size)
        var o = 0
        fun putU32(v: Int) { blob[o] = (v ushr 24).toByte(); blob[o+1] = (v ushr 16).toByte(); blob[o+2] = (v ushr 8).toByte(); blob[o+3] = v.toByte(); o += 4 }
        putU32(alg.size); System.arraycopy(alg, 0, blob, o, alg.size); o += alg.size
        putU32(pk.size); System.arraycopy(pk, 0, blob, o, pk.size); o += pk.size
        val line = "ssh-ed25519 " + android.util.Base64.encodeToString(blob, android.util.Base64.NO_WRAP) + " " + comment
        return Pair(line, sk)
    }
}

fun ByteArray.toB64(): String = android.util.Base64.encodeToString(this, android.util.Base64.NO_WRAP)
fun String.fromB64(): ByteArray = android.util.Base64.decode(this, android.util.Base64.DEFAULT)
fun ByteArray.toB64Url(): String =
    android.util.Base64.encodeToString(this, android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING)
