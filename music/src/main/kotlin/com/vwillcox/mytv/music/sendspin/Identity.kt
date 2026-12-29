package com.vwillcox.mytv.music.sendspin

import kotlinx.serialization.Serializable

/**
 * Who this TV is to a Sendspin server: its key pair, the secret it can be paired with, and the servers it has been
 * paired with (each one's id, with the key agreed with it). Kept for good; a new key would be a new speaker.
 */
@Serializable
data class Identity(
    val privateKey: String = Crypto.b64(Crypto.randomBytes(32)),
    val pairingPsk: String = Crypto.b64(Crypto.randomBytes(32)),
    val servers: Map<String, String> = emptyMap(),
) {
    val clientId: String get() = Crypto.b64(Crypto.publicKey(Crypto.unb64(privateKey)))

    /** What a server needs to pair with this TV, in the form Music Assistant takes it. A secret. */
    val pairingToken: String get() = "SP:0" + base32(Crypto.publicKey(Crypto.unb64(privateKey)) + Crypto.unb64(pairingPsk))

    fun paired(serverId: String, psk: String): Identity =
        copy(servers = (servers - serverId).entries.toList().takeLast(MAX_SERVERS - 1).associate { it.key to it.value } + (serverId to psk))

    companion object {
        private const val MAX_SERVERS = 8

        /** Base32 without padding, and with 9 for 2, as pairing tokens are written. */
        fun base32(bytes: ByteArray): String {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ934567"
            val out = StringBuilder()
            var buffer = 0
            var bits = 0
            for (b in bytes) {
                buffer = (buffer shl 8) or (b.toInt() and 0xFF)
                bits += 8
                while (bits >= 5) { bits -= 5; out.append(alphabet[(buffer shr bits) and 31]) }
                buffer = buffer and ((1 shl bits) - 1)
            }
            if (bits > 0) out.append(alphabet[(buffer shl (5 - bits)) and 31])
            return out.toString()
        }

        fun pskId(psk: ByteArray): String = Crypto.b64(Crypto.sha256("sendspin-psk-id-v1".toByteArray(), psk))
        val SentinelPsk: ByteArray = Crypto.sha256("sendspin-sentinel-psk-v1".toByteArray())
    }
}
