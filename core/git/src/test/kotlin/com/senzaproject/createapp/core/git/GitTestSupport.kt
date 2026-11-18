package com.senzaproject.createapp.core.git

import java.io.File
import org.eclipse.jgit.api.Git

/** Pembantu tes: repo bare lokal sebagai "GitHub", dan klon kerja di atasnya. */
object GitTestSupport {
    val identity = GitIdentity("Senza Tester", "tester@example.invalid")
    val other = GitIdentity("Orang Lain", "lain@example.invalid")

    fun ops() = GitOps(allowFileRemotes = true)

    /** Repo bare dengan satu commit awal di cabang main (supaya klon langsung punya HEAD). */
    fun newRemote(root: File, name: String = "remote.git"): File {
        val bare = File(root, name)
        Git.init().setBare(true).setDirectory(bare).setInitialBranch("main").call().close()
        val seed = File(root, "seed-$name")
        Git.cloneRepository().setURI(bare.toURI().toString()).setDirectory(seed).call().use { git ->
            // Klon dari repo kosong memakai cabang bawaan JGit; arahkan HEAD ke main sebelum commit pertama.
            git.repository.updateRef("HEAD").link("refs/heads/main")
            File(seed, "README.md").writeText("# Proyek\n")
            File(seed, "app.txt").writeText("baris1\nbaris2\nbaris3\n")
            git.add().addFilepattern(".").call()
            git.commit().setMessage("awal").setAuthor("Seed", "seed@example.invalid").setCommitter("Seed", "seed@example.invalid").call()
            git.push().call()
        }
        seed.deleteRecursively()
        return bare
    }

    fun cloneOf(remote: File, dir: File): File {
        val r = ops().clone(remote.toURI().toString(), dir, null)
        check(r is GitResult.Ok) { "clone gagal: $r" }
        return dir
    }

    fun write(dir: File, path: String, text: String) {
        val f = File(dir, path)
        f.parentFile.mkdirs()
        f.writeText(text)
    }

    fun <T> ok(result: GitResult<T>): T {
        check(result is GitResult.Ok) { "diharapkan Ok tetapi: $result" }
        return result.value
    }

    fun fail(result: GitResult<*>): GitResult.Fail {
        check(result is GitResult.Fail) { "diharapkan Fail tetapi: $result" }
        return result
    }

    /** Token palsu berbentuk token GitHub (bukan token sungguhan). */
    fun fakeToken(): String = "ghp_" + "A1b2C3d4E5".repeat(4).take(36)
}
