package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.git.GitTestSupport.fail
import com.senzaproject.createapp.core.git.GitTestSupport.identity
import com.senzaproject.createapp.core.git.GitTestSupport.ok
import com.senzaproject.createapp.core.git.GitTestSupport.ops
import com.senzaproject.createapp.core.git.GitTestSupport.write
import java.io.File
import org.eclipse.jgit.api.Git
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GitOpsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val git = ops()

    private fun newRepo(name: String = "repo"): File {
        val dir = File(tmp.root, name).also { it.mkdirs() }
        ok(git.init(dir))
        return dir
    }

    // ---------------- init, status, commit ----------------

    @Test
    fun `init membuat repo dengan cabang main dan gitignore berisi aturan rahasia`() {
        val dir = newRepo()
        assertTrue(File(dir, ".git").isDirectory)
        val ignore = File(dir, ".gitignore").readText()
        for (rule in listOf("*.jks", "*.p12", "keystore.properties", ".createapp/", "build/", ".env")) {
            assertTrue("aturan hilang: $rule", ignore.lines().contains(rule))
        }
        val status = ok(git.status(dir))
        assertEquals("main", status.branch)
        assertFalse(status.hasCommits)
        assertEquals(GitFailure.ALREADY_EXISTS, fail(git.init(dir)).reason)
        assertEquals(GitFailure.NOT_FOUND, fail(git.init(File(tmp.root, "tidak-ada"))).reason)
    }

    @Test
    fun `bukan repo ditolak oleh semua operasi`() {
        val dir = File(tmp.root, "polos").also { it.mkdirs() }
        assertEquals(GitFailure.NOT_A_REPO, fail(git.status(dir)).reason)
        assertEquals(GitFailure.NOT_A_REPO, fail(git.commit(dir, "x", identity)).reason)
        assertEquals(GitFailure.NOT_A_REPO, fail(git.pull(dir, null)).reason)
        assertEquals(GitFailure.NOT_A_REPO, fail(git.branches(dir)).reason)
    }

    @Test
    fun `commit pertama mencatat penulis dan membersihkan status`() {
        val dir = newRepo()
        write(dir, "a.txt", "halo")
        val before = ok(git.status(dir))
        assertTrue(before.changes.any { it.path == "a.txt" && it.kind == ChangeKind.UNTRACKED })
        val commit = ok(git.commit(dir, "  Commit pertama  ", identity))
        assertEquals("Commit pertama", commit.message)
        assertEquals("Senza Tester", commit.authorName)
        assertEquals("tester@example.invalid", commit.authorEmail)
        assertEquals(7, commit.shortId.length)
        val after = ok(git.status(dir))
        assertTrue(after.isClean)
        assertTrue(after.hasCommits)
        assertEquals(commit.id, after.head?.id)
        assertEquals(listOf(commit.id), ok(git.log(dir)).map { it.id })
        // File .gitignore ikut ter-commit pada commit pertama.
        Git.open(dir).use { assertNotNull(it.repository.resolve("HEAD:.gitignore")) }
    }

    @Test
    fun `commit menolak pesan kosong identitas tidak valid dan tanpa perubahan`() {
        val dir = newRepo()
        write(dir, "a.txt", "x")
        assertEquals(GitFailure.EMPTY_MESSAGE, fail(git.commit(dir, "   ", identity)).reason)
        assertEquals(GitFailure.NO_IDENTITY, fail(git.commit(dir, "m", GitIdentity("", "a@b"))).reason)
        assertEquals(GitFailure.NO_IDENTITY, fail(git.commit(dir, "m", GitIdentity("N", "tanpa-at"))).reason)
        assertEquals(GitFailure.NO_IDENTITY, fail(git.commit(dir, "m", GitIdentity("N", "a b@c"))).reason)
        ok(git.commit(dir, "m", identity))
        assertEquals(GitFailure.NOTHING_TO_COMMIT, fail(git.commit(dir, "lagi", identity)).reason)
    }

    @Test
    fun `commit menyertakan berkas baru diubah dan dihapus sekaligus`() {
        val dir = newRepo()
        write(dir, "ubah.txt", "lama")
        write(dir, "hapus.txt", "bye")
        ok(git.commit(dir, "dasar", identity))
        write(dir, "ubah.txt", "baru")
        File(dir, "hapus.txt").delete()
        write(dir, "dir/baru.txt", "n")
        val st = ok(git.status(dir))
        assertEquals(setOf(ChangeKind.MODIFIED, ChangeKind.DELETED, ChangeKind.UNTRACKED), st.changes.map { it.kind }.toSet())
        ok(git.commit(dir, "semua", identity))
        assertTrue(ok(git.status(dir)).isClean)
        Git.open(dir).use { g ->
            assertNull("hapus.txt harus hilang dari HEAD", g.repository.resolve("HEAD:hapus.txt"))
            assertNotNull(g.repository.resolve("HEAD:dir/baru.txt"))
        }
    }

    @Test
    fun `commit sebagian hanya memasukkan berkas yang dipilih`() {
        val dir = newRepo()
        write(dir, "a.txt", "a")
        ok(git.commit(dir, "dasar", identity))
        write(dir, "a.txt", "a2")
        write(dir, "b.txt", "b")
        ok(git.commit(dir, "hanya a", identity, paths = listOf("a.txt")))
        val st = ok(git.status(dir))
        assertEquals(listOf("b.txt"), st.changes.map { it.path })
        assertEquals(GitFailure.INVALID_PARAMS, fail(git.commit(dir, "x", identity, paths = listOf("../luar"))).reason)
    }

    @Test
    fun `berkas yang di-ignore tidak ikut commit`() {
        val dir = newRepo()
        write(dir, "build/out.bin", "x")
        write(dir, ".createapp/project.properties", "name=x")
        write(dir, "src.kt", "fun main() {}")
        ok(git.commit(dir, "m", identity))
        Git.open(dir).use { g ->
            assertNull(g.repository.resolve("HEAD:build/out.bin"))
            assertNull(g.repository.resolve("HEAD:.createapp/project.properties"))
            assertNotNull(g.repository.resolve("HEAD:src.kt"))
        }
    }

    // ---------------- Rahasia ----------------

    @Test
    fun `commit diblokir bila ada keystore atau token dan tidak ada yang di-stage`() {
        val dir = newRepo()
        write(dir, "ok.kt", "fun a() {}")
        write(dir, "rilis.p12", "bukan-isi-sungguhan")
        write(dir, "Config.kt", "val token = \"" + GitTestSupport.fakeToken() + "\"")
        // .gitignore bawaan mengabaikan *.p12, jadi p12 tidak tampak sebagai kandidat; hapus aturannya untuk menguji nama berkas.
        File(dir, ".gitignore").writeText("")
        val r = fail(git.commit(dir, "m", identity))
        assertEquals(GitFailure.SECRETS_DETECTED, r.reason)
        assertEquals(setOf("rilis.p12", "Config.kt"), r.paths.toSet())
        assertFalse("nilai token tidak boleh muncul di pesan", (r.detail ?: "").contains(GitTestSupport.fakeToken()))
        Git.open(dir).use { g ->
            assertNull("belum ada commit", g.repository.resolve("HEAD"))
            assertTrue("tidak ada yang ter-stage", g.status().call().let { it.added.isEmpty() && it.changed.isEmpty() })
        }
    }

    @Test
    fun `setelah rahasia dihapus commit berhasil`() {
        val dir = newRepo()
        write(dir, "ok.kt", "fun a() {}")
        File(dir, ".gitignore").writeText("")
        write(dir, "kunci.jks", "x")
        assertEquals(GitFailure.SECRETS_DETECTED, fail(git.commit(dir, "m", identity)).reason)
        File(dir, "kunci.jks").delete()
        ok(git.commit(dir, "m", identity))
    }

    @Test
    fun `kunci pribadi di dalam isi berkas terdeteksi`() {
        val dir = newRepo()
        write(dir, "catatan.txt", "-----BEGIN RSA PRIVATE KEY-----\nabc\n")
        assertEquals(GitFailure.SECRETS_DETECTED, fail(git.commit(dir, "m", identity)).reason)
    }

    // ---------------- Diff dan membuang perubahan ----------------

    @Test
    fun `diff menampilkan perubahan berkas dan berkas baru`() {
        val dir = newRepo()
        write(dir, "a.txt", "satu\ndua\n")
        ok(git.commit(dir, "m", identity))
        write(dir, "a.txt", "satu\nDUA\n")
        write(dir, "baru.txt", "isi baru\n")
        val d1 = ok(git.diff(dir, "a.txt"))
        assertTrue(d1, d1.contains("-dua") && d1.contains("+DUA"))
        val d2 = ok(git.diff(dir, "baru.txt"))
        assertTrue(d2, d2.contains("+isi baru"))
        assertEquals(GitFailure.INVALID_PARAMS, fail(git.diff(dir, "../x")).reason)
        assertEquals(GitFailure.INVALID_PARAMS, fail(git.diff(dir, ".git/config")).reason)
    }

    @Test
    fun `diff yang sangat besar dipotong`() {
        val dir = newRepo()
        write(dir, "besar.txt", "x\n")
        ok(git.commit(dir, "m", identity))
        write(dir, "besar.txt", "baris panjang yang berulang\n".repeat(20_000))
        val d = ok(git.diff(dir, "besar.txt", maxChars = 5_000))
        assertTrue(d.length < 5_100)
        assertTrue(d.endsWith("(dipotong)"))
    }

    @Test
    fun `discard mengembalikan berkas terlacak dan menghapus berkas baru`() {
        val dir = newRepo()
        write(dir, "a.txt", "asli")
        write(dir, "b.txt", "asli-b")
        ok(git.commit(dir, "m", identity))
        write(dir, "a.txt", "RUSAK")
        File(dir, "b.txt").delete()
        write(dir, "baru.txt", "n")
        assertEquals(3, ok(git.discard(dir, listOf("a.txt", "b.txt", "baru.txt"))))
        assertEquals("asli", File(dir, "a.txt").readText())
        assertEquals("asli-b", File(dir, "b.txt").readText())
        assertFalse(File(dir, "baru.txt").exists())
        assertTrue(ok(git.status(dir)).isClean)
        assertEquals(GitFailure.INVALID_PARAMS, fail(git.discard(dir, listOf("../../etc/passwd"))).reason)
        assertEquals(GitFailure.INVALID_PARAMS, fail(git.discard(dir, listOf(".git/HEAD"))).reason)
    }

    @Test
    fun `discard perubahan yang sudah di-stage juga mengembalikan ke HEAD`() {
        val dir = newRepo()
        write(dir, "a.txt", "asli")
        ok(git.commit(dir, "m", identity))
        write(dir, "a.txt", "diubah")
        Git.open(dir).use { it.add().addFilepattern("a.txt").call() }
        ok(git.discard(dir, listOf("a.txt")))
        assertEquals("asli", File(dir, "a.txt").readText())
        assertTrue(ok(git.status(dir)).isClean)
    }

    // ---------------- Remote ----------------

    @Test
    fun `setRemote hanya menerima https tanpa kredensial`() {
        val dir = newRepo()
        assertEquals("https://github.com/SenzaProject/CreateApp.git", ok(git.setRemote(dir, "https://github.com/SenzaProject/CreateApp")))
        assertEquals("https://github.com/SenzaProject/CreateApp.git", ok(git.status(dir)).remoteUrl)
        for (bad in listOf("http://github.com/a/b", "https://user:tok@github.com/a/b.git", "git@github.com:a/b.git", "file:///etc", "ftp://x/y", "https://github.com/a", "")) {
            assertEquals("harus ditolak: $bad", GitFailure.INVALID_URL, fail(git.setRemote(dir, bad)).reason)
        }
    }

    @Test
    fun `url remote berkredensial yang sudah terlanjur ada dilaporkan dan disamarkan serta ditolak untuk push dan pull`() {
        val dir = newRepo()
        write(dir, "a.txt", "x")
        ok(git.commit(dir, "m", identity))
        Git.open(dir).use { g ->
            g.repository.config.setString("remote", "origin", "url", "https://pengguna:${GitTestSupport.fakeToken()}@github.com/a/b.git")
            g.repository.config.save()
        }
        val st = ok(git.status(dir))
        assertTrue(st.remoteHasCredentials)
        assertFalse("token tidak boleh tampil", (st.remoteUrl ?: "").contains(GitTestSupport.fakeToken()))
        assertEquals("https://github.com/a/b.git", st.remoteUrl)
        assertEquals(GitFailure.INVALID_URL, fail(git.push(dir, GitAuth("x".repeat(30).toCharArray()))).reason)
        assertEquals(GitFailure.INVALID_URL, fail(git.pull(dir, null)).reason)
    }

    @Test
    fun `token hanya diberikan untuk https github com`() {
        val auth = GitAuth("t".repeat(30).toCharArray())
        assertNotNull(git.credentialsFor("https://github.com/a/b.git", auth))
        assertNull(git.credentialsFor("https://gitlab.com/a/b.git", auth))
        assertNull(git.credentialsFor("https://github.com.evil.example/a/b.git", auth))
        assertNull(git.credentialsFor("https://evil.example/github.com/a/b.git", auth))
        assertNull(git.credentialsFor("http://github.com/a/b.git", auth))
        assertNull(git.credentialsFor("file:///tmp/x", auth))
        assertNull(git.credentialsFor("https://github.com/a/b.git", null))
        assertEquals("GitAuth(***)", auth.toString())
        auth.wipe()
        assertTrue(auth.token().all { it == '\u0000' })
    }

    @Test
    fun `pull dan push tanpa remote ditolak dengan jelas`() {
        val dir = newRepo()
        write(dir, "a.txt", "x")
        ok(git.commit(dir, "m", identity))
        assertEquals(GitFailure.NO_REMOTE, fail(git.pull(dir, null)).reason)
        assertEquals(GitFailure.NO_REMOTE, fail(git.push(dir, null)).reason)
    }

    // ---------------- Cabang ----------------

    @Test
    fun `membuat berpindah dan menghapus cabang`() {
        val dir = newRepo()
        write(dir, "a.txt", "1")
        ok(git.commit(dir, "m", identity))
        ok(git.createBranch(dir, "fitur/login", checkout = true))
        assertEquals("fitur/login", ok(git.status(dir)).branch)
        ok(git.checkout(dir, "main"))
        val names = ok(git.branches(dir))
        assertEquals(listOf("main", "fitur/login"), names.map { it.name })
        assertTrue(names.first { it.name == "main" }.isCurrent)
        assertEquals(GitFailure.CURRENT_BRANCH, fail(git.deleteBranch(dir, "main", false)).reason)
        ok(git.deleteBranch(dir, "fitur/login", false))
        assertEquals(listOf("main"), ok(git.branches(dir)).map { it.name })
        assertEquals(GitFailure.NOT_FOUND, fail(git.deleteBranch(dir, "tidak-ada", false)).reason)
        assertEquals(GitFailure.NOT_FOUND, fail(git.checkout(dir, "tidak-ada")).reason)
    }

    @Test
    fun `nama cabang tidak valid ditolak`() {
        val dir = newRepo()
        write(dir, "a.txt", "1")
        ok(git.commit(dir, "m", identity))
        for (bad in listOf("", "a b", "-x", "a..b", "a~b", "a^b", "a:b", "a?b", "x.lock", "/x", "a//b", "@{x}", "a\\b")) {
            assertEquals("harus ditolak: '$bad'", GitFailure.INVALID_NAME, fail(git.createBranch(dir, bad, false)).reason)
        }
        ok(git.createBranch(dir, "ok-1", false))
        assertEquals(GitFailure.ALREADY_EXISTS, fail(git.createBranch(dir, "ok-1", false)).reason)
    }

    @Test
    fun `membuat cabang sebelum ada commit ditolak`() {
        val dir = newRepo()
        assertEquals(GitFailure.NO_COMMITS, fail(git.createBranch(dir, "x", false)).reason)
    }

    @Test
    fun `cabang belum merge tidak terhapus tanpa force`() {
        val dir = newRepo()
        write(dir, "a.txt", "1")
        ok(git.commit(dir, "m", identity))
        ok(git.createBranch(dir, "kerja", checkout = true))
        write(dir, "b.txt", "2")
        ok(git.commit(dir, "di kerja", identity))
        ok(git.checkout(dir, "main"))
        assertEquals(GitFailure.UNMERGED, fail(git.deleteBranch(dir, "kerja", false)).reason)
        assertTrue(ok(git.branches(dir)).any { it.name == "kerja" })
        ok(git.deleteBranch(dir, "kerja", true))
        assertFalse(ok(git.branches(dir)).any { it.name == "kerja" })
    }

    @Test
    fun `pindah cabang ditolak bila akan menimpa perubahan lokal dan perubahan tetap utuh`() {
        val dir = newRepo()
        write(dir, "a.txt", "main-versi")
        ok(git.commit(dir, "m", identity))
        ok(git.createBranch(dir, "lain", checkout = true))
        write(dir, "a.txt", "lain-versi")
        ok(git.commit(dir, "lain", identity))
        ok(git.checkout(dir, "main"))
        write(dir, "a.txt", "PEKERJAAN-SAYA-BELUM-DISIMPAN")
        val r = fail(git.checkout(dir, "lain"))
        assertEquals(GitFailure.DIRTY_WORKTREE, r.reason)
        assertEquals(listOf("a.txt"), r.paths)
        assertEquals("PEKERJAAN-SAYA-BELUM-DISIMPAN", File(dir, "a.txt").readText())
        assertEquals("main", ok(git.status(dir)).branch)
    }

    @Test
    fun `merge fast-forward merge sungguhan dan konflik`() {
        val dir = newRepo()
        write(dir, "a.txt", "1\n2\n3\n")
        ok(git.commit(dir, "dasar", identity))
        // fast-forward
        ok(git.createBranch(dir, "ff", checkout = true))
        write(dir, "ff.txt", "ff")
        ok(git.commit(dir, "ff", identity))
        ok(git.checkout(dir, "main"))
        assertEquals(MergeKind.FAST_FORWARD, ok(git.merge(dir, "ff")))
        assertTrue(File(dir, "ff.txt").exists())
        assertEquals(MergeKind.UP_TO_DATE, ok(git.merge(dir, "ff")))
        // merge sungguhan (dua sisi mengubah berkas berbeda)
        ok(git.createBranch(dir, "dua", checkout = true))
        write(dir, "dua.txt", "dua")
        ok(git.commit(dir, "dua", identity))
        ok(git.checkout(dir, "main"))
        write(dir, "main.txt", "main")
        ok(git.commit(dir, "main", identity))
        assertEquals(MergeKind.MERGED, ok(git.merge(dir, "dua")))
        assertEquals(2, ok(git.status(dir)).head!!.parentCount)
        assertEquals(GitFailure.CURRENT_BRANCH, fail(git.merge(dir, "main")).reason)
        assertEquals(GitFailure.NOT_FOUND, fail(git.merge(dir, "tidak-ada")).reason)
    }

    @Test
    fun `konflik merge ditampilkan dengan penanda dan tidak ditimpa diam-diam`() {
        val dir = newRepo()
        write(dir, "a.txt", "1\n2\n3\n")
        ok(git.commit(dir, "dasar", identity))
        ok(git.createBranch(dir, "x", checkout = true))
        write(dir, "a.txt", "1\nDARI-X\n3\n")
        ok(git.commit(dir, "x", identity))
        ok(git.checkout(dir, "main"))
        write(dir, "a.txt", "1\nDARI-MAIN\n3\n")
        ok(git.commit(dir, "main", identity))

        val r = fail(git.merge(dir, "x"))
        assertEquals(GitFailure.CONFLICTS_UNRESOLVED, r.reason)
        assertEquals(listOf("a.txt"), r.paths)
        val content = File(dir, "a.txt").readText()
        assertTrue(content, content.contains("<<<<<<< ") && content.contains("DARI-MAIN") && content.contains("DARI-X") && content.contains(">>>>>>>"))
        val st = ok(git.status(dir))
        assertEquals(RepoState.MERGING, st.state)
        assertEquals(listOf("a.txt"), st.conflicts)
        assertEquals(ChangeKind.CONFLICT, st.changes.first().kind)

        // Operasi lain diblokir selama merge belum selesai.
        assertEquals(GitFailure.CONFLICTS_UNRESOLVED, fail(git.commit(dir, "paksa", identity)).reason)
        assertEquals(GitFailure.UNFINISHED_MERGE, fail(git.merge(dir, "x")).reason)
        assertEquals(GitFailure.UNFINISHED_MERGE, fail(git.checkout(dir, "x")).reason)
        assertEquals(GitFailure.CONFLICTS_UNRESOLVED, fail(git.discard(dir, listOf("a.txt"))).reason)
        assertEquals(GitFailure.MARKERS_REMAIN, fail(git.markResolved(dir, "a.txt")).reason)
        assertNotNull(git.mergeMessage(dir))
    }

    @Test
    fun `konflik diselesaikan dengan memilih sisi lalu commit membuat merge commit`() {
        for ((side, expected) in listOf(GitOps.Side.OURS to "DARI-MAIN", GitOps.Side.THEIRS to "DARI-X")) {
            val dir = newRepo("repo-$side")
            write(dir, "a.txt", "1\n2\n3\n")
            ok(git.commit(dir, "dasar", identity))
            ok(git.createBranch(dir, "x", checkout = true))
            write(dir, "a.txt", "1\nDARI-X\n3\n")
            ok(git.commit(dir, "x", identity))
            ok(git.checkout(dir, "main"))
            write(dir, "a.txt", "1\nDARI-MAIN\n3\n")
            ok(git.commit(dir, "main", identity))
            fail(git.merge(dir, "x"))

            ok(git.resolve(dir, "a.txt", side))
            assertEquals("1\n$expected\n3\n", File(dir, "a.txt").readText())
            assertTrue(ok(git.status(dir)).conflicts.isEmpty())
            assertEquals(RepoState.MERGING_RESOLVED, ok(git.status(dir)).state)
            val commit = ok(git.commit(dir, git.mergeMessage(dir) ?: "merge", identity))
            assertEquals(2, commit.parentCount)
            assertEquals(RepoState.SAFE, ok(git.status(dir)).state)
        }
    }

    @Test
    fun `konflik diselesaikan manual setelah penanda dihapus`() {
        val dir = newRepo()
        write(dir, "a.txt", "1\n2\n3\n")
        ok(git.commit(dir, "dasar", identity))
        ok(git.createBranch(dir, "x", checkout = true))
        write(dir, "a.txt", "1\nDARI-X\n3\n")
        ok(git.commit(dir, "x", identity))
        ok(git.checkout(dir, "main"))
        write(dir, "a.txt", "1\nDARI-MAIN\n3\n")
        ok(git.commit(dir, "main", identity))
        fail(git.merge(dir, "x"))
        write(dir, "a.txt", "1\nGABUNGAN\n3\n")
        ok(git.markResolved(dir, "a.txt"))
        ok(git.commit(dir, "selesai manual", identity))
        assertEquals("1\nGABUNGAN\n3\n", File(dir, "a.txt").readText())
        assertEquals(GitFailure.NOT_FOUND, fail(git.markResolved(dir, "a.txt")).reason)
        assertEquals(GitFailure.NOT_FOUND, fail(git.resolve(dir, "a.txt", GitOps.Side.OURS)).reason)
    }

    @Test
    fun `batalkan merge mengembalikan ke keadaan sebelum merge`() {
        val dir = newRepo()
        write(dir, "a.txt", "1\n2\n3\n")
        ok(git.commit(dir, "dasar", identity))
        ok(git.createBranch(dir, "x", checkout = true))
        write(dir, "a.txt", "1\nDARI-X\n3\n")
        ok(git.commit(dir, "x", identity))
        ok(git.checkout(dir, "main"))
        write(dir, "a.txt", "1\nDARI-MAIN\n3\n")
        val mainHead = ok(git.commit(dir, "main", identity))
        fail(git.merge(dir, "x"))
        assertEquals(GitFailure.NOT_MERGING, fail(git.abortMerge(newRepo("lain"))).reason)
        ok(git.abortMerge(dir))
        assertEquals("1\nDARI-MAIN\n3\n", File(dir, "a.txt").readText())
        val st = ok(git.status(dir))
        assertEquals(RepoState.SAFE, st.state)
        assertTrue(st.isClean)
        assertEquals(mainHead.id, st.head!!.id)
        assertNull(git.mergeMessage(dir)?.takeIf { it.isNotBlank() })
    }

    @Test
    fun `cleanRelative menolak path berbahaya`() {
        assertEquals("a/b.txt", git.cleanRelative("a/b.txt"))
        assertEquals("a/b.txt", git.cleanRelative("/a/b.txt"))
        assertEquals("a/b.txt", git.cleanRelative("a\\b.txt"))
        for (bad in listOf("", "..", "../x", "a/../b", "a//b", "./a", ".git", ".git/config", ".GIT/x", "a\u0000b")) {
            assertNull("harus ditolak: '$bad'", git.cleanRelative(bad))
        }
    }
}
