package com.claudeextractor.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom

/** AES-256-GCM at-rest protection backed by a non-exportable Android Keystore key. */
object LocalCrypto {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "claude-extractor-local-data-v1"
    private const val PREFIX = "\u0000CE1:"
    private const val IV_BYTES = 12
    private val backupMagic = byteArrayOf(0x43, 0x45, 0x42, 0x32) // CEB2

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    fun encryptString(value: String): String {
        if (value.isEmpty() || value.startsWith(PREFIX)) return value
        return PREFIX + Base64.encodeToString(encryptBytes(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    fun decryptString(value: String): String {
        if (!value.startsWith(PREFIX)) return value // seamless read of alpha-01 plaintext records
        val payload = Base64.decode(value.removePrefix(PREFIX), Base64.NO_WRAP)
        return decryptBytes(payload).toString(Charsets.UTF_8)
    }

    fun encryptBytes(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(plain)
        return cipher.iv + encrypted
    }

    fun decryptBytes(payload: ByteArray): ByteArray {
        require(payload.size > IV_BYTES) { "بيانات مشفرة تالفة أو مبتورة" }
        val iv = payload.copyOfRange(0, IV_BYTES)
        val encrypted = payload.copyOfRange(IV_BYTES, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }

    /** Portable password-protected backup; the password is never persisted. */
    fun encryptBackup(plainZip: ByteArray, password: CharArray): ByteArray {
        require(password.size >= 10) { "استخدم عبارة مرور من 10 أحرف على الأقل" }
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        val key = backupKey(password, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plainZip)
        return backupMagic + salt + iv + encrypted
    }

    fun decryptBackup(payload: ByteArray, password: CharArray): ByteArray {
        require(isEncryptedBackup(payload)) { "ليست نسخة احتياطية مشفرة معروفة" }
        require(payload.size > backupMagic.size + 16 + IV_BYTES) { "النسخة الاحتياطية تالفة" }
        val offset = backupMagic.size
        val salt = payload.copyOfRange(offset, offset + 16)
        val iv = payload.copyOfRange(offset + 16, offset + 16 + IV_BYTES)
        val encrypted = payload.copyOfRange(offset + 16 + IV_BYTES, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, backupKey(password, salt), GCMParameterSpec(128, iv))
        return cipher.doFinal(encrypted)
    }

    fun isEncryptedBackup(payload: ByteArray): Boolean = payload.size >= backupMagic.size &&
        payload.copyOfRange(0, backupMagic.size).contentEquals(backupMagic)

    private fun backupKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, 210_000, 256)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }
}
