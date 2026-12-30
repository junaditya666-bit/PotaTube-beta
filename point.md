# PotaTube: point.md (serah-terima antar akun)

Diperbarui: 30 Des 2026. Versi app: **2.3.0.beta** (versionCode 230).

## Proyek
- App Android (Kotlin + Jetpack Compose), repo GitHub: PotaTube1b.
- Build: GitHub Actions `.github/workflows/build.yml` -> `gradle :app:assembleRelease` -> artifact `PotaTube-apk`.
- Aturan: jangan ubah versi file/dependensi yang sudah ada (Gradle 8.14.3, AGP 8.13.2, Kotlin 2.4.21, Media3 1.8.0, dll).

## Status: semua sudah ditulis di kode, BELUM dikompilasi/diuji
- [x] Buffer ala YouTube: DASH video+audio terpisah, mulai putar 0,5 dtk, buffer depan 90 dtk, belakang 30 dtk, Cronet (HTTP/3), SimpleCache 200 MB.
- [x] Kapsul mini navbar: efek melar liquid glass saat ditekan/digeser (NavBar.kt).
- [x] Fix kapsul nyangkut Pengguna -> Beranda (Beranda tetap hidup, animasi ganda dihapus).
- [x] Ukuran shadow tombol diperkecil, opasitas tetap (Glass.kt).
- [x] Tombol chat global hanya di Beranda.
- [x] Kapsul search disamakan dengan tombol lain (46x38).
- [x] Transisi chat: kapsul meluncur ke tengah dan membesar, dan sebaliknya (ChatMorph).
- [x] Multi-akun: ketuk @username di tab Pengguna (Cloud.kt, Profile.kt).
- [x] Beranda tidak refresh otomatis kecuali app dihapus dari recents.
- [x] APK rilis (bukan debug), tanda tangan sama (debug.p12) sehingga bisa menimpa app lama.
- [x] Chat PotaTube di video/Shorts dihapus; hanya komentar YouTube + balasan.

## Dependensi baru
- androidx.media3:media3-datasource-cronet (versi Media3 yang sama)
- com.google.android.gms:play-services-cronet:18.1.0

## Cek di HP setelah build
1. Video biasa dan Shorts bisa diputar, ganti resolusi, geser mundur.
2. Navbar: tahan, geser, lalu lompat Pengguna -> Beranda.
3. Buka/tutup chat global.
4. Login akun kedua, pindah akun, log out.
5. Keluar-masuk app (Beranda tetap), lalu hapus dari recents (Beranda refresh).
6. Komentar: buka balasan.

## Catatan
- Jika build Actions gagal, kirim log error-nya.
- Android tetap bisa mematikan proses di latar; Beranda dipulihkan dari simpanan. Agar proses tidak pernah dimatikan butuh notifikasi permanen (belum dibuat).
- Cronet hanya aktif di HP dengan Google Play Services; selain itu pakai HTTP biasa.

## Perubahan 30 Des 2026 (belum dikompilasi)
- Nama tampilan app jadi FurinPlay (applicationId tetap com.potatube.app; semua versi tidak diubah).
- Foto profil di komentar video/Shorts (Avatar di Ui.kt, cadangan dari channel penulis).
- Tombol bulat 38 dp termasuk layar penuh; putar/jeda tetap lebih besar (ukuran asli).
