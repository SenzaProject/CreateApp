package com.senzaproject.createapp.core.signing

import java.io.File
import java.security.KeyStore
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KeystoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val pw = TestFixtures.password

    private fun ok(result: SigningResult<ByteArray>): ByteArray = (result as SigningResult.Ok).value

    private fun keytool(vararg args: String): Pair<Int, String>? {
        val exe = File(System.getProperty("java.home"), "bin/keytool")
        if (!exe.canExecute()) return null
        val process = ProcessBuilder(listOf(exe.path) + args).redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return null
        }
        return process.exitValue() to text
    }

    @Test
    fun `keystore baru bisa dibuka dan sertifikatnya benar`() {
        val bytes = ok(Keystores.create(TestFixtures.newSpec(alias = "upload", cn = "Senza Test")))
        val material = (Keystores.loadSigner(bytes, pw, "upload") as SigningResult.Ok).value
        assertEquals("upload", material.alias)
        val cert = material.signerCertificate
        assertEquals(3, cert.version)
        // Self-signed: tanda tangan sertifikat harus cocok dengan kunci publiknya sendiri.
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertTrue(cert.subjectX500Principal.name.contains("CN=Senza Test"))
        assertTrue(cert.subjectX500Principal.name.contains("O=SenzaProject"))
        assertTrue(cert.subjectX500Principal.name.contains("C=ID"))
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertTrue(cert.serialNumber.signum() > 0)
        val years = (cert.notAfter.time - cert.notBefore.time) / (365.25 * 24 * 3600 * 1000)
        assertTrue("masa berlaku ~30 tahun, dapat $years", years in 29.9..30.1)
        val info = Keystores.describe(cert)
        assertEquals(2048, info.keySizeBits)
        assertEquals("RSA", info.keyAlgorithm)
        assertTrue(info.sha256.matches(Regex("([0-9A-F]{2}:){31}[0-9A-F]{2}")))
        assertTrue(info.sha1.matches(Regex("([0-9A-F]{2}:){19}[0-9A-F]{2}")))
    }

    @Test
    fun `sertifikat setelah 2049 memakai GeneralizedTime dan tetap terbaca`() {
        // 30 tahun dari 2026 = 2056, melewati batas UTCTime. Parser platform harus tetap menerimanya.
        val bytes = ok(Keystores.create(TestFixtures.newSpec()))
        val cert = (Keystores.loadSigner(bytes, pw, null) as SigningResult.Ok).value.signerCertificate
        assertTrue(cert.notAfter.time > java.time.Instant.parse("2050-01-01T00:00:00Z").toEpochMilli())
    }

    @Test
    fun `keytool JDK dapat membaca keystore buatan kita`() {
        val result = keytool("-list", "-v", "-keystore", writeKeystore(), "-storepass", String(pw), "-storetype", "PKCS12")
        assumeTrue("keytool tidak tersedia", result != null)
        val (code, output) = result!!
        assertEquals(output, 0, code)
        assertTrue(output, output.contains("Alias name: upload"))
        assertTrue(output, output.contains("SHA256withRSA"))
        assertTrue(output, output.contains("CN=Senza Test"))
        assertTrue(output, output.contains("2048-bit RSA key"))
    }

    private fun writeKeystore(): String {
        val file = tmp.newFile("ks-${System.nanoTime()}.p12")
        file.writeBytes(ok(Keystores.create(TestFixtures.newSpec())))
        return file.path
    }

    @Test
    fun `password salah ditolak tanpa membocorkan password`() {
        val bytes = ok(Keystores.create(TestFixtures.newSpec()))
        val wrong = "password-yang-salah-999".toCharArray()
        val result = Keystores.loadSigner(bytes, wrong, "upload")
        assertTrue(result is SigningResult.Fail)
        result as SigningResult.Fail
        assertEquals(SigningFailure.WRONG_PASSWORD, result.reason)
        assertFalse(result.detail.orEmpty().contains(String(wrong)))
        assertFalse(result.detail.orEmpty().contains(String(pw)))
        assertEquals(SigningFailure.WRONG_PASSWORD, (Keystores.listKeyAliases(bytes, wrong) as SigningResult.Fail).reason)
    }

    @Test
    fun `parameter tidak valid ditolak`() {
        val ok = TestFixtures.newSpec()
        assertEquals(null, Keystores.validate(ok))
        fun spec(alias: String = "a", pass: String = "password-ok-1", bits: Int = 2048, years: Int = 30, dn: DistinguishedName = DistinguishedName(commonName = "x")) =
            NewKeystoreSpec(alias, pass.toCharArray(), dn, bits, years)
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(alias = "")))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(alias = "a b")))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(alias = "a/b")))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(alias = "é")))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(pass = "pendek")))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(bits = 1024)))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(years = 0)))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(years = 101)))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(dn = DistinguishedName())))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(dn = DistinguishedName(commonName = "x", country = "IDN"))))
        assertEquals(SigningFailure.INVALID_PARAMS, Keystores.validate(spec(dn = DistinguishedName(commonName = "x", country = "1D"))))
        val created = Keystores.create(spec(pass = "pendek"))
        assertTrue(created is SigningResult.Fail)
    }

    @Test
    fun `alias tidak ditemukan dan alias tidak peka huruf besar kecil`() {
        val bytes = ok(Keystores.create(TestFixtures.newSpec(alias = "Upload")))
        assertEquals(SigningFailure.ALIAS_NOT_FOUND, (Keystores.loadSigner(bytes, pw, "lain") as SigningResult.Fail).reason)
        assertTrue(Keystores.loadSigner(bytes, pw, "UPLOAD") is SigningResult.Ok)
        assertTrue(Keystores.loadSigner(bytes, pw, "   ") is SigningResult.Ok) // kosong + satu kunci = pakai itu
    }

    @Test
    fun `beberapa kunci mewajibkan alias`() {
        val gen = KeyPairGenerator.getInstance("RSA").also { it.initialize(2048) }
        val cert = TestFixtures.material().signerCertificate
        val store = KeyStore.getInstance("PKCS12")
        store.load(null, null)
        store.setKeyEntry("satu", gen.generateKeyPair().private, pw, arrayOf<java.security.cert.Certificate>(cert))
        store.setKeyEntry("dua", gen.generateKeyPair().private, pw, arrayOf<java.security.cert.Certificate>(cert))
        val out = java.io.ByteArrayOutputStream()
        store.store(out, pw)
        val bytes = out.toByteArray()
        assertEquals(SigningFailure.ALIAS_REQUIRED, (Keystores.loadSigner(bytes, pw, null) as SigningResult.Fail).reason)
        assertEquals(listOf("dua", "satu"), (Keystores.listKeyAliases(bytes, pw) as SigningResult.Ok).value.sorted())
    }

    @Test
    fun `bukan keystore dan keystore terlalu besar`() {
        assertEquals(SigningFailure.INVALID_KEYSTORE, (Keystores.loadSigner(ByteArray(100) { 1 }, pw, null) as SigningResult.Fail).reason)
        assertEquals(SigningFailure.INVALID_KEYSTORE, (Keystores.loadSigner(ByteArray(0), pw, null) as SigningResult.Fail).reason)
        assertEquals(SigningFailure.TOO_LARGE, (Keystores.loadSigner(ByteArray(Keystores.MAX_KEYSTORE_BYTES + 1), pw, null) as SigningResult.Fail).reason)
    }

    @Test
    fun `keystore buatan keytool JDK dengan RSA bisa dimuat dan dipakai`() {
        val file = File(tmp.root, "jdk.p12")
        val result = keytool(
            "-genkeypair", "-keystore", file.path, "-storetype", "PKCS12", "-storepass", String(pw), "-keypass", String(pw),
            "-alias", "dari-keytool", "-keyalg", "RSA", "-keysize", "2048", "-validity", "365", "-dname", "CN=Dari Keytool,O=Uji",
        )
        assumeTrue("keytool tidak tersedia", result != null)
        assertEquals(result!!.second, 0, result.first)
        val material = (Keystores.loadSigner(file.readBytes(), pw, null) as SigningResult.Ok).value
        assertEquals("dari-keytool", material.alias)
        assertTrue(material.signerCertificate.subjectX500Principal.name.contains("CN=Dari Keytool"))
    }

    @Test
    fun `scrubSecrets menyensor password`() {
        val secret = "rahasia-banget-1".toCharArray()
        assertEquals("gagal: *** salah", scrubSecrets("gagal: rahasia-banget-1 salah", secret))
        assertEquals("aman", scrubSecrets("aman", secret))
        assertEquals("abc", scrubSecrets("abc", "abc".toCharArray())) // terlalu pendek untuk disensor
    }

    @Test
    fun `nama hasil tanda tangan`() {
        assertEquals("app-release-signed.apk", SignedNames.outputName("app-release-unsigned.apk"))
        assertEquals("app-release-signed.apk", SignedNames.outputName("app-release-UNSIGNED.APK"))
        assertEquals("app-debug-signed.apk", SignedNames.outputName("app-debug.apk"))
        assertEquals("bundle-signed.aab", SignedNames.outputName("bundle.aab"))
        assertEquals(null, SignedNames.outputName("x.zip"))
        assertEquals(null, SignedNames.outputName(".apk"))
        // Hasil tidak boleh lagi tampak "unsigned" bagi APK Manager.
        assertFalse(SignedNames.outputName("a-unsigned-unsigned.apk")!!.contains("unsigned", ignoreCase = true))
    }
}
