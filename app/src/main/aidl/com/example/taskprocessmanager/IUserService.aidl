package com.example.taskprocessmanager;

interface IUserService {
    // Transaction ID 16777114 wajib untuk destroy() (ketentuan Shizuku UserService)
    void destroy() = 16777114;

    // Satu baris per proses, dipisah tab:
    // pid ppid state cpuTicks rssKb threads startTicks uid oomAdj arch name
    String sampleProcesses() = 1;

    // Kirim sinyal ke proses. 0 = berhasil, selain itu kode errno.
    int killPid(int pid, int signal) = 2;

    // am force-stop <paket>. String kosong = berhasil, selain itu pesan galat.
    String forceStop(String pkg) = 3;

    // Baca file di bawah /proc/ saja (maks 64 KB).
    String readFile(String path) = 4;

    // Daftar layanan aktif, satu baris per layanan, dipisah tab:
    // komponen pid foreground(0/1) namaProses
    String listServices() = 5;

    // Memori GPU per proses. Baris pertama "#source=dumpsys" atau "#source=kgsl",
    // sisanya "pid \t bytes". String kosong = tidak tersedia di HP ini.
    String sampleGpu() = 6;

    // Jumlah frame yang sudah digambar tiap paket: "paket \t frames". Paket dipisah koma.
    String gfxFrames(String pkgs) = 7;

    // Terapkan mode ke satu aplikasi. mode: 0 Normal, 1 Efficiency, 2 Sleeping, 3 Beku, 4 Bebas.
    // Hasil: baris pertama "berhasil/total", baris berikutnya nama perintah yang gagal.
    String applyMode(String pkg, int mode) = 8;

    // Opsi pemantauan. Bit 0 = baca/tulis disk per proses (/proc/<pid>/io).
    void setOptions(int flags) = 9;

    // Total unduh/unggah per UID aplikasi: "uid \t rxBytes \t txBytes". Kosong = tidak tersedia.
    String sampleNet() = 10;

    // Baris "AudioPlaybackConfiguration" dari `dumpsys audio` (pemutar suara aktif).
    String audioPlayers() = 11;

    // Baris pencatat suara aktif dari `dumpsys audio` (aplikasi yang memakai mikrofon).
    String audioRecorders() = 12;

    // PSS (KB) per proses dari /proc/<pid>/smaps_rollup: "pid \t pssKb". Kosong = tidak terbaca.
    String samplePss() = 13;

    // Tujuan tautan simbolik, hanya untuk /proc/<pid>/exe. Kosong = tidak terbaca.
    String readLink(String path) = 14;

    // PID proses layanan ini sendiri. -1 = tidak diketahui (mode cadangan tanpa proses layanan).
    int getPid() = 15;
}
