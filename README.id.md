# Task Process Manager

[English](README.md) | **Bahasa Indonesia**

Aplikasi Android untuk melihat dan mengelola proses di HP, seperti Task Manager di komputer.
Dibangun dengan Kotlin, Jetpack Compose, dan Shizuku. Dirancang dan dibuat lewat HP, tanpa PC.

- Bahasa: English dan Indonesia (bawaan mengikuti bahasa HP, bisa diubah di Settings).
- Android 11 (API 30) ke atas.
- Prinsip: aplikasi ini untuk pemakaian wajar. Fitur yang mengubah sistem punya pengaman dan cara memulihkan.
  **Aplikasi lain, termasuk Mini Aplikasi, tidak pernah mendapat akses Shizuku atau ADB lewat Task Process Manager.**

## Fitur dasar

### Proses
- Daftar proses berbentuk pohon, dengan dua tampilan (Settings): **Pohon Aplikasi** (bawaan) dan **Pohon Asli**.
- Tiap baris menampilkan CPU dan RAM sendiri, berwarna sesuai besar pemakaian. Seluruh tabel bergeser kiri-kanan bersama.
- Aplikasi pengguna tampil dengan nama dan ikon. Nama proses bisa kamu beri label sendiri.
- Menu klik dua kali atau tekan lama: Kill Process, Kill Process Tree, Properti Proses.
- Aplikasi ini tidak bisa mematikan dirinya sendiri, dan proses sistem tidak bisa dimatikan.
- Bilah **Penggunaan Total** di halaman Process: CPU, Memori, Grafis, Disk, dan Jaringan.

### Halaman lain
- **Detail Process**, **Service**, **Background Process**, dan **Log**.
- **Background Process** punya **Mode** per aplikasi (Efficiency, Sleeping, Beku, Bebas, Normal), dengan pengaman dan cara memulihkan.
- **Performance Phone**: grafik pemakaian dan tab **Audio** (perangkat keluaran dan masukan, volume, serta meter level suara dengan angka dB). Tab Audio hanya membaca, tidak mengubah apa pun.
- Kolom opsional: baca/tulis disk dan jaringan per aplikasi, serta PSS.

### Pendukung
- **Kamus Aplikasi**: deskripsi dan info aplikasi buatanmu sendiri, ditambah kamus bawaan.
- **Log** tersimpan di `/Task Process Manager/log/`. Log lama dipindah ke TMP otomatis, lalu dihapus.
- **Pencadangan** dan kunci aplikasi.
- **Mode Lite / Biasa** untuk menghemat tenaga.
- **New Task**: penjelajah folder hanya-lihat (pratinjau), tempat membuat Mini Aplikasi.

## Mini Aplikasi

Mini Aplikasi adalah halaman HTML yang dijalankan sebagai aplikasi kecil di dalam Task Process Manager.

- Buat dari file `.html` atau `.packhtml` lewat **Jadikan Aplikasi** di New Task. Paling banyak 3 Mini Aplikasi berjalan bersamaan.
- Tiap Mini Aplikasi punya alamat lokal sendiri (`https://<kode>.taskpro.localhost/...`) yang hanya dilayani Task Process Manager.
  Datanya terpisah dari Mini Aplikasi lain, dan tidak ada server atau port yang terbuka.
- **Izin per aplikasi**, bisa dicabut kapan saja: Internet (satu situs per aplikasi), Penyimpanan (hanya baca), Media (pemilih foto), dan Notifikasi.
- **Jembatan `TPM`** untuk halaman lokal: notifikasi biasa, latar belakang, info, senyap, dan **notifikasi media** (dengan sampul),
  informasi proses (hanya baca), Events, serta **Pulihkan Sesi Aplikasi** setelah aplikasi tertutup tidak wajar.
- **Perbarui Mini Aplikasi** dengan riwayat versi, dan bisa dikembalikan ke versi sebelumnya.
- **Unduhan** sendiri: 10 bagian paralel, antrean, dan lanjut otomatis.
- Mode gambar dalam gambar (PiP), tetap menyala, orientasi, dan **Audio Web: Biasa / Latensi Rendah** per aplikasi.
- **Events** dicatat per aplikasi (besar dan kecil) dan dibersihkan otomatis.
- **APC (Kebijakan Koneksi Aplikasi)**: pertukaran data dengan aplikasi lain lewat pairing kode dan persetujuanmu.
  Hanya data, tidak pernah perintah sistem.

## Menjalankan fitur proses

1. Pasang aplikasi Shizuku dan mulai lewat Wireless debugging (Android 11+) atau ADB.
2. Buka Task Process Manager, lalu beri izin Shizuku saat diminta.
3. Untuk menyimpan log, aktifkan "Akses semua file" di Settings.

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
