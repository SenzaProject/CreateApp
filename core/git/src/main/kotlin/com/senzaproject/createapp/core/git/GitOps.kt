package com.senzaproject.createapp.core.git

import com.senzaproject.createapp.core.signing.scrubSecrets
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.UnknownHostException
import org.eclipse.jgit.api.CheckoutCommand
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeCommand
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.api.errors.CheckoutConflictException
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.api.errors.InvalidRemoteException
import org.eclipse.jgit.api.errors.NoHeadException
import org.eclipse.jgit.api.errors.NotMergedException
import org.eclipse.jgit.api.errors.RefNotFoundException
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.errors.NoRemoteRepositoryException
import org.eclipse.jgit.lib.BranchTrackingStatus
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import org.eclipse.jgit.treewalk.EmptyTreeIterator
import org.eclipse.jgit.treewalk.FileTreeIterator
import org.eclipse.jgit.treewalk.filter.PathFilter

/**
 * Operasi Git di atas JGit. Semua fungsi memblokir: panggil dari thread latar belakang.
 *
 * Prinsip keamanan:
 * - Token hanya dipasang untuk remote `https://github.com` (lihat [GitHubUrls.mayReceiveToken]).
 * - Tidak ada operasi yang menimpa perubahan lokal diam-diam: checkout/merge/pull yang akan menimpa berkas
 *   ditolak (DIRTY_WORKTREE); konflik ditinggalkan di working tree dengan penanda standar dan dilaporkan.
 * - Tidak ada push paksa (force) dan tidak ada rebase.
 * - Commit diblokir bila ada berkas rahasia atau token di dalamnya ([SecretScanner]).
 */
class GitOps(
    private val clock: () -> Long = System::currentTimeMillis,
    /** Hanya untuk tes: mengizinkan remote `file://` (repo bare lokal). Aplikasi tidak pernah mengaktifkannya. */
    private val allowFileRemotes: Boolean = false,
) {

    // ---------------- Inisialisasi & klon ----------------

    /** `git init` (cabang awal `main`) dan menjamin .gitignore berisi aturan rahasia. */
    fun init(dir: File): GitResult<Unit> {
        if (!dir.isDirectory) return GitResult.Fail(GitFailure.NOT_FOUND, "Folder tidak ditemukan")
        if (File(dir, ".git").exists()) return GitResult.Fail(GitFailure.ALREADY_EXISTS, "Sudah berupa repository Git")
        return guard(null) {
            Git.init().setDirectory(dir).setInitialBranch("main").call().close()
            GitIgnoreTemplates.ensure(dir)
            GitResult.Ok(Unit)
        }
    }

    /**
     * Mengklon [url] ke [dir] (harus belum ada atau kosong). [onProgress] menerima (tahap, persen 0..100 atau -1).
     * [isCancelled] diperiksa berkala; bila true klon dihentikan dan folder dibersihkan.
     */
    fun clone(
        url: String,
        dir: File,
        auth: GitAuth?,
        isCancelled: () -> Boolean = { false },
        onProgress: (String, Int) -> Unit = { _, _ -> },
    ): GitResult<Unit> {
        val parsed = GitHubUrls.parse(url)
            ?: (if (allowFileRemotes && url.startsWith("file:")) GitHubUrls.Parsed("", null, null, url) else null)
            ?: return GitResult.Fail(GitFailure.INVALID_URL, "URL harus https dan tanpa kredensial")
        if (dir.exists() && (!dir.isDirectory || dir.list()?.isNotEmpty() == true)) {
            return GitResult.Fail(GitFailure.ALREADY_EXISTS, "Folder tujuan tidak kosong")
        }
        val created = !dir.exists()
        val result = guard(auth) {
            val command = Git.cloneRepository().setURI(parsed.normalized).setDirectory(dir)
                .setProgressMonitor(Monitor(isCancelled, onProgress))
            credentialsFor(parsed.normalized, auth)?.let { command.setCredentialsProvider(it) }
            command.call().close()
            GitIgnoreTemplates.ensure(dir, GitIgnoreTemplates.ESSENTIAL_RULES).let { /* hanya menambah aturan rahasia bila belum ada */ }
            GitResult.Ok(Unit)
        }
        if (result is GitResult.Fail) {
            // Jangan tinggalkan klon setengah jadi.
            if (created) dir.deleteRecursively() else dir.listFiles()?.forEach { it.deleteRecursively() }
            // Pembatalan oleh pengguna dilaporkan sebagai CANCELLED apa pun bentuk galat yang dilempar JGit.
            if (isCancelled()) return GitResult.Fail(GitFailure.CANCELLED, "Dibatalkan")
        }
        return result
    }

    // ---------------- Status, riwayat, diff ----------------

    fun status(dir: File): GitResult<RepoStatus> = withRepo(dir, null) { git ->
        val repo = git.repository
        val st = git.status().call()
        val headId = repo.resolve(Constants.HEAD)
        val head = headId?.let { id -> RevWalk(repo).use { walk -> toInfo(walk.parseCommit(id)) } }
        val fullBranch = repo.fullBranch
        val detached = fullBranch == null || !fullBranch.startsWith(Constants.R_HEADS)
        val branch = if (detached) (head?.shortId ?: "-") else repo.branch
        val tracking = if (detached) null else BranchTrackingStatus.of(repo, repo.branch)
        val conflicts = st.conflicting.sorted()

        val changes = LinkedHashMap<String, FileChange>()
        fun put(path: String, kind: ChangeKind, staged: Boolean) {
            if (path in conflicts) return
            val existing = changes[path]
            // Satu entri per berkas: perubahan yang belum di-stage ditampilkan lebih dulu agar tidak terlewat.
            if (existing == null || (existing.staged && !staged)) changes[path] = FileChange(path, kind, staged)
        }
        st.added.forEach { put(it, ChangeKind.ADDED, true) }
        st.changed.forEach { put(it, ChangeKind.MODIFIED, true) }
        st.removed.forEach { put(it, ChangeKind.DELETED, true) }
        st.modified.forEach { put(it, ChangeKind.MODIFIED, false) }
        st.missing.forEach { put(it, ChangeKind.DELETED, false) }
        st.untracked.forEach { put(it, ChangeKind.UNTRACKED, false) }
        for (c in conflicts) changes[c] = FileChange(c, ChangeKind.CONFLICT, false)

        val remoteUrl = repo.config.getString("remote", "origin", "url")
        GitResult.Ok(
            RepoStatus(
                branch = branch,
                detached = detached,
                hasCommits = headId != null,
                head = head,
                upstream = tracking?.remoteTrackingBranch?.removePrefix(Constants.R_REMOTES),
                ahead = tracking?.aheadCount ?: 0,
                behind = tracking?.behindCount ?: 0,
                changes = changes.values.sortedWith(compareBy({ it.kind != ChangeKind.CONFLICT }, { it.path })),
                conflicts = conflicts,
                state = mapState(repo.repositoryState),
                remoteUrl = remoteUrl?.let { GitHubUrls.redact(it) },
                remoteHasCredentials = remoteUrl?.let { GitHubUrls.hasEmbeddedCredentials(it) } ?: false,
            ),
        )
    }

    fun log(dir: File, max: Int = 30): GitResult<List<CommitInfo>> = withRepo(dir, null) { git ->
        if (git.repository.resolve(Constants.HEAD) == null) return@withRepo GitResult.Ok(emptyList())
        GitResult.Ok(git.log().setMaxCount(max.coerceIn(1, 500)).call().map { toInfo(it) })
    }

    /** Diff berkas terhadap HEAD (termasuk berkas baru). Dipotong bila lebih dari [maxChars]. */
    fun diff(dir: File, path: String, maxChars: Int = 200_000): GitResult<String> = withRepo(dir, null) { git ->
        val clean = cleanRelative(path) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "Path tidak valid")
        val repo = git.repository
        val out = ByteArrayOutputStream()
        DiffFormatter(out).use { formatter ->
            formatter.setRepository(repo)
            formatter.pathFilter = PathFilter.create(clean)
            val headTree = repo.resolve("HEAD^{tree}")
            val oldTree = if (headTree != null) CanonicalTreeParser().also { it.reset(repo.newObjectReader(), headTree) } else EmptyTreeIterator()
            formatter.format(formatter.scan(oldTree, FileTreeIterator(repo)))
        }
        val text = String(out.toByteArray(), Charsets.UTF_8)
        GitResult.Ok(if (text.length > maxChars) text.take(maxChars) + "\n… (dipotong)" else text)
    }

    // ---------------- Commit ----------------

    /**
     * Commit. [paths] null = semua perubahan (termasuk berkas baru dan yang dihapus, mengikuti .gitignore).
     * Gagal bila: pesan kosong, identitas kosong, konflik belum selesai, tidak ada perubahan, atau terdeteksi rahasia.
     */
    fun commit(dir: File, message: String, identity: GitIdentity, paths: List<String>? = null): GitResult<CommitInfo> = withRepo(dir, null) { git ->
        val text = message.trim()
        if (text.isEmpty()) return@withRepo GitResult.Fail(GitFailure.EMPTY_MESSAGE, "Pesan commit wajib diisi")
        if (identity.name.isBlank() || !identity.email.contains('@') || identity.email.any { it.isWhitespace() }) {
            return@withRepo GitResult.Fail(GitFailure.NO_IDENTITY, "Nama dan email penulis commit wajib diisi")
        }
        val before = git.status().call()
        if (before.conflicting.isNotEmpty()) {
            return@withRepo GitResult.Fail(GitFailure.CONFLICTS_UNRESOLVED, "Selesaikan konflik dulu", before.conflicting.sorted())
        }

        val selected: List<String>? = paths?.map { cleanRelative(it) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "Path tidak valid") }
        val candidates = (before.untracked + before.modified + before.added + before.changed).toSortedSet()
            .filter { selected == null || it in selected }
        // Pemeriksaan rahasia SEBELUM apa pun di-stage, supaya indeks tidak pernah memuat rahasia dari operasi ini.
        val hits = SecretScanner.scan(dir, candidates)
        if (hits.isNotEmpty()) {
            return@withRepo GitResult.Fail(
                GitFailure.SECRETS_DETECTED,
                hits.joinToString(", ") { it.kind.name },
                hits.map { it.path },
            )
        }

        if (selected == null) {
            git.add().addFilepattern(".").call()
            git.add().setUpdate(true).addFilepattern(".").call() // stage penghapusan berkas terlacak
        } else {
            for (p in selected) {
                if (File(dir, p).exists()) git.add().addFilepattern(p).call() else git.rm().addFilepattern(p).call()
            }
        }
        val after = git.status().call()
        val merging = git.repository.repositoryState == RepositoryState.MERGING_RESOLVED
        if (after.added.isEmpty() && after.changed.isEmpty() && after.removed.isEmpty() && !merging) {
            return@withRepo GitResult.Fail(GitFailure.NOTHING_TO_COMMIT, "Tidak ada perubahan untuk di-commit")
        }
        val who = PersonIdent(identity.name.trim(), identity.email.trim(), clock(), 0)
        val commit = git.commit().setMessage(text).setAuthor(who).setCommitter(who).call()
        GitResult.Ok(toInfo(commit))
    }

    /** Pesan bawaan untuk commit penyelesaian merge (dari MERGE_MSG), atau null. */
    fun mergeMessage(dir: File): String? = (withRepo(dir, null) { git -> GitResult.Ok(git.repository.readMergeCommitMsg()) } as? GitResult.Ok)?.value?.trim()

    // ---------------- Cabang ----------------

    fun branches(dir: File): GitResult<List<BranchInfo>> = withRepo(dir, null) { git ->
        val repo = git.repository
        val current = if (repo.fullBranch?.startsWith(Constants.R_HEADS) == true) repo.branch else null
        val list = git.branchList().setListMode(org.eclipse.jgit.api.ListBranchCommand.ListMode.ALL).call()
        val result = list.mapNotNull { ref ->
            val name = ref.name
            when {
                name.startsWith(Constants.R_HEADS) -> BranchInfo(name.removePrefix(Constants.R_HEADS), name.removePrefix(Constants.R_HEADS) == current, false, shortOf(ref.objectId))
                name.startsWith(Constants.R_REMOTES) && !name.endsWith("/HEAD") -> BranchInfo(name.removePrefix(Constants.R_REMOTES), false, true, shortOf(ref.objectId))
                else -> null
            }
        }.sortedWith(compareBy({ it.isRemote }, { !it.isCurrent }, { it.name }))
        GitResult.Ok(result)
    }

    fun createBranch(dir: File, name: String, checkout: Boolean): GitResult<Unit> = withRepo(dir, null) { git ->
        if (!isValidBranchName(name)) return@withRepo GitResult.Fail(GitFailure.INVALID_NAME, "Nama cabang tidak valid")
        if (git.repository.resolve(Constants.HEAD) == null) return@withRepo GitResult.Fail(GitFailure.NO_COMMITS, "Buat commit pertama dulu")
        if (git.repository.findRef(Constants.R_HEADS + name) != null) return@withRepo GitResult.Fail(GitFailure.ALREADY_EXISTS, "Cabang sudah ada")
        git.branchCreate().setName(name).call()
        if (checkout) checkoutLocal(git, name) else GitResult.Ok(Unit)
    }

    /** Pindah cabang. Cabang remote (`origin/x`) dibuatkan cabang lokal pelacak. Ditolak bila akan menimpa perubahan lokal. */
    fun checkout(dir: File, name: String): GitResult<Unit> = withRepo(dir, null) { git ->
        val repo = git.repository
        if (repo.repositoryState != RepositoryState.SAFE) return@withRepo GitResult.Fail(GitFailure.UNFINISHED_MERGE, "Selesaikan atau batalkan merge dulu")
        if (repo.findRef(Constants.R_HEADS + name) != null) return@withRepo checkoutLocal(git, name)
        val remote = repo.findRef(Constants.R_REMOTES + name)
        if (remote != null) {
            val local = name.substringAfter('/')
            if (!isValidBranchName(local)) return@withRepo GitResult.Fail(GitFailure.INVALID_NAME, "Nama cabang tidak valid")
            if (repo.findRef(Constants.R_HEADS + local) != null) return@withRepo checkoutLocal(git, local)
            return@withRepo try {
                git.checkout().setCreateBranch(true).setName(local).setStartPoint(name)
                    .setUpstreamMode(CreateBranchTracking).call()
                GitResult.Ok(Unit)
            } catch (e: CheckoutConflictException) {
                GitResult.Fail(GitFailure.DIRTY_WORKTREE, "Perubahan lokal akan tertimpa", e.conflictingPaths.sorted())
            }
        }
        GitResult.Fail(GitFailure.NOT_FOUND, "Cabang tidak ditemukan")
    }

    private val CreateBranchTracking = org.eclipse.jgit.api.CreateBranchCommand.SetupUpstreamMode.TRACK

    private fun checkoutLocal(git: Git, name: String): GitResult<Unit> = try {
        git.checkout().setName(name).call()
        GitResult.Ok(Unit)
    } catch (e: CheckoutConflictException) {
        GitResult.Fail(GitFailure.DIRTY_WORKTREE, "Perubahan lokal akan tertimpa", e.conflictingPaths.sorted())
    }

    /** Menghapus cabang lokal. [force] hanya boleh true setelah pengguna mengonfirmasi cabang yang belum di-merge. */
    fun deleteBranch(dir: File, name: String, force: Boolean): GitResult<Unit> = withRepo(dir, null) { git ->
        val repo = git.repository
        if (repo.findRef(Constants.R_HEADS + name) == null) return@withRepo GitResult.Fail(GitFailure.NOT_FOUND, "Cabang tidak ditemukan")
        if (repo.fullBranch == Constants.R_HEADS + name) return@withRepo GitResult.Fail(GitFailure.CURRENT_BRANCH, "Tidak bisa menghapus cabang yang sedang aktif")
        try {
            git.branchDelete().setBranchNames(name).setForce(force).call()
            GitResult.Ok(Unit)
        } catch (e: NotMergedException) {
            GitResult.Fail(GitFailure.UNMERGED, "Cabang belum di-merge")
        }
    }

    // ---------------- Remote ----------------

    /** Mengatur URL remote `origin` (dibuat bila belum ada). Hanya https tanpa kredensial. */
    fun setRemote(dir: File, url: String): GitResult<String> = withRepo(dir, null) { git ->
        val parsed = GitHubUrls.parse(url) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_URL, "URL harus https dan tanpa kredensial")
        val config = git.repository.config
        config.setString("remote", "origin", "url", parsed.normalized)
        config.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*")
        config.save()
        GitResult.Ok(parsed.normalized)
    }

    // ---------------- Fetch, pull, push, sync ----------------

    fun pull(dir: File, auth: GitAuth?): GitResult<PullKind> = withRepo(dir, auth) { git ->
        val repo = git.repository
        requireSafe(repo)?.let { return@withRepo it }
        val remote = remoteGuard(repo, auth)
        if (remote != null) return@withRepo remote
        if (repo.resolve(Constants.HEAD) == null) return@withRepo GitResult.Fail(GitFailure.NO_COMMITS, "Belum ada commit")
        if (!hasUpstream(repo)) return@withRepo GitResult.Fail(GitFailure.NO_UPSTREAM, "Cabang ini belum terhubung ke remote; lakukan push dulu")
        val command = git.pull().setRebase(false)
        credentialsFor(repo.config.getString("remote", "origin", "url"), auth)?.let { command.setCredentialsProvider(it) }
        val result = command.call()
        val merge = result.mergeResult
        if (merge == null) {
            // Fetch berhasil tetapi tidak ada merge yang dilakukan: sudah mutakhir.
            return@withRepo GitResult.Ok(PullKind.UP_TO_DATE)
        }
        mapMerge(merge)
    }

    fun push(dir: File, auth: GitAuth?): GitResult<PushOutcome> = withRepo(dir, auth) { git ->
        val repo = git.repository
        requireSafe(repo)?.let { return@withRepo it }
        remoteGuard(repo, auth)?.let { return@withRepo it }
        if (repo.resolve(Constants.HEAD) == null) return@withRepo GitResult.Fail(GitFailure.NO_COMMITS, "Belum ada commit")
        if (repo.fullBranch?.startsWith(Constants.R_HEADS) != true) return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "HEAD lepas: pindah ke sebuah cabang dulu")
        val branch = repo.branch
        val aheadBefore = BranchTrackingStatus.of(repo, branch)?.aheadCount
        val command = git.push().setRemote("origin")
            .setRefSpecs(RefSpec("${Constants.R_HEADS}$branch:${Constants.R_HEADS}$branch"))
            .setForce(false)
        credentialsFor(repo.config.getString("remote", "origin", "url"), auth)?.let { command.setCredentialsProvider(it) }
        var pushed = 0
        var upToDate = true
        for (result in command.call()) {
            for (update in result.remoteUpdates) {
                when (update.status) {
                    RemoteRefUpdate.Status.OK -> { upToDate = false; pushed++ }
                    RemoteRefUpdate.Status.UP_TO_DATE -> Unit
                    RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED ->
                        return@withRepo GitResult.Fail(GitFailure.NON_FAST_FORWARD, "Remote punya commit baru; pull dulu")
                    RemoteRefUpdate.Status.REJECTED_OTHER_REASON ->
                        return@withRepo GitResult.Fail(GitFailure.FORBIDDEN, scrub(update.message ?: "Ditolak oleh remote", auth))
                    else -> return@withRepo GitResult.Fail(GitFailure.UNEXPECTED, "Push tidak berhasil: ${update.status}")
                }
            }
        }
        if (!hasUpstream(repo)) {
            // Seperti `git push -u`: hubungkan cabang lokal ke cabang remote yang baru dibuat.
            repo.config.setString("branch", branch, "remote", "origin")
            repo.config.setString("branch", branch, "merge", "${Constants.R_HEADS}$branch")
            repo.config.save()
        }
        GitResult.Ok(PushOutcome(branch, aheadBefore ?: pushed, upToDate))
    }

    /** Pull lalu push. Push hanya dijalankan bila pull bersih; konflik/penolakan menghentikan alur dan dilaporkan. */
    fun sync(dir: File, auth: GitAuth?): GitResult<SyncOutcome> {
        val pulled = when (val r = pull(dir, auth)) {
            is GitResult.Ok -> r.value
            is GitResult.Fail -> if (r.reason == GitFailure.NO_UPSTREAM) PullKind.UP_TO_DATE else return r
        }
        return when (val r = push(dir, auth)) {
            is GitResult.Ok -> GitResult.Ok(SyncOutcome(pulled, r.value))
            is GitResult.Fail -> r
        }
    }

    // ---------------- Merge dan konflik ----------------

    fun merge(dir: File, branch: String): GitResult<MergeKind> = withRepo(dir, null) { git ->
        val repo = git.repository
        requireSafe(repo)?.let { return@withRepo it }
        if (repo.resolve(Constants.HEAD) == null) return@withRepo GitResult.Fail(GitFailure.NO_COMMITS, "Belum ada commit")
        val ref = repo.findRef(Constants.R_HEADS + branch) ?: repo.findRef(Constants.R_REMOTES + branch)
            ?: return@withRepo GitResult.Fail(GitFailure.NOT_FOUND, "Cabang tidak ditemukan")
        if (repo.fullBranch == ref.name) return@withRepo GitResult.Fail(GitFailure.CURRENT_BRANCH, "Tidak bisa merge cabang ke dirinya sendiri")
        val result = git.merge().include(ref).setFastForward(MergeCommand.FastForwardMode.FF).setCommit(true)
            .setMessage("Merge branch '${branch}'").call()
        when (val mapped = mapMerge(result)) {
            is GitResult.Ok -> GitResult.Ok(MergeKind.valueOf(mapped.value.name))
            is GitResult.Fail -> mapped
        }
    }

    /** Membatalkan merge yang belum selesai: working tree dikembalikan ke HEAD (perubahan belum di-commit ikut dibuang). */
    fun abortMerge(dir: File): GitResult<Unit> = withRepo(dir, null) { git ->
        val repo = git.repository
        if (repo.repositoryState != RepositoryState.MERGING && repo.repositoryState != RepositoryState.MERGING_RESOLVED) {
            return@withRepo GitResult.Fail(GitFailure.NOT_MERGING, "Tidak ada merge yang sedang berjalan")
        }
        git.reset().setMode(ResetCommand.ResetType.HARD).setRef(Constants.HEAD).call()
        repo.writeMergeHeads(null)
        repo.writeMergeCommitMsg(null)
        GitResult.Ok(Unit)
    }

    enum class Side { OURS, THEIRS }

    /** Menyelesaikan satu berkas konflik dengan memilih salah satu sisi, lalu menandainya selesai. */
    fun resolve(dir: File, path: String, side: Side): GitResult<Unit> = withRepo(dir, null) { git ->
        val clean = cleanRelative(path) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "Path tidak valid")
        if (clean !in git.status().call().conflicting) return@withRepo GitResult.Fail(GitFailure.NOT_FOUND, "Berkas tidak sedang berkonflik")
        try {
            git.checkout().setStage(if (side == Side.OURS) CheckoutCommand.Stage.OURS else CheckoutCommand.Stage.THEIRS).addPath(clean).call()
            git.add().addFilepattern(clean).call()
            GitResult.Ok(Unit)
        } catch (e: GitAPIException) {
            // Konflik modifikasi-vs-hapus: sisi yang dipilih tidak punya berkas; hapus dari indeks.
            git.rm().addFilepattern(clean).call()
            GitResult.Ok(Unit)
        }
    }

    /** Menandai berkas selesai setelah diedit manual. Ditolak bila penanda konflik masih ada. */
    fun markResolved(dir: File, path: String): GitResult<Unit> = withRepo(dir, null) { git ->
        val clean = cleanRelative(path) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "Path tidak valid")
        if (clean !in git.status().call().conflicting) return@withRepo GitResult.Fail(GitFailure.NOT_FOUND, "Berkas tidak sedang berkonflik")
        val file = File(dir, clean)
        if (file.isFile && hasConflictMarkers(file)) return@withRepo GitResult.Fail(GitFailure.MARKERS_REMAIN, "Penanda konflik masih ada di berkas", listOf(clean))
        if (file.exists()) git.add().addFilepattern(clean).call() else git.rm().addFilepattern(clean).call()
        GitResult.Ok(Unit)
    }

    // ---------------- Membuang perubahan ----------------

    /**
     * Membuang perubahan berkas: berkas terlacak dikembalikan ke HEAD, berkas baru (untracked) dihapus. Tidak bisa
     * dibatalkan: pemanggil wajib meminta konfirmasi pengguna lebih dulu.
     */
    fun discard(dir: File, paths: List<String>): GitResult<Int> = withRepo(dir, null) { git ->
        val clean = paths.map { cleanRelative(it) ?: return@withRepo GitResult.Fail(GitFailure.INVALID_PARAMS, "Path tidak valid") }
        if (clean.isEmpty()) return@withRepo GitResult.Ok(0)
        val st = git.status().call()
        if (clean.any { it in st.conflicting }) return@withRepo GitResult.Fail(GitFailure.CONFLICTS_UNRESOLVED, "Selesaikan konflik dengan memilih sisi", clean.filter { it in st.conflicting })
        var count = 0
        for (p in clean) {
            when {
                p in st.untracked -> if (File(dir, p).let { it.isFile && it.delete() }) count++
                p in st.untrackedFolders -> if (File(dir, p).deleteRecursively()) count++
                git.repository.resolve(Constants.HEAD) != null && (p in st.modified || p in st.missing || p in st.changed || p in st.removed) -> {
                    git.reset().addPath(p).call()
                    git.checkout().addPath(p).call()
                    count++
                }
                p in st.added -> { git.reset().addPath(p).call(); File(dir, p).delete(); count++ }
            }
        }
        GitResult.Ok(count)
    }

    // ---------------- Internal ----------------

    private fun <T> withRepo(dir: File, auth: GitAuth?, block: (Git) -> GitResult<T>): GitResult<T> {
        if (!File(dir, ".git").exists()) return GitResult.Fail(GitFailure.NOT_A_REPO, "Bukan repository Git")
        return guard(auth) { Git.open(dir).use { git -> block(git) } }
    }

    private fun <T> guard(auth: GitAuth?, block: () -> GitResult<T>): GitResult<T> = try {
        block()
    } catch (e: CheckoutConflictException) {
        GitResult.Fail(GitFailure.DIRTY_WORKTREE, "Perubahan lokal akan tertimpa", e.conflictingPaths.sorted())
    } catch (e: Throwable) {
        if (e is InterruptedException || e is kotlinx.coroutines.CancellationException ||
            generateSequence(e) { it.cause }.any { it.message == CANCEL_MESSAGE || it.javaClass.simpleName.contains("Cancel", ignoreCase = true) }
        ) {
            GitResult.Fail(GitFailure.CANCELLED, "Dibatalkan")
        } else {
            mapError(e, auth)
        }
    }

    private fun mapError(e: Throwable, auth: GitAuth?): GitResult.Fail {
        val chain = generateSequence(e) { it.cause }.toList()
        val text = chain.mapNotNull { it.message }.joinToString(" | ").lowercase()
        fun f(reason: GitFailure, detail: String) = GitResult.Fail(reason, scrub(detail, auth))
        return when {
            chain.any { it is UnknownHostException || it is SocketException || it is java.net.SocketTimeoutException } ->
                f(GitFailure.NETWORK, "Tidak dapat terhubung ke server")
            chain.any { it is NoRemoteRepositoryException } || text.contains("repository not found") || text.contains("not found: ") && text.contains("404") ->
                f(GitFailure.REPO_NOT_FOUND, "Repository tidak ditemukan atau tidak ada akses")
            text.contains("not authorized") || text.contains("401") || text.contains("bad credentials") || text.contains("invalid credentials") ||
                text.contains("authentication is required") || text.contains("authentication not supported") ->
                if (auth == null) f(GitFailure.AUTH_REQUIRED, "Token diperlukan untuk repository ini") else f(GitFailure.AUTH_FAILED, "Token ditolak GitHub")
            text.contains("403") || text.contains("forbidden") || text.contains("permission denied") ->
                f(GitFailure.FORBIDDEN, "Token tidak punya izin untuk operasi ini")
            chain.any { it is TransportException || it is InvalidRemoteException } && (text.contains("connect") || text.contains("timed out") || text.contains("unreachable")) ->
                f(GitFailure.NETWORK, "Tidak dapat terhubung ke server")
            chain.any { it is NoHeadException } -> f(GitFailure.NO_COMMITS, "Belum ada commit")
            chain.any { it is RefNotFoundException } -> f(GitFailure.NOT_FOUND, "Referensi tidak ditemukan")
            chain.any { it is IOException } -> f(GitFailure.UNEXPECTED, "Gagal membaca/menulis repository: ${e.javaClass.simpleName}")
            else -> f(GitFailure.UNEXPECTED, "Operasi Git gagal: ${e.javaClass.simpleName}")
        }
    }

    private fun scrub(text: String, auth: GitAuth?): String = if (auth == null) text else scrubSecrets(text, auth.token())

    /** Token hanya untuk https://github.com; remote lain tidak pernah menerimanya. */
    internal fun credentialsFor(remoteUrl: String?, auth: GitAuth?): CredentialsProvider? {
        if (auth == null || remoteUrl == null || !GitHubUrls.mayReceiveToken(remoteUrl)) return null
        return UsernamePasswordCredentialsProvider("x-access-token", String(auth.token()))
    }

    private fun remoteGuard(repo: Repository, auth: GitAuth?): GitResult.Fail? {
        val url = repo.config.getString("remote", "origin", "url") ?: return GitResult.Fail(GitFailure.NO_REMOTE, "Remote origin belum diatur")
        if (GitHubUrls.hasEmbeddedCredentials(url)) {
            return GitResult.Fail(GitFailure.INVALID_URL, "URL remote memuat kredensial tertanam; atur ulang remote tanpa token")
        }
        if (GitHubUrls.parse(url) == null && !(allowFileRemotes && url.startsWith("file:"))) {
            return GitResult.Fail(GitFailure.INVALID_URL, "URL remote tidak valid")
        }
        if (auth == null && GitHubUrls.mayReceiveToken(url)) {
            // Boleh lanjut (repo publik), tetapi bila GitHub menolak, galatnya AUTH_REQUIRED.
            return null
        }
        return null
    }

    private fun requireSafe(repo: Repository): GitResult.Fail? =
        if (repo.repositoryState == RepositoryState.SAFE) null
        else GitResult.Fail(GitFailure.UNFINISHED_MERGE, "Ada merge yang belum selesai; selesaikan atau batalkan dulu")

    private fun hasUpstream(repo: Repository): Boolean {
        val branch = repo.branch
        return repo.config.getString("branch", branch, "remote") != null && repo.config.getString("branch", branch, "merge") != null
    }

    private fun mapMerge(result: MergeResult): GitResult<PullKind> = when (result.mergeStatus) {
        MergeResult.MergeStatus.ALREADY_UP_TO_DATE -> GitResult.Ok(PullKind.UP_TO_DATE)
        MergeResult.MergeStatus.FAST_FORWARD, MergeResult.MergeStatus.FAST_FORWARD_SQUASHED -> GitResult.Ok(PullKind.FAST_FORWARD)
        MergeResult.MergeStatus.MERGED, MergeResult.MergeStatus.MERGED_SQUASHED, MergeResult.MergeStatus.MERGED_NOT_COMMITTED ->
            GitResult.Ok(PullKind.MERGED)
        MergeResult.MergeStatus.CONFLICTING ->
            GitResult.Fail(GitFailure.CONFLICTS_UNRESOLVED, "Terjadi konflik; selesaikan satu per satu", result.conflicts.orEmpty().keys.sorted())
        MergeResult.MergeStatus.CHECKOUT_CONFLICT ->
            GitResult.Fail(GitFailure.DIRTY_WORKTREE, "Perubahan lokal akan tertimpa", result.checkoutConflicts.orEmpty().sorted())
        MergeResult.MergeStatus.FAILED ->
            GitResult.Fail(GitFailure.DIRTY_WORKTREE, "Merge gagal: perubahan lokal akan tertimpa", result.failingPaths.orEmpty().keys.sorted())
        else -> GitResult.Fail(GitFailure.UNEXPECTED, "Hasil merge tidak dikenal: ${result.mergeStatus}")
    }

    private fun toInfo(commit: RevCommit): CommitInfo {
        val author = commit.authorIdent
        return CommitInfo(
            id = commit.name,
            shortId = commit.name.take(7),
            message = commit.shortMessage,
            authorName = author.name,
            authorEmail = author.emailAddress,
            timeMillis = author.`when`.time,
            parentCount = commit.parentCount,
        )
    }

    private fun shortOf(id: org.eclipse.jgit.lib.ObjectId?): String = id?.name?.take(7) ?: "-"

    private fun mapState(state: RepositoryState): RepoState = when (state) {
        RepositoryState.SAFE -> RepoState.SAFE
        RepositoryState.MERGING -> RepoState.MERGING
        RepositoryState.MERGING_RESOLVED -> RepoState.MERGING_RESOLVED
        else -> RepoState.OTHER
    }

    /** Path relatif aman di dalam repo: tanpa `..`, tanpa path absolut, tanpa menyentuh `.git`. */
    internal fun cleanRelative(path: String): String? {
        val p = path.replace('\\', '/').trim().trimStart('/')
        if (p.isEmpty() || p.contains('\u0000')) return null
        val parts = p.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        if (parts.first().equals(".git", ignoreCase = true)) return null
        return parts.joinToString("/")
    }

    fun isValidBranchName(name: String): Boolean =
        name.isNotBlank() && name.length <= 200 && !name.startsWith("-") && !name.startsWith("/") &&
            name.none { it.isWhitespace() || it.isISOControl() } && Repository.isValidRefName(Constants.R_HEADS + name)

    private fun hasConflictMarkers(file: File): Boolean {
        if (file.length() > 5L * 1024 * 1024) return false
        return file.useLines(Charsets.ISO_8859_1) { lines ->
            lines.any { it.startsWith("<<<<<<< ") || it.startsWith(">>>>>>> ") || it == "=======" }
        }
    }

    private class Monitor(private val cancelled: () -> Boolean, private val onProgress: (String, Int) -> Unit) : ProgressMonitor {
        private var title = ""
        private var total = 0
        private var done = 0
        override fun start(totalTasks: Int) = Unit
        override fun beginTask(name: String, totalWork: Int) {
            title = name
            total = totalWork
            done = 0
            onProgress(title, if (total > 0) 0 else -1)
        }
        override fun update(completed: Int) {
            done += completed
            onProgress(title, if (total > 0) (done * 100 / total).coerceIn(0, 100) else -1)
        }
        override fun endTask() = onProgress(title, 100)
        override fun isCancelled(): Boolean = cancelled()
        override fun showDuration(enabled: Boolean) = Unit
    }

    private companion object {
        const val CANCEL_MESSAGE = "Cancelled"
    }
}
