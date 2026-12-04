package com.claudeextractor.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalCryptoInstrumentedTest {
    @Test fun encryptsAndDecryptsLocalTextAndAttachmentBytes() {
        val text = "محتوى محادثة خاص"
        val encryptedText = LocalCrypto.encryptString(text)
        assertEquals(text, LocalCrypto.decryptString(encryptedText))
        assertEquals(text, LocalCrypto.decryptString(text)) // alpha plaintext migration compatibility

        val attachment = ByteArray(4096) { (it % 251).toByte() }
        val encryptedAttachment = LocalCrypto.encryptBytes(attachment)
        assertArrayEquals(attachment, LocalCrypto.decryptBytes(encryptedAttachment))
    }

    @Test fun portableBackupRequiresTheCorrectPassphrase() {
        val zipBytes = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1, 2, 3)
        val password = "A-long-test-passphrase".toCharArray()
        val encrypted = LocalCrypto.encryptBackup(zipBytes, password)
        assertEquals(true, LocalCrypto.isEncryptedBackup(encrypted))
        assertArrayEquals(zipBytes, LocalCrypto.decryptBackup(encrypted, password))
        assertThrows(Exception::class.java) {
            LocalCrypto.decryptBackup(encrypted, "wrong-passphrase".toCharArray())
        }
    }
}
