package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.git.GitTestSupport.cloneOf
import com.senzaproject.createapp.core.git.GitTestSupport.fail
import com.senzaproject.createapp.core.git.GitTestSupport.identity
import com.senzaproject.createapp.core.git.GitTestSupport.newRemote
import com.senzaproject.createapp.core.git.GitTestSupport.ok
import com.senzaproject.createapp.core.git.GitTestSupport.ops
import com.senzaproject.createapp.core.git.GitTestSupport.other
import com.senzaproject.createapp.core.git.GitTestSupport.write
import java.io.File
import org.eclipse.jgit.api.Git
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val git = ops()

    private fun twoClones(): Triple<File, File, File> {
        val remote = newRemote(tmp.root)
        return Triple(remote, cloneOf(remote, File(tmp.root, "a")), cloneOf(remote, File(tmp.root, "b")))
    }

    // ---------------- clone ----------------

    @Test
    fun `clone menghasilkan repo dengan cabang pelacak dan aturan rahasia`() {
        val remote = newRemote(tmp.root)
        val a = cloneOf(remote, File(tmp.root, "a"))
        val st = ok(git.status(a))
        assertEquals("main", st.branch)
        assertEquals("origin/main", st.upstream)
        assertEquals(0, st.ahead)
        assertEquals(0, st.behind)
        assertEquals("awal", st.head!!.message)
        assertTrue(File(a, "README.md").isFile)
        // Aturan rahasia dan metadata ditambahkan ke .gitignore hasil klon (berkas ini jadi perubahan lokal, bukan hilang).
        assertTrue(File(a, ".gitignore").readText().contains(".createapp/"))
    }

    @Test
    fun `clone ke folder tidak kosong atau url tidak valid ditolak`() {
        val remote = newRemote(tmp.root)
        val busy = File(tmp.root, "busy").also { it.mkdirs() }
        File(busy, "x").writeText("1")
        assertEquals(GitFailure.ALREADY_EXISTS, fail(git.clone(remote.toURI().toString(), busy, null)).reason)
        assertEquals("1", File(busy, "x").readText())
        val strict = GitOps() // tanpa celah uji
        assertEquals(GitFailure.INVALID_URL, fail(strict.clone(remote.toURI().toString(), File(tmp.root, "z"), null)).reason)
        assertEquals(GitFailure.INVALID_URL, fail(strict.clone("https://u:t@github.com/a/b.git", File(tmp.root, "z"), null)).reason)
        assertEquals(GitFailure.INVALID_URL, fail(strict.clone("http://github.com/a/b.git", File(tmp.root, "z"), null)).reason)
        assertFalse(File(tmp.root, "z").exists())
    }

    @Test
    fun `clone gagal membersihkan folder tujuan`() {
        val dest = File(tmp.root, "tujuan")
        val r = git.clone(File(tmp.root, "tidak-ada.git").toURI().toString(), dest, null)
        assertTrue(r is GitResult.Fail)
        assertFalse("folder setengah jadi harus dihapus", dest.exists())
        // Folder kosong yang sudah ada dipertahankan tetapi dikosongkan.
        val empty = File(tmp.root, "kosong").also { it.mkdirs() }
        git.clone(File(tmp.root, "tidak-ada.git").toURI().toString(), empty, null)
        assertTrue(empty.isDirectory)
        assertEquals(0, empty.list()!!.size)
    }

    @Test
    fun `clone dapat dibatalkan dan tidak meninggalkan sisa`() {
        val remote = newRemote(tmp.root)
        // Buat repo agak besar supaya JGit memanggil monitor.
        val seed = File(tmp.root, "seed2")
        Git.cloneRepository().setURI(remote.toURI().toString()).setDirectory(seed).call().use { g ->
            repeat(60) { i -> write(seed, "f$i.txt", "isi $i\n".repeat(200)) }
            g.add().addFilepattern(".").call()
            g.commit().setMessage("banyak").setAuthor("S", "s@e.invalid").setCommitter("S", "s@e.invalid").call()
            g.push().call()
        }
        val dest = File(tmp.root, "dibatalkan")
        val r = git.clone(remote.toURI().toString(), dest, null, isCancelled = { true })
        assertEquals(GitFailure.CANCELLED, fail(r).reason)
        assertFalse(dest.exists())
    }

    @Test
    fun `clone melaporkan kemajuan`() {
        val remote = newRemote(tmp.root)
        val stages = ArrayList<String>()
        ok(git.clone(remote.toURI().toString(), File(tmp.root, "p"), null, onProgress = { stage, _ -> stages.add(stage) }))
        assertTrue(stages.isNotEmpty())
    }

    // ---------------- push dan pull ----------------

    @Test
    fun `push lalu pull antar dua klon`() {
        val (_, a, b) = twoClones()
        write(a, "dari-a.txt", "A")
        ok(git.commit(a, "dari a", identity))
        assertEquals(1, ok(git.status(a)).ahead)
        val pushed = ok(git.push(a, null))
        assertEquals(1, pushed.commitsPushed)
        assertFalse(pushed.upToDate)
        assertEquals(0, ok(git.status(a)).ahead)
        assertEquals(PullKind.FAST_FORWARD, ok(git.pull(b, null)))
        assertEquals("A", File(b, "dari-a.txt").readText())
        assertEquals(PullKind.UP_TO_DATE, ok(git.pull(b, null)))
        assertTrue(ok(git.push(a, null)).upToDate)
    }

    @Test
    fun `push ditolak bila remote punya commit baru dan pull menggabungkan`() {
        val (_, a, b) = twoClones()
        write(b, "b.txt", "B")
        ok(git.commit(b, "dari b", other))
        ok(git.push(b, null))
        write(a, "a.txt", "A")
        ok(git.commit(a, "dari a", identity))
        assertEquals(GitFailure.NON_FAST_FORWARD, fail(git.push(a, null)).reason)
        assertEquals(PullKind.MERGED, ok(git.pull(a, null)))
        assertEquals("B", File(a, "b.txt").readText())
        assertEquals("A", File(a, "a.txt").readText())
        ok(git.push(a, null))
        assertEquals(PullKind.FAST_FORWARD, ok(git.pull(b, null)))
        assertEquals(2, ok(git.log(b)).first().parentCount)
    }

    @Test
    fun `pull dengan konflik berhenti dan melaporkan berkas tanpa menimpa`() {
        val (_, a, b) = twoClones()
        write(b, "app.txt", "baris1\nDARI-B\nbaris3\n")
        ok(git.commit(b, "b", other))
        ok(git.push(b, null))
        write(a, "app.txt", "baris1\nDARI-A\nbaris3\n")
        ok(git.commit(a, "a", identity))
        val r = fail(git.pull(a, null))
        assertEquals(GitFailure.CONFLICTS_UNRESOLVED, r.reason)
        assertEquals(listOf("app.txt"), r.paths)
        val text = File(a, "app.txt").readText()
        assertTrue(text.contains("DARI-A") && text.contains("DARI-B") && text.contains("<<<<<<<"))
        assertEquals(GitFailure.UNFINISHED_MERGE, fail(git.push(a, null)).reason)
        assertEquals(GitFailure.UNFINISHED_MERGE, fail(git.pull(a, null)).reason)

        ok(git.resolve(a, "app.txt", GitOps.Side.THEIRS))
        ok(git.commit(a, git.mergeMessage(a) ?: "merge", identity))
        ok(git.push(a, null))
        assertEquals("baris1\nDARI-B\nbaris3\n", File(a, "app.txt").readText())
        assertEquals(PullKind.FAST_FORWARD, ok(git.pull(b, null)))
    }

    @Test
    fun `pull tidak menimpa perubahan lokal yang belum di-commit`() {
        val (_, a, b) = twoClones()
        write(b, "app.txt", "baris1\nREMOTE\nbaris3\n")
        ok(git.commit(b, "b", other))
        ok(git.push(b, null))
        write(a, "app.txt", "PEKERJAAN-SAYA-BELUM-DISIMPAN\n")
        val r = fail(git.pull(a, null))
        assertEquals(GitFailure.DIRTY_WORKTREE, r.reason)
        assertEquals("PEKERJAAN-SAYA-BELUM-DISIMPAN\n", File(a, "app.txt").readText())
        assertEquals(RepoState.SAFE, ok(git.status(a)).state)
    }

    @Test
    fun `pull tetap berhasil bila perubahan lokal tidak bersinggungan`() {
        val (_, a, b) = twoClones()
        write(b, "baru-dari-b.txt", "B")
        ok(git.commit(b, "b", other))
        ok(git.push(b, null))
        write(a, "README.md", "# lokal belum commit\n")
        assertEquals(PullKind.FAST_FORWARD, ok(git.pull(a, null)))
        assertEquals("# lokal belum commit\n", File(a, "README.md").readText())
    }

    @Test
    fun `push pertama dari repo baru menghubungkan upstream`() {
        val remote = File(tmp.root, "kosong.git")
        Git.init().setBare(true).setDirectory(remote).setInitialBranch("main").call().close()
        val dir = File(tmp.root, "lokal").also { it.mkdirs() }
        ok(git.init(dir))
        ok(git.setRemote(dir, "https://github.com/a/b.git"))
        Git.open(dir).use { g -> g.repository.config.setString("remote", "origin", "url", remote.toURI().toString()); g.repository.config.save() }
        write(dir, "a.txt", "1")
        ok(git.commit(dir, "pertama", identity))
        assertEquals(GitFailure.NO_UPSTREAM, fail(git.pull(dir, null)).reason)
        val out = ok(git.push(dir, null))
        assertEquals("main", out.branch)
        val st = ok(git.status(dir))
        assertEquals("origin/main", st.upstream)
        assertEquals(0, st.ahead)
        Git.open(remote).use { assertNotNull(it.repository.resolve("refs/heads/main")) }
    }

    @Test
    fun `sync melakukan pull lalu push dan berhenti saat konflik`() {
        val (_, a, b) = twoClones()
        write(a, "a.txt", "A")
        ok(git.commit(a, "a", identity))
        val s1 = ok(git.sync(a, null))
        assertEquals(PullKind.UP_TO_DATE, s1.pull)
        assertEquals(1, s1.pushed!!.commitsPushed)
        write(b, "b.txt", "B")
        ok(git.commit(b, "b", other))
        val s2 = ok(git.sync(b, null))
        assertEquals("B punya commit lokal dan A sudah push: riwayat bercabang, jadi digabung", PullKind.MERGED, s2.pull)
        assertTrue(File(b, "a.txt").exists())

        write(a, "app.txt", "baris1\nA2\nbaris3\n")
        ok(git.commit(a, "a2", identity))
        write(b, "app.txt", "baris1\nB2\nbaris3\n")
        ok(git.commit(b, "b2", other))
        ok(git.sync(a, null))
        val conflict = fail(git.sync(b, null))
        assertEquals(GitFailure.CONFLICTS_UNRESOLVED, conflict.reason)
        // Push tidak boleh terjadi saat konflik: remote tetap berisi versi A.
        Git.open(File(tmp.root, "remote.git")).use { g ->
            val blob = g.repository.resolve("refs/heads/main:app.txt")
            assertEquals("baris1\nA2\nbaris3\n", String(g.repository.open(blob).bytes))
        }
    }

    @Test
    fun `checkout cabang remote membuat cabang lokal pelacak`() {
        val (_, a, b) = twoClones()
        ok(git.createBranch(a, "fitur", checkout = true))
        write(a, "f.txt", "F")
        ok(git.commit(a, "fitur", identity))
        Git.open(a).use { g -> g.push().setRemote("origin").add("fitur").call() }
        Git.open(b).use { g -> g.fetch().setRemote("origin").call() }
        assertTrue(ok(git.branches(b)).any { it.name == "origin/fitur" && it.isRemote })
        ok(git.checkout(b, "origin/fitur"))
        val st = ok(git.status(b))
        assertEquals("fitur", st.branch)
        assertEquals("origin/fitur", st.upstream)
        assertTrue(File(b, "f.txt").exists())
    }

    @Test
    fun `push dan pull tanpa token ke github mengembalikan kegagalan terklasifikasi tanpa membocorkan token`() {
        // Tidak ada jaringan yang dipakai: URL dibuat tidak dapat dijangkau; hasil harus terklasifikasi dan bersih dari token.
        val dir = File(tmp.root, "x").also { it.mkdirs() }
        ok(git.init(dir))
        write(dir, "a.txt", "1")
        ok(git.commit(dir, "m", identity))
        ok(git.setRemote(dir, "https://github.invalid/a/b.git")) // host tidak ada (TLD .invalid)
        val token = GitTestSupport.fakeToken()
        val r = fail(git.push(dir, GitAuth(token.toCharArray())))
        assertTrue("alasan: ${r.reason}", r.reason == GitFailure.NETWORK || r.reason == GitFailure.UNEXPECTED || r.reason == GitFailure.AUTH_FAILED)
        assertFalse((r.detail ?: "").contains(token))
    }

    // ---------------- jaringan nyata (dilewati bila offline) ----------------

    private fun online(): Boolean = try {
        java.net.InetAddress.getByName("github.com"); true
    } catch (e: Exception) { false }

    @Test
    fun `clone https publik dari GitHub sungguhan`() {
        assumeTrue("tidak ada jaringan", online())
        val strict = GitOps()
        val dest = File(tmp.root, "hello")
        val r = strict.clone("https://github.com/octocat/Hello-World.git", dest, null)
        assumeTrue("GitHub tidak dapat dijangkau: $r", r is GitResult.Ok)
        val st = ok(strict.status(dest))
        assertTrue(st.hasCommits)
        assertNotNull(st.upstream)
        assertEquals("https://github.com/octocat/Hello-World.git", st.remoteUrl)
    }

    @Test
    fun `clone repo yang tidak ada tanpa token dilaporkan dan folder dibersihkan`() {
        assumeTrue("tidak ada jaringan", online())
        val strict = GitOps()
        val dest = File(tmp.root, "hantu")
        val r = strict.clone("https://github.com/senza-tidak-ada-xyz/repo-tidak-ada-123.git", dest, null)
        assumeTrue("GitHub tidak dapat dijangkau", !(r is GitResult.Fail && r.reason == GitFailure.NETWORK))
        val reason = fail(r).reason
        assertTrue("alasan: $reason", reason == GitFailure.AUTH_REQUIRED || reason == GitFailure.REPO_NOT_FOUND || reason == GitFailure.AUTH_FAILED)
        assertFalse(dest.exists())
    }
}
