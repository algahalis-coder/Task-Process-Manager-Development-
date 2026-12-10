package com.example.taskprocessmanager

/** Kamus bawaan: deskripsi proses sistem yang umum dan sama di hampir semua HP Android. */
object BuiltinDict {

    class Entry(val idLabel: String, val enLabel: String, val idInfo: String, val enInfo: String)

    private val exact: Map<String, Entry> = buildMap {
        fun add(names: List<String>, idL: String, enL: String, idI: String, enI: String) {
            val e = Entry(idL, enL, idI, enI)
            names.forEach { put(it, e) }
        }
        add(
            listOf("init"), "Induk sistem (init)", "System parent (init)",
            "Proses pertama yang berjalan saat HP menyala dan menjalankan semua layanan dasar. Jangan dimatikan.",
            "The first process after boot; it starts all basic services. Never stop it.",
        )
        add(
            listOf("zygote", "zygote64", "zygote32"), "Induk semua aplikasi", "Parent of all apps",
            "Semua aplikasi dibuat dengan menyalin proses ini supaya cepat terbuka.",
            "Every app is created by copying this process so apps open quickly.",
        )
        add(
            listOf("system_server"), "Inti Android (system_server)", "Android core (system_server)",
            "Menjalankan puluhan layanan inti: manajer aplikasi, jendela, daya, dan jaringan. Kalau mati, Android memulai ulang.",
            "Runs dozens of core services: app, window, power and network managers. If it dies, Android restarts.",
        )
        add(
            listOf("surfaceflinger"), "Pengatur tampilan layar", "Screen compositor",
            "Menggabungkan gambar semua aplikasi menjadi satu tampilan di layar.",
            "Combines the images of all apps into the picture shown on screen.",
        )
        add(
            listOf("lmkd"), "Penutup proses saat RAM habis", "Low-memory killer",
            "Menghentikan aplikasi latar belakang saat memori hampir habis.",
            "Stops background apps when memory runs low.",
        )
        add(listOf("logd"), "Pencatat log sistem", "System logger", "Mengumpulkan log (catatan kejadian) dari sistem dan aplikasi.", "Collects logs from the system and apps.")
        add(listOf("vold"), "Pengelola penyimpanan", "Storage manager", "Mengelola memori internal, kartu SD, dan USB.", "Manages internal storage, SD cards and USB drives.")
        add(listOf("netd"), "Pengelola jaringan", "Network manager", "Mengatur routing, firewall, dan DNS.", "Handles routing, firewall and DNS.")
        add(listOf("servicemanager"), "Direktori layanan sistem", "System service directory", "Daftar layanan yang bisa dipanggil aplikasi dan sistem (Binder).", "Directory of services apps and the system can call (Binder).")
        add(listOf("hwservicemanager"), "Direktori layanan perangkat keras", "Hardware service directory", "Daftar layanan HAL yang menghubungkan Android ke perangkat keras.", "Directory of HAL services that connect Android to hardware.")
        add(listOf("vndservicemanager"), "Direktori layanan vendor", "Vendor service directory", "Daftar layanan milik pabrikan.", "Directory of manufacturer services.")
        add(listOf("adbd"), "Daemon ADB (debugging)", "ADB daemon (debugging)", "Menerima sambungan Android Debug Bridge, termasuk Debugging Nirkabel.", "Accepts Android Debug Bridge connections, including Wireless Debugging.")
        add(listOf("installd"), "Pemasang aplikasi", "App installer helper", "Membantu memasang aplikasi dan mengelola datanya.", "Helps install apps and manage their data.")
        add(listOf("keystore", "keystore2"), "Penyimpanan kunci keamanan", "Security key store", "Menyimpan kunci enkripsi dan kredensial dengan aman.", "Stores encryption keys and credentials securely.")
        add(listOf("statsd"), "Pengumpul statistik sistem", "System statistics collector", "Mengumpulkan data statistik penggunaan sistem.", "Collects system usage statistics.")
        add(listOf("traced", "traced_probes"), "Perekam jejak kinerja", "Performance tracer", "Bagian dari Perfetto, alat perekam jejak kinerja sistem.", "Part of Perfetto, the system performance tracer.")
        add(listOf("storaged"), "Pemantau penyimpanan", "Storage monitor", "Memantau pemakaian baca/tulis penyimpanan.", "Monitors storage read/write usage.")
        add(listOf("tombstoned"), "Penyimpan laporan crash", "Crash report saver", "Menyimpan laporan saat sebuah program native mogok.", "Saves reports when a native program crashes.")
        add(listOf("gatekeeperd"), "Penjaga kunci layar", "Lock screen gatekeeper", "Memeriksa PIN, pola, atau kata sandi layar kunci.", "Verifies the lock screen PIN, pattern or password.")
        add(listOf("audioserver"), "Server audio", "Audio server", "Mengelola suara masuk dan keluar.", "Manages audio input and output.")
        add(listOf("cameraserver"), "Server kamera", "Camera server", "Mengatur akses aplikasi ke kamera.", "Controls app access to the camera.")
        add(listOf("media.codec", "media.swcodec", "media.extractor", "mediaserver"), "Layanan media", "Media service", "Memproses (decode) video dan audio.", "Decodes video and audio.")
        add(listOf("wificond"), "Pengelola Wi-Fi", "Wi-Fi manager", "Mengatur pemindaian dan sambungan Wi-Fi.", "Handles Wi-Fi scanning and connections.")
        add(listOf("kthreadd"), "Pembuat thread kernel", "Kernel thread creator", "Induk semua thread kernel. Bukan aplikasi.", "Parent of all kernel threads. Not an app.")
        add(listOf("kworker"), "Pekerja kernel", "Kernel worker", "Thread internal kernel untuk tugas latar belakang. Bukan aplikasi.", "Internal kernel thread for background work. Not an app.")
        add(listOf("ksoftirqd"), "Penangan interupsi lunak kernel", "Kernel soft-IRQ handler", "Thread kernel yang menangani interupsi lunak. Bukan aplikasi.", "Kernel thread handling soft interrupts. Not an app.")
        add(listOf("migration"), "Pemindah beban antar inti CPU", "CPU load migrator", "Thread kernel yang memindahkan tugas antar inti CPU.", "Kernel thread that moves tasks between CPU cores.")
        add(listOf("kswapd0", "kswapd1"), "Pengelola memori kernel", "Kernel memory reclaimer", "Membebaskan memori saat RAM mulai penuh.", "Frees memory when RAM runs low.")
        add(listOf("kcompactd0"), "Pemadat memori kernel", "Kernel memory compactor", "Merapikan memori supaya blok besar tersedia.", "Defragments memory so large blocks are available.")
        add(listOf("jbd2"), "Jurnal sistem berkas", "Filesystem journal", "Menjaga data berkas tetap aman saat HP mati mendadak.", "Keeps file data safe after sudden power loss.")
        add(listOf("irq"), "Penangan interupsi kernel", "Kernel IRQ handler", "Thread kernel untuk interupsi perangkat keras.", "Kernel thread for hardware interrupts.")
        add(listOf("cpuhp"), "Pengelola inti CPU", "CPU hotplug", "Menghidupkan dan mematikan inti CPU.", "Turns CPU cores on and off.")
        add(listOf("watchdog"), "Pengawas kernel", "Kernel watchdog", "Mendeteksi kalau sistem macet.", "Detects when the system hangs.")
    }

    private val prefixes: List<Pair<String, Entry>> = listOf(
        "android.hardware." to Entry(
            "Jembatan perangkat keras (HAL)", "Hardware bridge (HAL)",
            "Menghubungkan Android ke komponen perangkat keras seperti audio, kamera, dan sensor.",
            "Connects Android to hardware such as audio, camera and sensors.",
        ),
        "vendor." to Entry(
            "Layanan pabrikan", "Manufacturer service",
            "Layanan khusus dari pabrikan HP atau chip. Fungsinya berbeda di tiap HP.",
            "A service from the phone or chip maker. What it does differs per phone.",
        ),
        "rcu_" to Entry(
            "Pembersih memori kernel (RCU)", "Kernel memory cleaner (RCU)",
            "Thread kernel untuk pembersihan struktur data. Bukan aplikasi.",
            "Kernel thread that cleans up data structures. Not an app.",
        ),
    )

    /** Proses jendela Mini Aplikasi (<paket>:mini). */
    val mini = Entry(
        "Task HTML Applications", "Task HTML Applications",
        "Menjalankan Mini Aplikasi (HTML) di jendela terpisah. Semua Mini Aplikasi berbagi proses ini.",
        "Runs Mini Apps (HTML) in separate windows. All Mini Apps share this process.",
    )

    private fun base(name: String): String {
        val n = name.trim()
        if (n.startsWith("[") && n.endsWith("]")) {
            // thread kernel: [kworker/0:1] -> kworker
            return n.substring(1, n.length - 1).substringBefore('/').substringBefore(':')
        }
        return n.substringBefore(' ').substringAfterLast('/')
    }

    fun lookup(name: String): Entry? {
        val b = base(name)
        if (b.isEmpty()) return null
        exact[b]?.let { return it }
        return prefixes.firstOrNull { b.startsWith(it.first) }?.second
    }
}
