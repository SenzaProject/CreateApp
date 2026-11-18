package com.senzaproject.createapp.core.project

import com.senzaproject.createapp.domain.result.AppResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ClonedProjectRegistrarTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun setup(): Pair<ProjectStorage, ClonedProjectRegistrar> {
        val storage = ProjectStorage(File(tmp.root, "projects"))
        return storage to ClonedProjectRegistrar(storage, Dispatchers.IO)
    }

    /** Meniru hasil klon: folder dengan .git dan sebuah berkas. */
    private fun fakeClone(dir: File) {
        File(dir, ".git").mkdirs()
        File(dir, ".git/HEAD").writeText("ref: refs/heads/main\n")
        File(dir, "README.md").writeText("# x\n")
    }

    private fun <T> ok(r: AppResult<T>): T = (r as? AppResult.Success)?.value ?: error("diharapkan sukses: $r")

    @Test
    fun `hasil klon didaftarkan sebagai proyek dengan metadata dan nama unik`() = runBlocking {
        val (storage, registrar) = setup()
        val target = ok(registrar.newCloneTarget())
        assertFalse("target belum dibuat", target.exists())
        assertEquals(storage.root, target.parentFile)
        assertTrue("staging tidak dianggap proyek", target.name.startsWith(ProjectStorage.STAGING_PREFIX))
        target.mkdirs(); fakeClone(target)

        val project = ok(registrar.register(target, "CreateApp"))
        assertEquals("CreateApp", project.name)
        assertFalse(target.exists())
        val dir = storage.projectDir(project.id)
        assertTrue(File(dir, ".git/HEAD").isFile)
        assertTrue(File(dir, "README.md").isFile)
        assertTrue("metadata Create App ada di .createapp", storage.metaFile(dir).isFile)

        // Nama sama -> unik.
        val t2 = ok(registrar.newCloneTarget()); t2.mkdirs(); fakeClone(t2)
        val second = ok(registrar.register(t2, "CreateApp"))
        assertEquals("CreateApp (2)", second.name)
        assertTrue(second.id != project.id)
    }

    @Test
    fun `hasil tanpa git ditolak dan folder sementara dibersihkan`() = runBlocking {
        val (_, registrar) = setup()
        val target = ok(registrar.newCloneTarget())
        target.mkdirs()
        File(target, "x.txt").writeText("x")
        val r = registrar.register(target, "Apa Saja")
        assertTrue(r is AppResult.Failure)
        assertFalse(target.exists())
    }

    @Test
    fun `discard menghapus folder sementara dan aman dipanggil berulang`() = runBlocking {
        val (_, registrar) = setup()
        val target = ok(registrar.newCloneTarget())
        target.mkdirs(); fakeClone(target)
        registrar.discard(target)
        registrar.discard(target)
        assertFalse(target.exists())
    }

    @Test
    fun `nama dengan karakter berbahaya dibersihkan`() = runBlocking {
        val (storage, registrar) = setup()
        val t = ok(registrar.newCloneTarget()); t.mkdirs(); fakeClone(t)
        val project = ok(registrar.register(t, "../../etc/passwd"))
        // Folder tetap di dalam root penyimpanan.
        assertEquals(storage.root.canonicalPath, storage.projectDir(project.id).canonicalFile.parentFile.canonicalPath)
    }
}
