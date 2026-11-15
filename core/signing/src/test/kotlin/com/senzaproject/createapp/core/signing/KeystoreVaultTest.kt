package com.senzaproject.createapp.core.signing

import java.io.File
import java.security.SecureRandom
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

class KeystoreVaultTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Pembungkus AES-GCM sungguhan (kunci di memori) sebagai pengganti Android Keystore. */
    private class AesProtector(var key: SecretKey = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey()) : PasswordProtector {
        override fun protect(plain: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            return cipher.iv + cipher.doFinal(plain)
        }

        override fun unprotect(blob: ByteArray): ByteArray? = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            cipher.doFinal(blob, 12, blob.size - 12)
        } catch (e: Exception) {
            null
        }
    }

    private val pw = TestFixtures.password
    private var now = 1_000L

    private fun vault(protector: PasswordProtector = AesProtector(), sub: String = "vault") =
        FileKeystoreVault(File(tmp.root, sub), protector, clock = { now++ })

    private fun created(r: SigningResult<KeystoreRecord>): KeystoreRecord = (r as SigningResult.Ok).value

    @Test
    fun `buat keystore menyimpan berkas dan keterangan serta menjadikannya bawaan`() {
        val v = vault()
        val rec = created(v.create("Rilis Utama", TestFixtures.newSpec(alias = "rilis"), rememberPassword = true))
        assertEquals("Rilis Utama", rec.label)
        assertEquals("rilis", rec.alias)
        assertTrue(rec.isDefault)
        assertTrue(rec.passwordSaved)
        assertTrue(rec.certificate.subject.contains("CN=Senza Test"))
        assertEquals(1, v.list().size)
        assertTrue(File(tmp.root, "vault/${rec.id}.p12").isFile)
    }

    @Test
    fun `password tidak pernah tertulis polos di berkas mana pun`() {
        val v = vault()
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = true))
        val secret = String(pw)
        for (f in File(tmp.root, "vault").listFiles()!!) {
            assertFalse("password polos ditemukan di ${f.name}", String(f.readBytes(), Charsets.ISO_8859_1).contains(secret))
        }
        assertTrue(File(tmp.root, "vault/${rec.id}.pw").length() > 0)
    }

    @Test
    fun `menandatangani memakai password tersimpan tanpa mengetik ulang`() {
        val v = vault()
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = true))
        val m = (v.load(rec.id, null) as SigningResult.Ok).value
        assertEquals("upload", m.alias)
        assertTrue(v.hasUsableSavedPassword(rec.id))
    }

    @Test
    fun `tanpa password tersimpan diminta password dan password salah ditolak`() {
        val v = vault()
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = false))
        assertFalse(rec.passwordSaved)
        assertEquals(SigningFailure.PASSWORD_REQUIRED, (v.load(rec.id, null) as SigningResult.Fail).reason)
        assertEquals(SigningFailure.WRONG_PASSWORD, (v.load(rec.id, "salah-salah-salah".toCharArray()) as SigningResult.Fail).reason)
        assertTrue(v.load(rec.id, pw) is SigningResult.Ok)
    }

    @Test
    fun `kunci pembungkus hilang membuat password tersimpan tidak terpakai tanpa merusak keystore`() {
        val protector = AesProtector()
        val v = vault(protector)
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = true))
        protector.key = KeyGenerator.getInstance("AES").also { it.init(256) }.generateKey() // kunci baru = lama hilang
        assertFalse(v.hasUsableSavedPassword(rec.id))
        assertEquals(SigningFailure.PASSWORD_REQUIRED, (v.load(rec.id, null) as SigningResult.Fail).reason)
        assertTrue("keystore tetap bisa dibuka dengan password manual", v.load(rec.id, pw) is SigningResult.Ok)
    }

    @Test
    fun `lupakan password menghapus hanya password`() {
        val v = vault()
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = true))
        assertTrue(v.forgetPassword(rec.id) is SigningResult.Ok)
        assertFalse(v.get(rec.id)!!.passwordSaved)
        assertTrue(v.load(rec.id, pw) is SigningResult.Ok)
    }

    @Test
    fun `ekspor menghasilkan berkas p12 yang bisa dipakai alat lain`() {
        val v = vault()
        val rec = created(v.create("K", TestFixtures.newSpec(), rememberPassword = false))
        val bytes = (v.exportBytes(rec.id) as SigningResult.Ok).value
        assertTrue(Keystores.loadSigner(bytes, pw, "upload") is SigningResult.Ok)
        assertTrue(v.exportBytes("bukan-id") is SigningResult.Fail)
        assertTrue(v.exportBytes("0".repeat(32)) is SigningResult.Fail)
    }

    @Test
    fun `impor menerima p12 valid dan menolak password salah dan duplikat`() {
        val bytes = (Keystores.create(TestFixtures.newSpec(alias = "asal")) as SigningResult.Ok).value
        val v = vault()
        assertEquals(SigningFailure.WRONG_PASSWORD, (v.import("I", bytes, "salah-salah-1".toCharArray(), null, false) as SigningResult.Fail).reason)
        assertTrue(v.list().isEmpty())
        val rec = created(v.import("Impor", bytes, pw, null, false))
        assertEquals("asal", rec.alias)
        assertEquals(SigningFailure.DUPLICATE, (v.import("Impor lagi", bytes, pw, null, false) as SigningResult.Fail).reason)
        assertEquals(1, v.list().size)
        assertEquals(SigningFailure.INVALID_KEYSTORE, (v.import("X", ByteArray(50) { 1 }, pw, null, false) as SigningResult.Fail).reason)
    }

    @Test
    fun `nama tidak valid ditolak sebelum menyentuh disk`() {
        val v = vault()
        assertEquals(SigningFailure.INVALID_PARAMS, (v.create("   ", TestFixtures.newSpec(), false) as SigningResult.Fail).reason)
        assertEquals(SigningFailure.INVALID_PARAMS, (v.create("a\u0000b", TestFixtures.newSpec(), false) as SigningResult.Fail).reason)
        assertEquals(SigningFailure.INVALID_PARAMS, (v.create("x".repeat(61), TestFixtures.newSpec(), false) as SigningResult.Fail).reason)
        assertFalse(File(tmp.root, "vault").exists())
    }

    @Test
    fun `bawaan berpindah saat dihapus dan hapus membersihkan semua berkas`() {
        val v = vault()
        val a = created(v.create("A", TestFixtures.newSpec(cn = "A"), true))
        val b = created(v.create("B", TestFixtures.newSpec(cn = "B"), false))
        assertTrue(a.isDefault)
        assertFalse(v.get(b.id)!!.isDefault)
        assertTrue(v.setDefault(b.id) is SigningResult.Ok)
        assertTrue(v.get(b.id)!!.isDefault)
        assertFalse(v.get(a.id)!!.isDefault)
        assertEquals(b.id, v.list().first().id)

        assertTrue(v.delete(b.id) is SigningResult.Ok)
        assertNull(v.get(b.id))
        assertTrue("bawaan pindah ke yang tersisa", v.get(a.id)!!.isDefault)
        assertTrue(v.delete(a.id) is SigningResult.Ok)
        assertTrue(v.list().isEmpty())
        assertEquals(emptyList<String>(), File(tmp.root, "vault").list()!!.toList())
        assertTrue(v.delete(a.id) is SigningResult.Fail)
    }

    @Test
    fun `id berbahaya tidak dapat menembus keluar dari folder`() {
        // Berkas "korban" sungguhan di luar folder vault, lengkap dengan metadata, supaya penembusan path akan terdeteksi.
        val bytes = (Keystores.create(TestFixtures.newSpec(alias = "korban")) as SigningResult.Ok).value
        val outside = File(tmp.root, "luar.p12").also { it.writeBytes(bytes) }
        File(tmp.root, "luar.properties").writeText("label=Korban\nalias=korban\n")
        File(tmp.root, "luar.pw").writeBytes(byteArrayOf(1, 2, 3))
        val v = vault()
        File(tmp.root, "vault").mkdirs()
        for (bad in listOf("../luar", "..", "/etc/passwd", "a".repeat(32), "../" + "a".repeat(29), "../../luar", "..\\luar")) {
            assertNull(v.get(bad))
            assertTrue(v.exportBytes(bad) is SigningResult.Fail)
            assertTrue(v.delete(bad) is SigningResult.Fail)
            assertTrue(v.load(bad, pw) is SigningResult.Fail)
            assertTrue(v.setDefault(bad) is SigningResult.Fail)
        }
        assertTrue(outside.exists())
        assertTrue(File(tmp.root, "luar.properties").exists())
        assertTrue(File(tmp.root, "luar.pw").exists())
        assertTrue("berkas luar tidak boleh terbaca atau berubah", bytes.contentEquals(outside.readBytes()))
    }

    @Test
    fun `berkas rusak atau yatim dilewati tanpa menggagalkan daftar`() {
        val v = vault()
        val good = created(v.create("Bagus", TestFixtures.newSpec(), false))
        val dir = File(tmp.root, "vault")
        File(dir, "0".repeat(32) + ".properties").writeText("label=Yatim\nalias=x\n") // tanpa p12
        File(dir, "1".repeat(32) + ".p12").writeBytes(ByteArray(10)) // tanpa metadata
        File(dir, "2".repeat(32) + ".properties").writeBytes(ByteArray(20) { 0xFF.toByte() })
        File(dir, "2".repeat(32) + ".p12").writeBytes(ByteArray(10))
        assertEquals(listOf(good.id), v.list().map { it.id })
    }

    @Test
    fun `daftar tahan restart dan menyimpan teks unicode`() {
        created(vault().create("Kunci Rilis é日本", TestFixtures.newSpec(), true))
        val again = FileKeystoreVault(File(tmp.root, "vault"), AesProtector())
        assertEquals("Kunci Rilis é日本", again.list().single().label)
    }

    @Test
    fun `gagal menulis tidak meninggalkan berkas sementara`() {
        val v = vault()
        created(v.create("A", TestFixtures.newSpec(), true))
        assertTrue(File(tmp.root, "vault").list()!!.none { it.endsWith(".tmp") })
    }
}
