# Tahap 9 — Integrasi GitHub (akun, clone, commit, pull, push, cabang, merge, konflik)

Status: **kode, unit test, dan dokumentasi ditulis. Seluruh logika Git/GitHub diuji terhadap JGit asli, repository Git sungguhan, server HTTP lokal,
dan clone HTTPS dari GitHub sungguhan; layar Compose belum dikompilasi dan seluruh alur belum diuji di perangkat.** Jangan centang Tahap 9 di
`CHECKLIST.md` sebelum CI hijau dan daftar uji perangkat di bawah lulus. Tahap ini menumpuk di atas Tahap 7 dan 8 yang juga belum dicentang.

## Perbaikan bug dari uji perangkat (screenshot Build)

| Bug | Penyebab | Perbaikan |
|---|---|---|
| "Termux menolak atau tidak bisa dihubungi. Not allowed to start service Intent { act=com.termux.RUN_COMMAND … RunCommandService }: app is in background uid null" | Perintah dikirim dengan `startService`. `RunCommandService` milik Termux adalah layanan foreground, dan Android 8+ menolak `startService` bila Termux sedang tidak berjalan. | `TermuxCommandRunner` kini memakai **`startForegroundService`**. Galat yang tetap muncul dikenali oleh `TermuxStartClassifier` (diuji dengan teks galat persis dari screenshot) dan ditampilkan sebagai pesan ramah ("buka Termux sekali, lalu coba lagi; matikan penghemat baterai") tanpa teks mentah Android. Perbaikan berlaku untuk Terminal dan Build. |
| Label tab "Pengaturan" terpotong menjadi "Pengatura / n" | Label bottom bar boleh membungkus baris di layar sempit | Label satu baris (`maxLines = 1`, `softWrap = false`, 11 sp) |

## Yang dibangun

### Akun GitHub (tab GitHub → Akun)
- Tempel **Personal Access Token**; token **diverifikasi ke GitHub (`GET /user`) lebih dulu**, baru disimpan. Format token dicek (20–255 karakter ASCII tanpa spasi).
- Disimpan **terenkripsi dengan Android Keystore** (pembungkus yang sama dengan keystore penandatangan) di folder privat aplikasi. Tidak pernah ditulis polos,
  masuk repository, log, atau argumen perintah. Tombol **Hapus token dari ponsel** (token di sisi GitHub tetap aktif sampai dicabut di pengaturan GitHub).
- **Token hanya dikirim ke `https://github.com`**: URL host lain (termasuk `github.com.evil.test`, `http://`, SSH, `file://`) tidak pernah menerima kredensial.
  URL yang memuat kredensial tertanam (`https://user:token@…`) ditolak, dan bila remote lama sudah berisi kredensial, push/pull ditolak dan URL ditampilkan tersamarkan.
- Identitas commit (nama + email) disimpan lokal; commit ditolak bila kosong.

### Repositori
- Daftar repository akun (milik, kolaborator, organisasi; terbaru dulu; sampai 300) lewat REST API: token di header `Authorization` saja; tautan halaman berikutnya
  yang menuju host lain **tidak diikuti**; pengalihan (redirect) **tidak diikuti**; entri dengan `clone_url` selain `github.com` dibuang.
- **Clone** dengan kemajuan nyata dan tombol batal; hasil klon dipindahkan atomik menjadi **proyek baru** di Create App (nama dibuat unik). Klon yang gagal/dibatalkan
  tidak meninggalkan folder setengah jadi, dan folder sementara tidak pernah muncul di daftar proyek.

### Proyek (status Git, operasi, konflik)
- **Status**: cabang, commit terakhir, upstream, ahead/behind, remote, daftar perubahan (baru/diubah/dihapus/belum dilacak/konflik), peringatan merge berjalan.
- **Inisialisasi Git** (cabang `main`) + `.gitignore` yang aman: memblokir `*.jks/*.keystore/*.p12/*.pfx/*.pem`, `keystore.properties`, `.env`, `.createapp/`, `build/`, `*.apk/*.aab`.
  Hanya menambah baris yang belum ada, tidak pernah menimpa `.gitignore` yang ada. Aturan rahasia juga ditambahkan ke hasil clone.
- **Commit** semua perubahan (termasuk berkas baru dan yang dihapus). **Pemeriksa rahasia** memblokir commit bila ada keystore/kunci pribadi/berkas kredensial
  atau token GitHub/kunci pribadi/AWS di dalam isi berkas, **sebelum apa pun di-stage**; yang tampil hanya nama berkas dan jenisnya. Tidak ada tombol "abaikan".
- **Pull** (merge, tanpa rebase), **Push** (selalu dengan dialog konfirmasi; **tidak ada opsi paksa/force sama sekali**), **Sinkronkan** (pull lalu push; berhenti bila konflik).
  Push pertama otomatis menghubungkan upstream (seperti `push -u`). Push yang ditolak karena remote punya commit baru dilaporkan jelas ("pull dulu").
- **Cabang**: buat, pindah (cabang remote dibuatkan cabang lokal pelacak), merge (dengan konfirmasi), hapus (konfirmasi; hapus paksa cabang belum-merge butuh konfirmasi kedua).
- **Tidak ada penimpaan diam-diam**: pindah cabang, pull, dan merge yang akan menimpa perubahan lokal **dibatalkan** dan berkas Anda tidak diubah (galat DIRTY_WORKTREE + daftar berkas).
- **Konflik**: ditinggalkan di working tree dengan penanda standar, dilaporkan per berkas, diselesaikan dengan **Pakai milik saya / Pakai milik mereka** atau edit manual lalu
  **Tandai selesai** (ditolak bila penanda `<<<<<<<` masih ada). Commit/push/pull/checkout diblokir sampai selesai. **Batalkan merge** (konfirmasi) mengembalikan keadaan sebelum merge.
- **Lihat perubahan** (diff per berkas, dipotong 200 KB), **Riwayat commit**, **Buang perubahan** per berkas (konfirmasi).
- **Remote** dapat diedit; hanya `https://github.com/pemilik/repo(.git)` (atau host https lain untuk klon publik tanpa token).

### Izin baru
`INTERNET` ditambahkan (sebelumnya sengaja tidak ada). Dipakai hanya untuk github.com / api.github.com.

## Pustaka dan alasan
**JGit 6.6.1** (Maven `org.eclipse.jgit:org.eclipse.jgit:6.6.1.202309021850-r`): Git murni Java, jalur yang dikenal berjalan di Android API 26+ (JGit 7 butuh Java 17 penuh).
Modul `:core:git` kini Kotlin/JVM murni (bukan modul Android) agar seluruh logika dapat diuji di JVM.

## Hasil pengujian nyata (lingkungan pengembangan, bukan HP)

| Pengujian | Hasil |
|---|---|
| `:core:git` — 75 tes terhadap **JGit 6.6.1 asli**: repo Git sungguhan (bare lokal sebagai "GitHub") dengan dua klon; commit/status/diff/discard; pemeriksa rahasia; cabang; merge FF/sungguhan/konflik; penyelesaian konflik (ours/theirs/manual); abort merge; push ditolak non-FF lalu pull-merge; pull tidak menimpa perubahan lokal; pull konflik; sync berhenti saat konflik (remote tetap utuh); upstream otomatis; checkout cabang remote; clone + kemajuan + batal + pembersihan; **clone HTTPS sungguhan dari github.com (octocat/Hello-World)**; URL berbahaya; kebijakan token per host; klien REST terhadap server HTTP lokal (header, paginasi, redirect tidak diikuti, Link ke host lain tidak diikuti, kode galat, jaringan putus, token ber-spasi/baris baru ditolak tanpa permintaan); parser JSON (termasuk bom kedalaman); brankas token (terenkripsi AES-GCM, tidak ada token polos di disk, kunci pembungkus hilang) | **75 lulus, 0 gagal** |
| Tes mutasi (token ke semua host, pemindaian rahasia dimatikan, penegakan merge-belum-selesai dimatikan, API mengikuti Link host lain, **push paksa diaktifkan**) | Tiap mutasi digagalkan tes |
| `ClonedProjectRegistrar` (filesystem nyata) | 4 lulus |
| `TermuxStartClassifier` (teks galat dari screenshot) | 5 lulus |
| Tes domain / penandatanganan / skrip Termux | 226 / 40 / 109 lulus (tidak berubah) |
| `GitHubViewModel`, `ClonedProjectRegistrar`, `TermuxCommandRunner` dikompilasi terhadap JGit asli, `android.jar` API 35, dan stub AndroidX | Lulus kompilasi |
| Layar Compose `GitHubScreen`, `AppContainer`, NavHost | **Tidak dapat dikompilasi di sini**; dicek statis (import, `R.string.*` di id dan en, kurung). |
| Push/pull/auth **ke GitHub sungguhan dengan token** | **Belum teruji**: tidak ada token di lingkungan ini. Hanya baca (clone publik) yang diuji ke GitHub. |

## Daftar uji perangkat (wajib sebelum mencentang Tahap 9)

- [ ] CI hijau (Unit test termasuk `:core:git`, Build APK debug)
- [ ] Tab **Build** → Mulai build: **tidak lagi** muncul galat "Not allowed to start service" (bila muncul pesan ramah, buka Termux dulu lalu coba lagi)
- [ ] Label tab bawah "Pengaturan" satu baris
- [ ] Akun: tempel token → "Terhubung sebagai <login>"; token salah → pesan "GitHub menolak token"; tidak ada token di layar/riwayat
- [ ] Hapus aplikasi → pasang ulang: token tidak ada (sesuai desain); token lama tidak bisa dibuka
- [ ] Repositori: muat daftar (privat tampil sebagai Privat), clone repo kecil → proyek baru muncul di tab Proyek dan di daftar proyek
- [ ] Clone repo besar → kemajuan bergerak; **Batalkan** → tidak ada proyek setengah jadi
- [ ] Proyek: status benar; ubah berkas → muncul "Diubah"; **Lihat perubahan** menampilkan diff
- [ ] Commit tanpa identitas → diminta isi identitas; commit berhasil; coba commit dengan `release.p12` dan dengan token palsu di sebuah berkas → **diblokir**, nama berkas ditampilkan
- [ ] Push (dialog konfirmasi menyebut cabang dan jumlah commit) → commit muncul di GitHub; Pull dari perubahan di GitHub (edit di web) berhasil
- [ ] Buat konflik (edit baris sama di web dan di ponsel, commit, pull) → daftar konflik; selesaikan dengan "Pakai milik mereka", commit, push
- [ ] Pindah cabang dengan perubahan lokal yang bentrok → ditolak, berkas utuh
- [ ] Batalkan merge → keadaan semula
- [ ] Proyek tanpa Git → Inisialisasi → atur Remote ke repo kosong di GitHub → commit → push → upstream terhubung
- [ ] Remote dengan token tertanam (`https://u:tok@github.com/..`) ditolak saat diatur

## Keterbatasan yang diketahui
- Hanya HTTPS + token (tidak ada SSH). Token klasik butuh scope `repo`; token fine-grained butuh **Contents: Read and write** pada repo terkait.
- Tidak ada push paksa, rebase, stash, cherry-pick, submodule, atau Git LFS.
- Commit per berkas terpilih tersedia di logika (`paths`), tetapi UI saat ini meng-commit semua perubahan.
- Clone penuh (tanpa `--depth`); repo sangat besar bisa lambat dan memakan ruang (minimal 64 MB bebas diperiksa lebih dulu).
- Perilaku JGit di Android (mis. izin berkas, `.git` besar) hanya diuji di JVM.
- Pemeriksa rahasia berbasis pola (nama berkas + pola token/kunci umum); bukan jaminan mutlak. Selalu tinjau diff sebelum push.
- Pemicu CI "Build Cloud" lewat tombol di aplikasi (roadmap Tahap 10) belum ada.
