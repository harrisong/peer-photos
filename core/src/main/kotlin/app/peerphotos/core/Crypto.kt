package app.peerphotos.core

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Crypto {
    fun randomHex(bytes: Int = 32): String = ByteArray(bytes).also { SecureRandom().nextBytes(it) }.hex()
    fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }
    fun sessionKey(secret: String, clientNonce: String, serverNonce: String, direction: String): ByteArray {
        val prk = hmac((clientNonce + serverNonce).unhex(), secret.unhex())
        return hmac(prk, "peerphotos-v1/$direction".toByteArray() + byteArrayOf(1))
    }
    fun proof(secret: String, role: String, albumId: String, clientNonce: String, serverNonce: String): String =
        hmac(secret.unhex(), "peerphotos-v1|$role|$albumId|$clientNonce|$serverNonce".toByteArray()).hex()
    fun equalHex(a: String, b: String): Boolean = runCatching { MessageDigest.isEqual(a.unhex(), b.unhex()) }.getOrDefault(false)
    fun seal(key: ByteArray, sequence: Long, plain: ByteArray): ByteArray = cipher(Cipher.ENCRYPT_MODE, key, sequence).doFinal(plain)
    fun open(key: ByteArray, sequence: Long, sealed: ByteArray): ByteArray = cipher(Cipher.DECRYPT_MODE, key, sequence).doFinal(sealed)
    private fun cipher(mode: Int, key: ByteArray, sequence: Long): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(sequence).array()
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce)); updateAAD("peerphotos-v1".toByteArray())
    }
}
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
fun String.unhex(): ByteArray { require(length % 2 == 0 && matches(Regex("[a-f0-9]*"))); return chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
