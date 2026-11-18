package com.senzaproject.createapp.core.git

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UrlsAndScannerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ---------------- GitHubUrls ----------------

    @Test
    fun `url github dinormalkan`() {
        for (u in listOf(
            "https://github.com/SenzaProject/CreateApp", "https://github.com/SenzaProject/CreateApp.git", "https://github.com/SenzaProject/CreateApp/",
            "  https://GITHUB.com/SenzaProject/CreateApp.git  ", "https://github.com:443/SenzaProject/CreateApp",
        )) {
            val p = GitHubUrls.parse(u)
            assertNotNull("harus valid: $u", p)
            assertEquals("https://github.com/SenzaProject/CreateApp.git", p!!.normalized)
            assertEquals("SenzaProject", p.owner)
            assertEquals("CreateApp", p.repo)
        }
    }

    @Test
    fun `url berbahaya atau tidak didukung ditolak`() {
        for (u in listOf(
            "", "   ", "http://github.com/a/b", "ssh://git@github.com/a/b.git", "git@github.com:a/b.git", "file:///etc/passwd", "ftp://github.com/a/b",
            "https://user:token@github.com/a/b.git", "https://token@github.com/a/b.git", "https://github.com:8443/a/b", "https://github.com/a",
            "https://github.com/a/b/tree/main", "https://github.com/a/b?x=1", "https://github.com/a/b#frag", "https://github.com/../b",
            "https://github.com/a/..", "https://github.com/-bad/b", "https://github.com/a/b c", "https://github.com/a/b\nx", "https://github.com//b",
            "https://" + "a".repeat(400), "javascript:alert(1)", "https:///a/b",
        )) {
            assertNull("harus ditolak: ${u.take(60)}", GitHubUrls.parse(u))
        }
    }

    @Test
    fun `host lain boleh untuk klon publik tetapi tidak pernah menerima token`() {
        val p = GitHubUrls.parse("https://gitlab.com/grup/proyek.git")
        assertNotNull(p)
        assertEquals("gitlab.com", p!!.host)
        assertFalse(GitHubUrls.mayReceiveToken("https://gitlab.com/grup/proyek.git"))
        assertTrue(GitHubUrls.mayReceiveToken("https://github.com/a/b.git"))
        assertFalse(GitHubUrls.mayReceiveToken("https://github.com.evil.test/a/b.git"))
        assertFalse(GitHubUrls.mayReceiveToken("https://notgithub.com/a/b.git"))
        assertFalse(GitHubUrls.mayReceiveToken("http://github.com/a/b.git"))
    }

    @Test
    fun `kredensial tertanam terdeteksi dan disamarkan`() {
        assertTrue(GitHubUrls.hasEmbeddedCredentials("https://u:tok@github.com/a/b.git"))
        assertTrue(GitHubUrls.hasEmbeddedCredentials("https://tok@github.com/a/b.git"))
        assertFalse(GitHubUrls.hasEmbeddedCredentials("https://github.com/a/b.git"))
        assertFalse(GitHubUrls.hasEmbeddedCredentials("https://github.com/a/b@c.git"))
        assertFalse(GitHubUrls.hasEmbeddedCredentials("tidak-ada-skema"))
        assertEquals("https://github.com/a/b.git", GitHubUrls.redact("https://u:tok@github.com/a/b.git"))
        assertEquals("https://github.com/a/b.git", GitHubUrls.redact("https://github.com/a/b.git"))
        assertFalse(GitHubUrls.redact("https://u:RAHASIA@github.com/a/b.git").contains("RAHASIA"))
    }

    @Test
    fun `nama repo disarankan dari url`() {
        assertEquals("CreateApp", GitHubUrls.repoName("https://github.com/SenzaProject/CreateApp.git"))
        assertEquals("proyek", GitHubUrls.repoName("https://gitlab.com/grup/proyek.git"))
        assertNull(GitHubUrls.repoName("bukan url"))
    }

    // ---------------- SecretScanner ----------------

    @Test
    fun `nama berkas rahasia terdeteksi`() {
        assertEquals(SecretScanner.Kind.KEYSTORE_FILE, SecretScanner.checkPath("app/release.jks"))
        assertEquals(SecretScanner.Kind.KEYSTORE_FILE, SecretScanner.checkPath("a/b/RELEASE.KEYSTORE"))
        assertEquals(SecretScanner.Kind.KEYSTORE_FILE, SecretScanner.checkPath("x.p12"))
        assertEquals(SecretScanner.Kind.KEYSTORE_FILE, SecretScanner.checkPath("x.pfx"))
        assertEquals(SecretScanner.Kind.PRIVATE_KEY, SecretScanner.checkPath("deploy.pem"))
        assertEquals(SecretScanner.Kind.CREDENTIAL_FILE, SecretScanner.checkPath("keystore.properties"))
        assertEquals(SecretScanner.Kind.CREDENTIAL_FILE, SecretScanner.checkPath("sub/.env"))
        assertEquals(SecretScanner.Kind.CREDENTIAL_FILE, SecretScanner.checkPath(".git-credentials"))
        assertNull(SecretScanner.checkPath("src/Main.kt"))
        assertNull(SecretScanner.checkPath("keystore-info.md"))
        assertNull(SecretScanner.checkPath("environment.kt"))
    }

    @Test
    fun `pola token dan kunci pribadi dalam isi terdeteksi`() {
        fun hit(text: String): SecretScanner.Kind? {
            val f = tmp.newFile("t-${System.nanoTime()}.txt").also { it.writeText(text) }
            return SecretScanner.checkContent(f)
        }
        assertEquals(SecretScanner.Kind.TOKEN_IN_CONTENT, hit("x = ${GitTestSupport.fakeToken()}"))
        assertEquals(SecretScanner.Kind.TOKEN_IN_CONTENT, hit("github_pat_" + "A".repeat(60)))
        assertEquals(SecretScanner.Kind.TOKEN_IN_CONTENT, hit("-----BEGIN OPENSSH PRIVATE KEY-----"))
        assertEquals(SecretScanner.Kind.TOKEN_IN_CONTENT, hit("AKIAABCDEFGHIJKLMNOP"))
        assertNull(hit("fun main() { println(\"halo\") }"))
        assertNull("ghp_ pendek bukan token", hit("ghp_pendek"))
        assertNull(hit("-----BEGIN CERTIFICATE-----")) // sertifikat publik bukan rahasia
    }

    @Test
    fun `berkas biner dan sangat besar dilewati`() {
        val bin = tmp.newFile("a.bin").also { it.writeBytes(byteArrayOf(0) + GitTestSupport.fakeToken().toByteArray()) }
        assertNull(SecretScanner.checkContent(bin))
        val big = tmp.newFile("big.txt").also { it.writeText(GitTestSupport.fakeToken() + " ".repeat(600 * 1024)) }
        assertNull(SecretScanner.checkContent(big))
        assertNull(SecretScanner.checkContent(File(tmp.root, "tidak-ada")))
    }

    @Test
    fun `hasil pemindaian hanya memuat path dan jenis`() {
        tmp.newFile("Config.kt").writeText(GitTestSupport.fakeToken())
        tmp.newFile("kunci.jks").writeText("x")
        tmp.newFile("aman.kt").writeText("val a = 1")
        val hits = SecretScanner.scan(tmp.root, listOf("Config.kt", "kunci.jks", "aman.kt", "hilang.txt"))
        assertEquals(setOf("Config.kt", "kunci.jks"), hits.map { it.path }.toSet())
        assertFalse(hits.toString().contains(GitTestSupport.fakeToken()))
    }

    // ---------------- GitIgnoreTemplates ----------------

    @Test
    fun `gitignore dibuat bila belum ada`() {
        val n = GitIgnoreTemplates.ensure(tmp.root)
        assertTrue(n > 10)
        val lines = File(tmp.root, ".gitignore").readLines()
        for (r in listOf("*.jks", "*.p12", ".createapp/", "build/", "local.properties", "keystore.properties", ".env")) assertTrue(r, r in lines)
    }

    @Test
    fun `gitignore yang sudah ada hanya ditambah dan tidak ditimpa`() {
        val f = File(tmp.root, ".gitignore")
        f.writeText("# punya saya\nbuild/\nkustom.txt")
        val added = GitIgnoreTemplates.ensure(tmp.root, GitIgnoreTemplates.ESSENTIAL_RULES)
        assertTrue(added > 0)
        val text = f.readText()
        assertTrue(text.startsWith("# punya saya\nbuild/\nkustom.txt\n"))
        assertTrue(text.contains("*.jks") && text.contains(".createapp/"))
        assertEquals("tidak menggandakan 'build/'", 1, text.lines().count { it == "build/" })
        assertEquals("idempotent", 0, GitIgnoreTemplates.ensure(tmp.root, GitIgnoreTemplates.ESSENTIAL_RULES))
        assertEquals(text, f.readText())
    }
}
