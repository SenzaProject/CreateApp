package com.senzaproject.createapp.core.signing

import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SigningTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun fp(m: SigningMaterial) = Keystores.fingerprint(m.signerCertificate, "SHA-256")

    private fun report(r: SigningResult<SignatureReport>): SignatureReport = (r as SigningResult.Ok).value

    // ---------------- APK ----------------

    @Test
    fun `APK ditandatangani dan lolos verifikasi apksig dengan v1 v2 dan v3`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val output = File(tmp.root, "out-signed.apk")
        val r = report(ApkSigning.sign(input, output, material))
        assertTrue(r.verified)
        assertTrue("v1 (minSdk 1)", r.v1)
        assertTrue("v2", r.v2)
        assertTrue("v3", r.v3)
        assertEquals(listOf(fp(material)), r.signerSha256)
        assertTrue(output.isFile)
        assertFalse("berkas sementara tidak boleh tertinggal", File(tmp.root, "out-signed.apk.tmp").exists())
        // Verifikasi ulang mandiri dari berkas di disk.
        val again = ApkSigning.verify(output)
        assertTrue(again.verified)
        assertEquals(r.signerSha256, again.signerSha256)
        // Masukan tidak diubah.
        assertFalse(ApkSigning.verify(input).verified)
    }

    @Test
    fun `minSdk tinggi hanya memakai v2 dan v3`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it, minSdk = 26) }
        val r = report(ApkSigning.sign(input, File(tmp.root, "o.apk"), material))
        assertTrue(r.verified)
        assertTrue(r.v2)
        assertFalse("v1 tidak diperlukan untuk minSdk 26", r.v1)
    }

    @Test
    fun `APK yang dimodifikasi setelah ditandatangani gagal verifikasi`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val output = File(tmp.root, "o.apk")
        report(ApkSigning.sign(input, output, material))
        // Ubah satu byte di bagian isi (awal berkas = data entri pertama).
        RandomAccessFile(output, "rw").use { f ->
            f.seek(60)
            val b = f.read()
            f.seek(60)
            f.write(b xor 0xFF)
        }
        val r = ApkSigning.verify(output)
        assertFalse(r.verified)
        assertTrue(r.errors.isNotEmpty())
    }

    @Test
    fun `APK tak bertanda tangan dan berkas sampah dilaporkan tidak terverifikasi`() {
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val r = ApkSigning.verify(input)
        assertFalse(r.verified)
        assertTrue(r.errors.isNotEmpty())
        val junk = File(tmp.root, "junk.apk").also { it.writeBytes(ByteArray(500) { 7 }) }
        val j = ApkSigning.verify(junk)
        assertFalse(j.verified)
        assertTrue(j.errors.isNotEmpty())
        assertFalse(ApkSigning.verify(File(tmp.root, "tidak-ada.apk")).verified)
    }

    @Test
    fun `menandatangani berkas bukan APK gagal dan tidak meninggalkan keluaran`() {
        val material = TestFixtures.material()
        val junk = File(tmp.root, "junk.apk").also { it.writeBytes(ByteArray(500) { 7 }) }
        val out = File(tmp.root, "o.apk")
        val r = ApkSigning.sign(junk, out, material)
        assertTrue(r is SigningResult.Fail)
        assertEquals(SigningFailure.INVALID_INPUT, (r as SigningResult.Fail).reason)
        assertFalse(out.exists())
        assertFalse(File(tmp.root, "o.apk.tmp").exists())

        // ZIP sah tanpa AndroidManifest.xml juga ditolak.
        val noManifest = File(tmp.root, "nm.apk")
        java.util.zip.ZipOutputStream(noManifest.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("classes.dex")); z.write(ByteArray(10)); z.closeEntry()
        }
        assertTrue(ApkSigning.sign(noManifest, out, material) is SigningResult.Fail)
        assertFalse(out.exists())
    }

    @Test
    fun `masukan hilang dan keluaran sama dengan masukan ditolak`() {
        val material = TestFixtures.material()
        assertEquals(SigningFailure.NOT_FOUND, (ApkSigning.sign(File(tmp.root, "x.apk"), File(tmp.root, "y.apk"), material) as SigningResult.Fail).reason)
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val before = input.readBytes()
        assertEquals(SigningFailure.INVALID_PARAMS, (ApkSigning.sign(input, input, material) as SigningResult.Fail).reason)
        assertTrue("masukan tidak boleh berubah", before.contentEquals(input.readBytes()))
    }

    @Test
    fun `menandatangani ulang APK yang sudah bertanda tangan mengganti penanda tangan lama`() {
        val first = TestFixtures.material(cn = "Pertama")
        val second = TestFixtures.material(cn = "Kedua")
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val signedOnce = File(tmp.root, "1.apk")
        val signedTwice = File(tmp.root, "2.apk")
        report(ApkSigning.sign(input, signedOnce, first))
        val r = report(ApkSigning.sign(signedOnce, signedTwice, second))
        assertTrue(r.verified)
        assertEquals(listOf(fp(second)), r.signerSha256)
        assertFalse(fp(first) in r.signerSha256)
    }

    @Test
    fun `hasil tanda tangan dibaca benar oleh alat keytool dan JDK jarsigner lewat sertifikat sama`() {
        // Sidik jari yang kita laporkan harus sama dengan yang dihitung ulang dari sertifikat di berkas keystore.
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it) }
        val r = report(ApkSigning.sign(input, File(tmp.root, "o.apk"), material))
        val recomputed = java.security.MessageDigest.getInstance("SHA-256").digest(material.signerCertificate.encoded)
        assertEquals(Keystores.formatHex(recomputed), r.signerSha256.single())
    }

    @Test
    fun `kunci EC dari keytool bisa menandatangani APK dan AAB`() {
        val file = File(tmp.root, "ec.p12")
        val exe = File(System.getProperty("java.home"), "bin/keytool")
        assumeTrue("keytool tidak tersedia", exe.canExecute())
        val p = ProcessBuilder(
            exe.path, "-genkeypair", "-keystore", file.path, "-storetype", "PKCS12", "-storepass", String(TestFixtures.password),
            "-keypass", String(TestFixtures.password), "-alias", "ec", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "365", "-dname", "CN=EC Test",
        ).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(out, p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0)
        val material = (Keystores.loadSigner(file.readBytes(), TestFixtures.password, "ec") as SigningResult.Ok).value

        // Kunci EC memerlukan minSdk >= 18 (batasan apksig untuk tanda tangan JAR); proyek kita minSdk 26+.
        val apkIn = File(tmp.root, "in.apk").also { TestFixtures.unsignedApk(it, minSdk = 26) }
        assertTrue(report(ApkSigning.sign(apkIn, File(tmp.root, "ec.apk"), material)).verified)
        val oldSdk = File(tmp.root, "old.apk").also { TestFixtures.unsignedApk(it, minSdk = 1) }
        val rejected = ApkSigning.sign(oldSdk, File(tmp.root, "old-signed.apk"), material)
        assertEquals(SigningFailure.UNSUPPORTED_KEY, (rejected as SigningResult.Fail).reason)
        assertFalse(File(tmp.root, "old-signed.apk").exists())
        val aabIn = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        val aab = report(JarSigning.sign(aabIn, File(tmp.root, "ec.aab"), material))
        assertTrue(aab.verified)
        assertEquals(listOf(fp(material)), aab.signerSha256)
        assertTrue(ZipFile(File(tmp.root, "ec.aab")).use { it.getEntry("META-INF/CERT.EC") != null })
    }

    // ---------------- AAB ----------------

    @Test
    fun `AAB ditandatangani dan lolos verifikasi pemverifikasi JAR milik JDK`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        val output = File(tmp.root, "out-signed.aab")
        val r = report(JarSigning.sign(input, output, material))
        assertTrue(r.verified)
        assertEquals(listOf(fp(material)), r.signerSha256)
        assertFalse(File(tmp.root, "out-signed.aab.tmp").exists())

        ZipFile(output).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals("MANIFEST.MF harus entri pertama", "META-INF/MANIFEST.MF", names.first())
            assertTrue(names.contains("META-INF/CERT.SF"))
            assertTrue(names.contains("META-INF/CERT.RSA"))
        }
        // Isi entri tidak berubah sedikit pun (termasuk nama panjang, unicode, dan entri tanpa kompresi).
        ZipFile(input).use { a ->
            ZipFile(output).use { b ->
                for (e in a.entries().toList()) {
                    val original = a.getInputStream(e).readBytes()
                    val copy = b.getEntry(e.name)
                    assertNotNull("entri hilang: ${e.name}", copy)
                    assertTrue("isi berubah: ${e.name}", original.contentEquals(b.getInputStream(copy).readBytes()))
                    assertEquals("metode kompresi berubah: ${e.name}", e.method, copy.method)
                }
            }
        }
    }

    @Test
    fun `AAB yang dimodifikasi gagal verifikasi`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        val output = File(tmp.root, "o.aab")
        report(JarSigning.sign(input, output, material))

        // Bangun ulang ZIP dengan satu entri diubah tetapi tanda tangan lama dipertahankan.
        val tampered = File(tmp.root, "t.aab")
        ZipFile(output).use { zip ->
            java.util.zip.ZipOutputStream(tampered.outputStream()).use { out ->
                for (e in zip.entries().toList()) {
                    val ne = java.util.zip.ZipEntry(e.name)
                    out.putNextEntry(ne)
                    var bytes = zip.getInputStream(e).readBytes()
                    if (e.name == "base/dex/classes.dex") bytes = bytes.copyOf().also { it[10] = (it[10] + 1).toByte() }
                    out.write(bytes)
                    out.closeEntry()
                }
            }
        }
        val r = JarSigning.verify(tampered)
        assertFalse(r.verified)
        assertTrue(r.errors.isNotEmpty())
    }

    @Test
    fun `AAB tak bertanda tangan dilaporkan tidak terverifikasi`() {
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        val r = JarSigning.verify(input)
        assertFalse(r.verified)
        assertTrue(r.signerSha256.isEmpty())
    }

    @Test
    fun `tanda tangan lama di AAB diganti dan bukan AAB ditolak`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it, withOldSignature = true) }
        val output = File(tmp.root, "o.aab")
        assertTrue(report(JarSigning.sign(input, output, material)).verified)
        ZipFile(output).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertFalse("OLD.SF harus hilang", names.any { it.contains("OLD") })
            assertEquals(1, names.count { it == "META-INF/MANIFEST.MF" })
        }

        val notAab = File(tmp.root, "x.aab")
        java.util.zip.ZipOutputStream(notAab.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("hello.txt")); z.write(1); z.closeEntry()
        }
        val out2 = File(tmp.root, "o2.aab")
        val r = JarSigning.sign(notAab, out2, material)
        assertEquals(SigningFailure.INVALID_INPUT, (r as SigningResult.Fail).reason)
        assertFalse(out2.exists())
        val junk = File(tmp.root, "junk.aab").also { it.writeBytes(ByteArray(100) { 3 }) }
        assertTrue(JarSigning.sign(junk, File(tmp.root, "o3.aab"), material) is SigningResult.Fail)
    }

    @Test
    fun `keluaran sama dengan masukan ditolak untuk AAB`() {
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        assertEquals(SigningFailure.INVALID_PARAMS, (JarSigning.sign(input, input, material) as SigningResult.Fail).reason)
    }

    @Test
    fun `AAB tiap digest di CERT SF cocok dengan bagian manifest dan digest manifest utuh cocok`() {
        // JDK hanya memeriksa digest manifest utuh; pemverifikasi lain memeriksa tiap entri. Kita periksa keduanya sendiri.
        val material = TestFixtures.material()
        val input = File(tmp.root, "in.aab").also { TestFixtures.unsignedAab(it) }
        val output = File(tmp.root, "o.aab")
        report(JarSigning.sign(input, output, material))
        ZipFile(output).use { zip ->
            val mf = zip.getInputStream(zip.getEntry("META-INF/MANIFEST.MF")).readBytes()
            val sf = zip.getInputStream(zip.getEntry("META-INF/CERT.SF")).readBytes()
            val sha = { b: ByteArray -> java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(b)) }
            val sfText = String(sf, Charsets.ISO_8859_1)
            assertTrue(sfText.contains("SHA-256-Digest-Manifest: " + sha(mf)))

            val mfText = String(mf, Charsets.ISO_8859_1)
            val sep = "\r\n\r\n"
            val sections = mfText.split(sep).drop(1).filter { it.isNotEmpty() }.map { it + sep }
            assertEquals("satu bagian per entri non-META-INF", 6, sections.size)
            val sfSections = sfText.split(sep).drop(1).filter { it.isNotEmpty() }
            assertEquals(sections.size, sfSections.size)
            for ((m, s) in sections.zip(sfSections)) {
                val expected = sha(m.toByteArray(Charsets.ISO_8859_1))
                assertTrue("digest SF tidak cocok untuk: ${m.take(40)}", s.replace("\r\n ", "").contains("SHA-256-Digest: $expected"))
            }
            // Digest isi tiap entri di MANIFEST.MF cocok dengan isi sebenarnya.
            val unfolded = String(mf, Charsets.UTF_8).replace("\r\n ", "")
            for (e in zip.entries().toList().filter { !it.isDirectory && !it.name.startsWith("META-INF/") }) {
                val digest = sha(zip.getInputStream(e).readBytes())
                assertTrue("digest isi salah: ${e.name}", unfolded.contains("Name: ${e.name}\r\nSHA-256-Digest: $digest"))
            }
        }
    }
}
