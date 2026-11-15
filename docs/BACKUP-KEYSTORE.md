# Backup keystore (WAJIB)

Keystore adalah identitas aplikasi Anda. **Hilang = tidak bisa lagi memperbarui aplikasi yang sudah terpasang atau dipublikasikan**
(Android menolak pembaruan yang ditandatangani kunci berbeda; Play Store hanya menerima upload key yang terdaftar). Tidak ada yang bisa memulihkannya,
termasuk pengembang aplikasi ini.

Create App menyimpan keystore di folder privat aplikasi dan **tidak ikut backup otomatis Android**. Menghapus aplikasi atau membersihkan datanya
menghapus keystore. Karena itu:

1. Setelah membuat/mengimpor, ketuk **Ekspor sekarang** (atau **Cadangkan** di kartu keystore) dan simpan `.p12` di **dua tempat** berbeda
   (mis. penyimpanan cloud pribadi + komputer/flashdisk). Jangan di repository GitHub, sekalipun private.
2. Catat **password** dan **alias** di tempat terpisah dari berkas `.p12` (pengelola password lebih baik daripada catatan biasa).
3. Catat **sidik jari SHA-256** (ketuk di kartu untuk menyalin). Dengannya Anda bisa memastikan cadangan benar-benar keystore yang sama.
4. Uji cadangan: di Termux, `keytool -list -v -keystore keystore.p12 -storetype PKCS12` harus meminta password dan menampilkan SHA-256 yang sama.

## Mengimpor dari Android Studio / JKS

Android hanya membaca PKCS#12. Ubah JKS lama di Termux (butuh JDK):

```sh
keytool -importkeystore -srckeystore lama.jks -srcstoretype JKS \
        -destkeystore baru.p12 -deststoretype PKCS12
```

Bila impor `.p12` hasil JDK 17+ ditolak di perangkat Anda, buat versi kompatibel lama:

```sh
keytool -importkeystore -srckeystore lama.jks -destkeystore baru.p12 -deststoretype PKCS12 \
        -J-Dkeystore.pkcs12.legacy
```

Password kunci dan password keystore harus sama pada PKCS#12 (aplikasi memakai satu password).

## Memakai di komputer / CI

```sh
apksigner sign --ks keystore.p12 --ks-key-alias ALIAS --out app-signed.apk app-unsigned.apk
base64 -w0 keystore.p12      # isi secret GitHub KEYSTORE_BASE64 (Settings > Secrets and variables > Actions)
```

Secret yang dipakai workflow: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`. Jangan pernah meletakkan keystore atau password di repository.
