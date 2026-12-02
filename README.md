# Task Process Manager

Aplikasi Android (Kotlin + Jetpack Compose + Shizuku) untuk melihat dan mengelola proses.
Bahasa: English dan Indonesia (bawaan mengikuti bahasa HP, bisa diubah di Settings).
Android 11 (API 30) ke atas.

## Membangun APK lewat GitHub (tanpa PC)

1. Unggah seluruh isi folder ini ke repositori GitHub (cabang `main`).
2. Buka tab **Actions**. Workflow **Build APK** berjalan otomatis (sekitar 5 menit).
   Bisa juga dijalankan manual lewat **Run workflow**.
3. Setelah hijau, buka halaman **Releases** di repositori. File `app-debug.apk` ada di sana.
4. Unduh dan pasang di HP. Android akan meminta izin "pasang dari sumber tidak dikenal" sekali.

Kalau build gagal, buka run yang merah, salin pesan error dari langkah **Build debug APK**,
lalu kirim ke Claude.

## Membangun di Android Studio

Buka folder ini lewat **Open**, tunggu Gradle sync, lalu **Run**.

## Menjalankan fitur proses

1. Pasang aplikasi Shizuku dan mulai lewat Wireless debugging (Android 11+) atau ADB.
2. Buka Task Process Manager, lalu beri izin Shizuku saat diminta.
3. Untuk menyimpan log, aktifkan "Akses semua file" di Settings.

## Fitur utama

- Pohon proses dengan dua tampilan (Settings): **Pohon Aplikasi** (bawaan) dan **Pohon Asli**.
- Label CPU dan RAM berwarna sesuai besar pemakaian.
- Seluruh tabel bergeser ke kiri-kanan bersama, termasuk kolom Nama.
- Menu klik dua kali: Kill Process, Kill Process Tree, Properti Proses. Di tab Background Process ada juga **Mode**
  (Efficiency, Sleeping, Beku, Bebas, Normal).
- Aplikasi ini tidak bisa mematikan dirinya sendiri.
