package com.vwillcox.mytv.music.sendspin

import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The crypto Sendspin is built on: X25519 keys, SHA-256 and the base64url its ids are written in. */
object Crypto {
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
    fun publicKey(private: ByteArray) = ByteArray(32).also { X25519.scalarMultBase(private, 0, it, 0) }

    fun dh(private: ByteArray, public: ByteArray): ByteArray {
        val out = ByteArray(32)
        // False when the peer sent a point that forces a known result.
        if (!X25519.calculateAgreement(private, 0, public, 0, out, 0)) throw SecurityException("Bad key from the server")
        return out
    }

    fun sha256(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run { parts.forEach { update(it) }; digest() }
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach { update(it) }; doFinal() }

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
}

/** One direction of an encrypted channel: AES-256-GCM under a counter that is never sent. */
class NoiseCipher(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var n = 0L

    private fun run(mode: Int, ad: ByteArray, data: ByteArray): ByteArray {
        val iv = ByteArray(12)
        for (i in 0..7) iv[4 + i] = (n ushr (56 - 8 * i)).toByte()
        cipher.init(mode, key, GCMParameterSpec(128, iv))
        if (ad.isNotEmpty()) cipher.updateAAD(ad)
        return cipher.doFinal(data).also { n++ }
    }

    fun encrypt(data: ByteArray, ad: ByteArray = EMPTY) = run(Cipher.ENCRYPT_MODE, ad, data)
    fun decrypt(data: ByteArray, ad: ByteArray = EMPTY) = run(Cipher.DECRYPT_MODE, ad, data)

    private companion object { val EMPTY = ByteArray(0) }
}

/** The keys a finished handshake leaves behind, and its hash, which the next handshake starts from. */
class NoiseKeys(val send: NoiseCipher, val receive: NoiseCipher, val hash: ByteArray)

/**
 * The answering side of Noise_KKpsk2_25519_AESGCM_SHA256. The server always opens the handshake, whichever side opened
 * the connection. Read message 1, choose the pre-shared key it names, then write message 2.
 */
class NoiseResponder(private val privateKey: ByteArray, private val serverKey: ByteArray, prologue: ByteArray) {
    private var h: ByteArray = NAME.toByteArray(Charsets.US_ASCII).let { if (it.size <= 32) it.copyOf(32) else Crypto.sha256(it) }
    private var ck = h
    private var cipher: NoiseCipher? = null
    private lateinit var serverEphemeral: ByteArray

    init {
        mixHash(prologue)
        mixHash(serverKey)
        mixHash(Crypto.publicKey(privateKey))
    }

    private fun mixHash(data: ByteArray) { h = Crypto.sha256(h, data) }

    private fun hkdf(input: ByteArray, outputs: Int): List<ByteArray> {
        val temp = Crypto.hmac(ck, input)
        val out = ArrayList<ByteArray>(outputs)
        for (i in 1..outputs) out += Crypto.hmac(temp, out.lastOrNull() ?: ByteArray(0), byteArrayOf(i.toByte()))
        return out
    }

    private fun mixKey(input: ByteArray) {
        val (chain, key) = hkdf(input, 2)
        ck = chain
        cipher = NoiseCipher(key)
    }

    /** The payload of the server's opening message, which names the pre-shared key it means to use. */
    fun readFirst(message: ByteArray): ByteArray {
        require(message.size >= 48) { "Short handshake message" }
        serverEphemeral = message.copyOf(32)
        mixHash(serverEphemeral)
        mixKey(serverEphemeral)
        mixKey(Crypto.dh(privateKey, serverEphemeral))
        mixKey(Crypto.dh(privateKey, serverKey))
        val sealed = message.copyOfRange(32, message.size)
        return cipher!!.decrypt(sealed, h).also { mixHash(sealed) }
    }

    fun writeSecond(payload: ByteArray, psk: ByteArray, ephemeral: ByteArray = Crypto.randomBytes(32)): Pair<ByteArray, NoiseKeys> {
        val public = Crypto.publicKey(ephemeral)
        mixHash(public)
        mixKey(public)
        mixKey(Crypto.dh(ephemeral, serverEphemeral))
        mixKey(Crypto.dh(ephemeral, serverKey))
        val (chain, mixed, key) = hkdf(psk, 3)
        ck = chain
        mixHash(mixed)
        val sealed = NoiseCipher(key).encrypt(payload, h)
        mixHash(sealed)
        val (toClient, toServer) = hkdf(ByteArray(0), 2)
        return public + sealed to NoiseKeys(send = NoiseCipher(toServer), receive = NoiseCipher(toClient), hash = h)
    }

    companion object {
        const val SUITE = "25519_AESGCM_SHA256"
        private const val NAME = "Noise_KKpsk2_$SUITE"
    }
}
