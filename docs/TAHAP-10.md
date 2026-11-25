# Tahap 10 — Build Cloud (GitHub Actions) dari aplikasi

Status: **kode, unit test, dan dokumentasi ditulis. Logika dipicu → dipantau → diunduh → diekstrak diuji penuh terhadap server GitHub palsu (siklus hidup run nyata:
antre → berjalan → selesai), tetapi tidak pernah dijalankan terhadap GitHub sungguhan, layar Compose belum dikompilasi, dan alur di perangkat belum diuji.** Jangan centang Tahap 10
di `CHECKLIST.md` sebelum CI hijau dan daftar uji perangkat di bawah lulus. Tahap ini menumpuk di atas Tahap 7–9 yang juga belum dicentang.

## Cara kerja

Tab **GitHub → Proyek → kartu "Build di cloud"**:

1. **Pasang workflow build** menulis `.github/workflows/createapp-build.yml` ke proyek (tidak pernah menimpa berkas yang sudah ada). Workflow ini: `workflow_dispatch` dengan pilihan
   `assembleDebug | assembleRelease | bundleRelease`, JDK 17, Gradle (membuat wrapper bila belum ada), mengunggah APK/AAB sebagai artefak. Tidak memakai secret; `contents: read` saja;
   input tidak disisipkan ke baris shell (lewat `env`).
2. **Commit dan push** workflow (dan perubahan lain) memakai fitur Tahap 9. Build cloud memakai kode **yang sudah ada di GitHub**; kartu memperingatkan bila ada commit/perubahan yang belum sampai di sana.
3. **Jalankan build di GitHub**: aplikasi memicu workflow lewat REST API, menunggu run muncul, lalu memantau **status dan langkah nyata** dari GitHub (antre / berjalan / tiap langkah job) dengan waktu berjalan
   dan tautan ke halaman run. Tombol **Batalkan** membatalkan run di GitHub juga.
4. Sukses → artefak diunduh, **diekstrak hanya APK/AAB**, diperiksa strukturnya, lalu disimpan ke `out/<id proyek>/` di folder bersama, sehingga langsung tampil di **APK Manager** (pasang/bagikan/ekspor/tandatangani).
   Gagal → kesimpulan GitHub (failure/cancelled/timed_out) dan **potongan akhir log** (tanpa awalan waktu/kode warna) ditampilkan dan bisa disalin.

## Keamanan
- Token memakai brankas Tahap 9 dan **hanya dikirim ke api.github.com**. Unduhan artefak/log di GitHub memakai pengalihan 302 ke URL bertanda tangan: URL itu diambil **tanpa token**, hanya `https` ke host
  `*.githubusercontent.com` / `*.blob.core.windows.net` (host lain ditolak tanpa dihubungi). Pengalihan tidak diikuti otomatis.
- Owner, repo, nama workflow, cabang, dan input divalidasi ketat sebelum masuk URL/JSON (tidak ada penyusupan path/parameter).
- Ekstraksi zip: hanya nama dasar `*.apk/*.aab` yang aman, tidak pernah memakai path di dalam zip (anti zip-slip), batas jumlah entri dan total ukuran, berkas rusak dibuang.
- Unduhan dibatasi ukuran dan dicek kelengkapan (Content-Length); berkas sementara (`.part`, zip, hasil ekstrak) selalu dihapus, juga saat batal/gagal.
- Hasil release **belum ditandatangani** (workflow ini tidak punya secret). Tandatangani di APK Manager (Tahap 8).

## Hasil pengujian nyata (lingkungan pengembangan, bukan HP)

| Pengujian | Hasil |
|---|---|
| `:core:git` — 22 tes cloud baru terhadap server GitHub palsu (HTTP lokal) dengan **mesin status run** (run belum muncul → antre → berjalan → selesai) dan server unduhan kedua: alur sukses penuh (APK dan AAB), urutan fase, rincian job/langkah, token **tidak** dikirim ke host unduhan dan tidak ada di URL; run tak pernah muncul; build gagal + potongan log 80 baris tanpa timestamp/ANSI; batal pengguna → permintaan cancel terkirim; batas waktu membatalkan run; gangguan 5xx sesaat diulang, berkepanjangan menyerah; peta galat 401/403/404/422; server mati; daftar putih host unduhan (termasuk tiruan seperti `evilgithubusercontent.com`); pengalihan ke host asing ditolak tanpa dihubungi; unduhan terlalu besar/terpotong; artefak kedaluwarsa/kosong/rusak; masukan berbahaya ditolak sebelum permintaan; ekstraksi zip aman (`../../evil.apk` diratakan, duplikat diberi nama unik, batas ukuran/jumlah); pemasangan workflow tanpa menimpa; isi workflow | **22 lulus** (total `:core:git` **97 lulus, 0 gagal**) |
| Workflow yang dihasilkan diurai sebagai YAML | Valid: kunci `workflow_dispatch`, opsi tugas, ekspresi `${{ inputs.task }}` hanya di `env`/`if` |
| Tes mutasi (token ikut ke host unduhan; host pengalihan apa pun diizinkan; path zip tidak diratakan; APK rusak dipertahankan; cancel tidak membatalkan run; workflow menimpa) | Tiap mutasi digagalkan tes |
| `CloudBuildViewModel` dikompilasi terhadap JGit asli, `android.jar` API 35, stub AndroidX | Lulus kompilasi |
| Layar Compose `CloudBuildSection`, `GitHubScreen` (perubahan), `AppContainer`, NavHost | **Tidak dapat dikompilasi di sini**; dicek statis (import, `R.string.*` id/en, kurung). Kartu tidak memakai `verticalScroll` di dalam `LazyColumn` (menghindari crash tinggi tak terbatas). |
| Dispatch/polling/unduhan terhadap **GitHub sungguhan** | **Belum teruji**: tidak ada token/repo di lingkungan ini. Perilaku nyata GitHub (mis. jeda munculnya run, bentuk 302 unduhan, 422 untuk workflow tanpa `workflow_dispatch`) berdasarkan dokumentasi API dan belum dikonfirmasi. |

## Daftar uji perangkat (wajib sebelum mencentang Tahap 10)

- [ ] CI hijau (Unit test `:core:git` termasuk tes cloud)
- [ ] Token memiliki izin: klasik `repo` + `workflow`, atau fine-grained **Actions: Read and write** + **Contents: Read and write**
- [ ] Proyek dengan remote GitHub: tanpa workflow → kartu meminta pasang workflow; setelah dipasang, commit + push
- [ ] **Jalankan build** (Debug): fase berganti Mengirim → Menunggu run → Antre → Berjalan; langkah job muncul; tautan "Buka di GitHub" membuka run yang benar
- [ ] Setelah sukses: APK muncul di **APK Manager** dengan ukuran sama seperti di halaman run (Artifacts), status Valid, dan terpasang
- [ ] Sengaja merusak kode (mis. salah ketik), commit + push, jalankan: hasil **gagal** menampilkan potongan log yang memuat galat Gradle
- [ ] **Batalkan** di tengah build: run di GitHub ikut berstatus Cancelled
- [ ] Release dan AAB: berkas tersimpan; ditandai belum bertanda tangan; tandatangani di APK Manager
- [ ] Tanpa folder bersama dipilih: pesan jelas; tanpa token: pesan jelas
- [ ] Mode pesawat di tengah build: pesan jaringan, tidak crash; tidak ada berkas `cloud-build` tertinggal di cache

## Keterbatasan yang diketahui
- Memicu workflow butuh workflow ada **di GitHub** pada cabang yang dipilih; bila belum di-push, GitHub menjawab 404/422 dan aplikasi menjelaskannya.
- GitHub tidak mengembalikan id run saat dispatch; run dicari berdasarkan waktu (toleransi jam 60 detik). Dua dispatch hampir bersamaan pada repo yang sama bisa tertukar.
- Build berjalan memakai menit gratis GitHub Actions; repo privat dibatasi kuota akun.
- Hanya satu workflow bawaan (`createapp-build.yml`); proyek dengan struktur Gradle khusus mungkin butuh penyesuaian manual pada berkas itu (aplikasi tidak menimpanya).
- Pemantauan hanya saat layar/aplikasi aktif; menutup aplikasi menghentikan pemantauan (run di GitHub tetap berjalan dan hasilnya bisa diunduh manual dari halaman run).
- Penandatanganan otomatis di cloud (secret keystore) tersedia hanya untuk workflow Create App sendiri (lihat `docs/TAHAP-8.md`), bukan workflow proyek yang dihasilkan.
