package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.signing.PasswordProtector
import java.io.File
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TokenVaultTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Aes(var key: SecretKey = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()) : PasswordProtector {
        override fun protect(plain: ByteArray): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key); return c.iv + c.doFinal(plain)
        }
        override fun unprotect(blob: ByteArray): ByteArray? = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12))); c.doFinal(blob, 12, blob.size - 12)
        } catch (e: Exception) { null }
    }

    private val user = GitHubUser("SenzaProject", "Senza", 1L)
    private val token = GitTestSupport.fakeToken()

    private fun vault(p: PasswordProtector = Aes()) = GitTokenVault(File(tmp.root, "gh"), p, clock = { 42L })

    @Test
    fun `token disimpan terenkripsi dan bisa dibaca kembali`() {
        val v = vault()
        GitTestSupport.ok(v.save(token.toCharArray(), user))
        assertEquals(token, String(v.load()!!))
        assertEquals(GitAccount("SenzaProject", "Senza", 42L), v.account())
        // Tidak ada berkas yang memuat token polos.
        for (f in File(tmp.root, "gh").listFiles()!!) {
            assertFalse("token polos di ${f.name}", String(f.readBytes(), Charsets.ISO_8859_1).contains(token))
        }
    }

    @Test
    fun `kunci pembungkus hilang membuat token tak terbaca tetapi tidak merusak`() {
        val p = Aes()
        val v = vault(p)
        GitTestSupport.ok(v.save(token.toCharArray(), user))
        p.key = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()
        assertNull(v.load())
    }

    @Test
    fun `clear menghapus token dan akun tetapi identitas commit tetap`() {
        val v = vault()
        GitTestSupport.ok(v.save(token.toCharArray(), user))
        GitTestSupport.ok(v.saveIdentity(GitIdentity("Senza", "senza@example.invalid")))
        v.clear()
        assertNull(v.load())
        assertNull(v.account())
        assertEquals(GitIdentity("Senza", "senza@example.invalid"), v.identity())
    }

    @Test
    fun `format token tidak masuk akal ditolak`() {
        val v = vault()
        for (bad in listOf("", "pendek", "ada spasi di dalam token yang cukup panjang", "baris\nbaru-baris-baru-baris-baru", "é".repeat(30), "a".repeat(300))) {
            assertEquals("harus ditolak: ${bad.take(20)}", GitFailure.INVALID_PARAMS, GitTestSupport.fail(v.save(bad.toCharArray(), user)).reason)
        }
        assertNull(v.load())
        assertTrue(v.isPlausibleToken(("github_pat_" + "A".repeat(40)).toCharArray()))
    }

    @Test
    fun `identitas commit divalidasi dan disimpan`() {
        val v = vault()
        assertNull(v.identity())
        for (bad in listOf(GitIdentity("", "a@b"), GitIdentity("N", "tanpa-at"), GitIdentity("N", "a b@c"), GitIdentity("N\n", "a@b"), GitIdentity("x".repeat(101), "a@b"))) {
            assertEquals(GitFailure.INVALID_PARAMS, GitTestSupport.fail(v.saveIdentity(bad)).reason)
        }
        GitTestSupport.ok(v.saveIdentity(GitIdentity("  Nama é日  ", " a@b.c ")))
        assertEquals(GitIdentity("Nama é日", "a@b.c"), v.identity())
    }

    @Test
    fun `akun tanpa token tidak dilaporkan`() {
        val v = vault()
        GitTestSupport.ok(v.save(token.toCharArray(), user))
        File(tmp.root, "gh/token.bin").delete()
        assertNull(v.account())
        assertNull(v.load())
    }
}
