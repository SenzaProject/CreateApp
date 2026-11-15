# Tahap 8 — Signing (keystore, tanda tangan APK/AAB, verifikasi)

Status: **kode, unit test, dan konfigurasi CI ditulis. Mesin kripto dan format berkas diuji dengan apksig, `keytool`, dan pemverifikasi JAR
milik JDK; lapisan Android non-Compose dikompilasi terhadap `android.jar` API 35 dengan stub AndroidX; layar Compose, Android Keystore,
dan seluruh alur di perangkat BELUM diuji.** Jangan centang Tahap 8 di `CHECKLIST.md` sebelum CI hijau dan daftar uji perangkat di bawah lulus.
Tahap ini dibangun di atas Tahap 7 (APK Manager) yang juga belum dicentang.

## Cara kerja

Penandatanganan berjalan **di dalam aplikasi** (Kotlin/JVM murni, tanpa Termux): pustaka resmi `apksig` (yang dipakai Gradle dan `apksigner`)
untuk APK skema v1/v2/v3, dan penanda tangan JAR sendiri untuk AAB (setara `jarsigner -sigalg SHA256withRSA -digestalg SHA-256`).
Semua kode ada di modul baru `:core:signing`, yang dapat diuji di JVM.

### Keystore Manager (tab Build → kartu "Penandatanganan release" → Buat/Kelola keystore)
- **Buat**: kunci RSA 2048/3072/4096, sertifikat self-signed (SHA256withRSA, masa berlaku bawaan 30 tahun), alias, nama pemilik.
  Password minimal 8 karakter, wajib diulang. Disimpan sebagai PKCS#12 (`.p12`) di folder privat aplikasi (`filesDir/keystores/`).
- **Impor**: berkas `.p12`/`.pfx` (maks. 1 MB); alias dipilih otomatis bila hanya ada satu kunci; keystore duplikat (sertifikat sama) ditolak.
- **Cadangkan (ekspor)**: menyalin berkas `.p12` apa adanya (sudah terlindungi password) ke tujuan pilihan lewat pemilih dokumen sistem.
- **Bawaan, lupakan password tersimpan, hapus** (hapus selalu dengan konfirmasi dan peringatan).
- Sidik jari SHA-256/SHA-1 sertifikat ditampilkan (ketuk untuk menyalin) agar bisa dicocokkan dengan Play Console atau `apksigner`.

### Menandatangani (APK Manager → **Tandatangani…**, atau tombol langsung pada APK release yang belum bertanda tangan)
1. Berkas disalin ke cache → keystore dibuka → ditandatangani ke berkas sementara → **diverifikasi ulang** (harus valid dan penanda tangannya
   harus sertifikat keystore yang dipilih) → baru ditulis ke `out/<id proyek>/` dengan nama baru (`...-unsigned.apk` → `...-signed.apk`).
2. Berkas asli tidak diubah; hasil yang gagal verifikasi tidak pernah disimpan; berkas sementara dihapus.
3. **Verifikasi tanda tangan** tersedia untuk APK/AAB mana pun: skema v1/v2/v3 dan SHA-256 penanda tangan.

### Perlindungan rahasia
- Keystore dan password **tidak pernah** berada di folder bersama, repository, log, riwayat build, atau argumen perintah Termux.
- Password opsional diingat: dibungkus **AES-256/GCM di Android Keystore** (kunci tidak bisa diekspor, hanya aplikasi ini yang bisa membukanya).
  Bila kunci pembungkus hilang, aplikasi hanya meminta password lagi; keystore tidak rusak.
- Array password dihapus (diisi nol) setelah dipakai; pesan galat tidak memuat password (diuji). Batasan: teks yang diketik di kolom
  isian adalah `String` Compose sehingga salinannya bisa bertahan di memori sampai dikumpulkan GC.
- `allowBackup="false"`: keystore tidak ikut backup otomatis Android, karena itu **cadangan manual wajib** (peringatan tampil di Keystore Manager,
  setelah membuat/mengimpor, saat menghapus, dan setelah menandatangani). Lihat `docs/BACKUP-KEYSTORE.md`.
- `.gitignore` menolak `*.jks`, `*.keystore`, `*.p12`, `*.pfx`.
- Build release tanpa keystore: kartu peringatan di layar Build menjelaskan bahwa hasilnya belum bertanda tangan.

### GitHub Actions (opsional, terpisah dari ponsel)
Bila secret `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` dibuat, **Run workflow** → `assembleRelease`/`bundleRelease` juga menghasilkan
berkas bertanda tangan (`apksigner` / `jarsigner`); tanpa secret, perilaku lama tetap (berkas tidak bertanda tangan). Keystore ditulis ke
`$RUNNER_TEMP`, dipakai, dan dihapus; tidak pernah di-upload. **Bagian CI ini belum pernah dijalankan.**

## Hasil pengujian nyata (lingkungan pengembangan, bukan HP)

| Pengujian | Hasil |
|---|---|
| Kompilasi `:core:signing` dengan Kotlin 2.1.21 terhadap apksig (rilis 7.x) | Lulus |
| Tes `:core:signing` (40): sertifikat self-signed dibaca parser JDK dan `keytool -list -v`; keystore keytool (RSA/EC) bisa dimuat; sign APK → verifikasi apksig v1+v2+v3; APK diubah 1 byte → gagal; masukan sampah/tanpa manifest ditolak tanpa keluaran; re-sign mengganti penanda tangan; AAB → diverifikasi `JarFile` JDK; AAB diubah → gagal; digest per entri di `CERT.SF`/`MANIFEST.MF` dihitung ulang dan cocok; nama panjang, unicode, entri STORED; tanda tangan lama AAB diganti; vault: password tersimpan terenkripsi (tidak ada teks polos di disk), kunci pembungkus hilang, duplikat, id berbahaya tidak bisa keluar folder, berkas rusak/yatim dilewati | **40 lulus, 0 gagal** |
| Tes mutasi (merusak: verifikasi, digest SF, cek duplikat, penyimpanan password polos, validasi id) | Tiap mutasi digagalkan tes |
| Tes domain Tahap 7 dan sebelumnya | 226 lulus (tidak berubah) |
| Integrasi: APK/AAB bertanda tangan lolos `ArtifactValidator`; APK `*-signed.apk` boleh dipasang, AAB tetap NOT_APK | Lulus |
| `SafArtifactStore.write`, `ApkSignCoordinator`, `AndroidKeystorePasswordProtector`, ViewModel | Dikompilasi terhadap `android.jar` API 35 |
| Layar Compose (`KeystoreManagerScreen`, dialog di `ApkManagerScreen`, `BuildScreen`), `AppContainer`, NavHost | **Tidak bisa dikompilasi di sini**; dicek statis (import, `R.string.*` di id dan en, tanda kurung). Import yang tidak terbukti di kode lama: `Checkbox`, `PasswordVisualTransformation`, `Icons.Filled.Android` (API standar Compose/extended icons). |
| `keytool`/`jarsigner`/`apksigner` dari build-tools, langkah CI | Tidak tersedia di sini; langkah CI hanya divalidasi sebagai YAML |

## Daftar uji perangkat (wajib sebelum mencentang Tahap 8)

- [ ] CI hijau (Unit test termasuk `:core:signing`, Build APK debug, lint)
- [ ] Buat keystore 2048-bit: selesai dalam beberapa detik; muncul pengingat cadangan; kartu menampilkan sidik jari
- [ ] **Ekspor** `.p12` lalu cek di komputer/Termux: `keytool -list -v -keystore file.p12 -storetype PKCS12` meminta password dan menampilkan alias + SHA-256 yang sama dengan di aplikasi
- [ ] Impor `.p12` dari Android Studio/JDK 17 (lihat catatan konversi di `BACKUP-KEYSTORE.md`); password salah ditolak dengan pesan jelas
- [ ] Build **Release** → di APK Manager APK ditandai belum bertanda tangan → **Tandatangani** menghasilkan `...-signed.apk`, laporan "valid" dengan v2/v3 = ya
- [ ] APK bertanda tangan **terpasang** di perangkat (dan memperbarui versi sebelumnya yang ditandatangani keystore yang sama)
- [ ] `apksigner verify --print-certs` (Termux) menampilkan SHA-256 yang sama dengan di aplikasi
- [ ] **Verifikasi tanda tangan** pada APK debug menunjukkan sertifikat debug; pada APK tak bertanda tangan menunjukkan tidak valid
- [ ] Build **AAB**, tandatangani, lalu `jarsigner -verify` (Termux) berhasil
- [ ] Password tersimpan: penandatanganan berikutnya tanpa mengetik; **Lupakan password** → diminta lagi; password salah → dialog muncul lagi
- [ ] Hapus aplikasi → pasang ulang: tidak ada keystore (sesuai desain) dan cadangan `.p12` bisa diimpor kembali
- [ ] Kartu "Penandatanganan release" muncul untuk Release/AAB; tanpa keystore menampilkan peringatan, dengan keystore menampilkan petunjuk
- [ ] (Opsional) isi 3 secret di GitHub lalu Run workflow `assembleRelease`; artefak `CreateApp-release-apk-signed` terverifikasi

## Keterbatasan yang diketahui

- Hanya PKCS#12 (`.p12`/`.pfx`). **JKS tidak didukung Android**; konversikan dengan `keytool` (perintahnya di `BACKUP-KEYSTORE.md`).
  PKCS#12 buatan JDK 17+ memakai enkripsi baru yang mungkin belum terbaca di Android lama; bila impor gagal, konversi dengan opsi `legacy`.
- Behavior `KeyStore("PKCS12")` Android (menyimpan/memuat) dan `JarFile` Android belum diuji; pada JDK sudah teruji.
- Kunci EC hanya bisa menandatangani APK dengan `minSdk >= 18` (batasan apksig); kunci RSA buatan aplikasi tidak terpengaruh.
- AAB ditandatangani skema JAR (v1) sesuai ketentuan Play; Play App Signing tetap memakai upload key yang Anda daftarkan sendiri.
- Berkas `...-signed.*` ada di `out/<id>/` dan akan terhapus oleh build berikutnya untuk proyek yang sama; ekspor bila perlu disimpan.
- Rotasi kunci (APK Signature Scheme v3 lineage) dan penandatanganan otomatis setelah build belum ada.
- Tidak ada autentikasi biometrik sebelum memakai password tersimpan.
