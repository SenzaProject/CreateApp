package com.senzaproject.createapp.signing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.senzaproject.createapp.core.signing.PasswordProtector
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Membungkus password keystore dengan kunci AES-256/GCM di Android Keystore. Kunci pembungkus tidak bisa
 * diekspor, hanya aplikasi ini yang bisa memakainya, dan ikut hilang bila aplikasi dihapus atau data dibersihkan
 * (password tersimpan lalu tidak terpakai dan pengguna cukup mengetik password lagi).
 */
class AndroidKeystorePasswordProtector : PasswordProtector {

    override fun protect(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, obtainKey())
        val iv = cipher.iv
        return iv + cipher.doFinal(plain)
    }

    override fun unprotect(blob: ByteArray): ByteArray? {
        if (blob.size <= IV_SIZE) return null
        return try {
            val key = existingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 0, IV_SIZE))
            cipher.doFinal(blob, IV_SIZE, blob.size - IV_SIZE)
        } catch (e: Exception) {
            null
        }
    }

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER)
        store.load(null)
        return store.getKey(KEY_ALIAS, null) as? SecretKey
    }

    private fun obtainKey(): SecretKey {
        existingKey()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "createapp.keystore.password.wrap"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
