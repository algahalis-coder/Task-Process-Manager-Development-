package com.example.taskprocessmanager

import android.content.Context
import android.net.wifi.WifiManager
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Sandbox Jaringan untuk mabar offline. Satu objek = satu sesi untuk SATU Mini Aplikasi; hidup selama
 * Mini Aplikasi terbuka dan semua soket, kunci, dan daftar pemain dibuang saat stop().
 *
 * Halaman tidak pernah memegang soket, alamat IP, atau port: hanya protokol ruangan ini.
 * - Tuan rumah (1 HP): ServerSocket + siaran UDP "TPMR1" tiap detik; semua pesan dirutekan lewat tuan rumah.
 * - Tamu: mendengar siaran, memilih ruangan (id acak), menyambung dengan kode pasangan.
 * - Semua bingkai TCP dienkripsi AES-GCM; kunci = PBKDF2(kode pasangan, nonce siaran).
 * - Batas: 8 pemain, pesan 4 KB, 30 pesan/detik/sambungan, ruangan ditutup bila diam 30 menit.
 * Tidak ada jalur ke Shizuku/ADB.
 */
class OfflineNet(
    private val ctx: Context,
    private val appCode: String,
    private val onEvent: (JSONObject) -> Unit,
    private val onStopped: (String) -> Unit,
) {
    companion object {
        const val DISC_PORT = 45873
        const val MAX_PLAYERS = 8
        const val MAX_MSG = 4096
        const val IDLE_MS = 30 * 60_000L
        private const val MAX_FRAME = 8192
        private const val RATE_PER_SEC = 30
        private const val ITER = 20_000
        private const val ALPHA = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val rnd = SecureRandom()
        val gameOk = Regex("[a-z0-9._-]{1,40}")

        fun cleanNick(s: String?): String {
            val t = (s ?: "").filter { !it.isISOControl() }.trim().take(24)
            return t.ifEmpty { "Pemain" }
        }

        private fun deriveKey(code: String, saltHex: String): SecretKeySpec {
            val salt = saltHex.toByteArray(Charsets.UTF_8)
            val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val k = f.generateSecret(PBEKeySpec(code.toCharArray(), salt, ITER, 256)).encoded
            return SecretKeySpec(k, "AES")
        }

        private fun randomHex(n: Int): String {
            val b = ByteArray(n)
            rnd.nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }

        fun codeOk(c: String) = c.length == 6 && c.all { it in ALPHA }
    }

    private class Bucket {
        private var win = 0L
        private var n = 0
        @Synchronized
        fun allow(): Boolean {
            val now = System.currentTimeMillis()
            if (now - win >= 1000) { win = now; n = 0 }
            n++
            return n <= RATE_PER_SEC
        }
    }

    private class Peer(val id: String, val nick: String, val sock: Socket, val ins: DataInputStream, val out: DataOutputStream) {
        val bucket = Bucket()
    }

    private class Room(val rid: String, val addr: InetAddress, val port: Int, val nonce: String, var name: String, var count: Int, var max: Int) {
        @Volatile var seen = 0L
    }

    private class Pending(val nick: String) {
        val latch = CountDownLatch(1)
        @Volatile var accepted = false
    }

    @Volatile var running = false
        private set
    @Volatile var isHost = false
        private set

    private var game = ""
    private var roomName = ""
    private var hostNick = "Pemain"
    private var maxP = 4
    private var auto = true
    private var key: SecretKeySpec? = null
    private var code = ""
    private var nonce = ""

    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var mlock: WifiManager.MulticastLock? = null
    private val peers = ConcurrentHashMap<String, Peer>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val rooms = ConcurrentHashMap<String, Room>()
    private val ridOf = ConcurrentHashMap<String, String>()
    private val ridCounter = AtomicInteger(1)
    private val nextId = AtomicInteger(2)
    private var guestPeer: Peer? = null
    private var myId = "p1"
    @Volatile private var connecting = false
    @Volatile private var lastAct = 0L
    @Volatile private var lockUntil = 0L
    private val fails = ArrayList<Long>()
    private val hostBucket = Bucket()

    private var pool = Executors.newCachedThreadPool()
    private var sender = newSender()
    private var scheduler = Executors.newSingleThreadScheduledExecutor()

    private fun newSender() = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(300), ThreadPoolExecutor.DiscardPolicy())

    private fun emit(o: JSONObject) {
        try { onEvent(o) } catch (e: Exception) { /* halaman tidak boleh mengganggu jaringan */ }
    }

    private fun touch() { lastAct = System.currentTimeMillis() }

    // ---------- bingkai terenkripsi ----------

    private fun writeFrame(out: DataOutputStream, k: SecretKeySpec, j: JSONObject) {
        val iv = ByteArray(12)
        rnd.nextBytes(iv)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv))
        val ct = c.doFinal(j.toString().toByteArray(Charsets.UTF_8))
        val len = 12 + ct.size
        if (len > MAX_FRAME) throw IOException("terlalu besar")
        synchronized(out) {
            out.writeInt(len)
            out.write(iv)
            out.write(ct)
            out.flush()
        }
    }

    private fun readFrame(ins: DataInputStream, k: SecretKeySpec): JSONObject {
        val len = ins.readInt()
        if (len < 12 + 16 || len > MAX_FRAME) throw IOException("bingkai tidak sah")
        val buf = ByteArray(len)
        ins.readFully(buf)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, buf, 0, 12))
        val pt = c.doFinal(buf, 12, len - 12)
        return JSONObject(String(pt, Charsets.UTF_8))
    }

    private fun enqueue(p: Peer, j: JSONObject) {
        val k = key ?: return
        sender.execute {
            try { writeFrame(p.out, k, j) } catch (e: Exception) { dropPeer(p, "putus") }
        }
    }

    // ---------- jaringan ----------

    private fun broadcastAddrs(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        try {
            val en = NetworkInterface.getNetworkInterfaces()
            while (en != null && en.hasMoreElements()) {
                val ni = en.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) ia.broadcast?.let { if (it !in out) out.add(it) }
            }
        } catch (e: Exception) {
            // kosong
        }
        return out
    }

    private fun acquireLock() {
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            mlock = wm.createMulticastLock("tpm-mabar").also { it.setReferenceCounted(false); it.acquire() }
        } catch (e: Exception) {
            mlock = null
        }
    }

    // ---------- mulai ----------

    /** Tuan rumah: buka ruangan. Hasil: {ok, kode, nama, maks, saya} atau {gagal|ditolak}. */
    @Synchronized
    fun startHost(game: String, nick: String, roomName: String, maks: Int, auto: Boolean): JSONObject {
        if (running) return JSONObject().put("ditolak", "sudah aktif")
        if (!gameOk.matches(game)) return JSONObject().put("ditolak", "game tidak sah")
        val bc = broadcastAddrs()
        if (bc.isEmpty()) return JSONObject().put("gagal", "tidak ada Wi-Fi atau hotspot")
        return try {
            this.game = game
            this.hostNick = cleanNick(nick)
            this.roomName = cleanNick(roomName).ifEmpty { hostNick }
            this.maxP = maks.coerceIn(2, MAX_PLAYERS)
            this.auto = auto
            this.isHost = true
            this.myId = "p1"
            nonce = randomHex(8)
            var c = ""
            repeat(6) { c += ALPHA[rnd.nextInt(ALPHA.length)] }
            code = c
            key = deriveKey(code, nonce)
            val ss = ServerSocket(0)
            server = ss
            acquireLock()
            freshPools()
            running = true
            touch()
            pool.execute { acceptLoop(ss) }
            pool.execute { announceLoop() }
            startWatchdog()
            JSONObject().put("ok", true).put("kode", code).put("nama", this.roomName).put("maks", maxP).put("saya", "p1")
        } catch (e: Exception) {
            hardClose()
            JSONObject().put("gagal", e.message ?: "galat")
        }
    }

    /** Tamu: mulai mencari ruangan. */
    @Synchronized
    fun startGuest(game: String, nick: String): JSONObject {
        if (running) return JSONObject().put("ditolak", "sudah aktif")
        if (!gameOk.matches(game)) return JSONObject().put("ditolak", "game tidak sah")
        return try {
            this.game = game
            this.hostNick = cleanNick(nick)
            this.isHost = false
            val u = DatagramSocket(null)
            u.reuseAddress = true
            u.broadcast = true
            u.bind(InetSocketAddress(DISC_PORT))
            udp = u
            acquireLock()
            freshPools()
            running = true
            touch()
            pool.execute { listenLoop(u) }
            startWatchdog()
            JSONObject().put("ok", true).put("peran", 0)
        } catch (e: Exception) {
            hardClose()
            JSONObject().put("gagal", e.message ?: "galat")
        }
    }

    private fun freshPools() {
        try { pool.shutdownNow() } catch (e: Exception) { }
        try { sender.shutdownNow() } catch (e: Exception) { }
        try { scheduler.shutdownNow() } catch (e: Exception) { }
        pool = Executors.newCachedThreadPool()
        sender = newSender()
        scheduler = Executors.newSingleThreadScheduledExecutor()
    }

    private fun startWatchdog() {
        scheduler.scheduleWithFixedDelay({
            if (running && System.currentTimeMillis() - lastAct > IDLE_MS) stop("diam")
        }, 30, 30, TimeUnit.SECONDS)
    }

    // ---------- tuan rumah ----------

    private fun announceLoop() {
        val ds = try { DatagramSocket().also { it.broadcast = true } } catch (e: Exception) { return }
        val port = server?.localPort ?: return
        try {
            while (running) {
                val j = JSONObject().put("m", "TPMR1").put("g", game).put("n", roomName)
                    .put("c", peers.size + 1).put("x", maxP).put("p", port).put("s", nonce)
                val b = j.toString().toByteArray(Charsets.UTF_8)
                val targets = ArrayList<InetAddress>(broadcastAddrs())
                try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (e: Exception) { }
                for (t in targets) {
                    try { ds.send(DatagramPacket(b, b.size, t, DISC_PORT)) } catch (e: Exception) { }
                }
                Thread.sleep(1000)
            }
        } catch (e: Exception) {
            // berhenti
        } finally {
            try { ds.close() } catch (e: Exception) { }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s = try { ss.accept() } catch (e: Exception) { break }
            val now = System.currentTimeMillis()
            if (now < lockUntil || peers.size + pending.size >= maxP - 1) {
                try { s.close() } catch (e: Exception) { }
                continue
            }
            pool.execute { handleHostConn(s) }
        }
    }

    private fun noteFail() {
        synchronized(fails) {
            val now = System.currentTimeMillis()
            fails.add(now)
            fails.removeAll { now - it > 60_000L }
            if (fails.size >= 5) { lockUntil = now + 30_000L; fails.clear() }
        }
    }

    private fun playersJson(): JSONArray {
        val a = JSONArray()
        a.put(JSONObject().put("id", "p1").put("nama", hostNick))
        peers.values.sortedBy { it.id.substring(1).toIntOrNull() ?: 0 }.forEach { a.put(JSONObject().put("id", it.id).put("nama", it.nick)) }
        return a
    }

    private fun handleHostConn(s: Socket) {
        var peer: Peer? = null
        try {
            s.tcpNoDelay = true
            s.soTimeout = 8000
            val ins = DataInputStream(BufferedInputStream(s.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val k = key ?: run { s.close(); return }
            val hi = try { readFrame(ins, k) } catch (e: Exception) { noteFail(); s.close(); return }
            if (hi.optString("t") != "hi") { s.close(); return }
            fun refuse(why: String) {
                try { writeFrame(out, k, JSONObject().put("t", "no").put("w", why)) } catch (e: Exception) { }
                try { s.close() } catch (e: Exception) { }
            }
            if (hi.optString("g") != game) { refuse("game"); return }
            val nick = cleanNick(hi.optString("n"))
            val id = "p" + nextId.getAndIncrement()
            if (!auto) {
                val pd = Pending(nick)
                pending[id] = pd
                emit(JSONObject().put("aksi", "minta").put("id", id).put("nama", nick))
                val got = pd.latch.await(20, TimeUnit.SECONDS)
                pending.remove(id)
                if (!got || !pd.accepted) { refuse("ditolak"); return }
            }
            if (!running || peers.size >= maxP - 1) { refuse("penuh"); return }
            val p = Peer(id, nick, s, ins, out)
            writeFrame(out, k, JSONObject().put("t", "ok").put("id", id).put("p", playersJson()))
            peers[id] = p
            peer = p
            s.soTimeout = 0
            touch()
            val note = JSONObject().put("t", "in").put("id", id).put("n", nick)
            peers.values.filter { it.id != id }.forEach { enqueue(it, note) }
            emit(JSONObject().put("aksi", "masuk").put("id", id).put("nama", nick).put("pemain", playersJson()))
            hostReadLoop(p, k)
        } catch (e: Exception) {
            // putus
        } finally {
            peer?.let { dropPeer(it, "keluar") } ?: try { s.close() } catch (e: Exception) { }
        }
    }

    private fun hostReadLoop(p: Peer, k: SecretKeySpec) {
        while (running) {
            val m = try { readFrame(p.ins, k) } catch (e: Exception) { return }
            touch()
            if (m.optString("t") != "m" || !p.bucket.allow()) continue
            val d = m.opt("d") ?: JSONObject.NULL
            if (d.toString().toByteArray(Charsets.UTF_8).size > MAX_MSG) continue
            val to = m.optString("k", "semua")
            val relay = JSONObject().put("t", "m").put("f", p.id).put("k", to).put("d", d)
            when {
                to == "semua" -> {
                    emit(JSONObject().put("aksi", "pesan").put("dari", p.id).put("ke", "semua").put("data", d))
                    peers.values.filter { it.id != p.id }.forEach { enqueue(it, relay) }
                }
                to == "p1" -> emit(JSONObject().put("aksi", "pesan").put("dari", p.id).put("ke", "p1").put("data", d))
                else -> peers[to]?.let { enqueue(it, relay) }
            }
        }
    }

    private fun dropPeer(p: Peer, why: String) {
        if (!peers.remove(p.id, p)) {
            if (!isHost && p === guestPeer) { guestPeer = null }
            try { p.sock.close() } catch (e: Exception) { }
            return
        }
        try { p.sock.close() } catch (e: Exception) { }
        if (!running) return
        val note = JSONObject().put("t", "out").put("id", p.id)
        peers.values.forEach { enqueue(it, note) }
        emit(JSONObject().put("aksi", "keluar").put("id", p.id).put("nama", p.nick).put("sebab", why).put("pemain", playersJson()))
    }

    /** Tuan rumah: terima atau tolak tamu yang menunggu. */
    fun decide(id: String, accept: Boolean): JSONObject {
        if (!isHost) return JSONObject().put("ditolak", "bukan tuan rumah")
        val pd = pending[id] ?: return JSONObject().put("ditolak", "tidak ada permintaan")
        pd.accepted = accept
        pd.latch.countDown()
        return JSONObject().put("ok", true)
    }

    // ---------- tamu ----------

    private fun listenLoop(u: DatagramSocket) {
        val buf = ByteArray(512)
        while (running) {
            val pk = DatagramPacket(buf, buf.size)
            try { u.receive(pk) } catch (e: Exception) { return }
            try {
                val j = JSONObject(String(pk.data, 0, pk.length, Charsets.UTF_8))
                if (j.optString("m") != "TPMR1" || j.optString("g") != game) continue
                val port = j.optInt("p", 0)
                val nn = j.optString("s")
                if (port !in 1024..65535 || nn.length != 16) continue
                val k = pk.address.hostAddress + ":" + port
                val rid = ridOf.getOrPut(k) { "r" + ridCounter.getAndIncrement() }
                val r = rooms.getOrPut(rid) { Room(rid, pk.address, port, nn, "", 0, 0) }
                r.name = cleanNick(j.optString("n"))
                r.count = j.optInt("c", 1)
                r.max = j.optInt("x", 2)
                r.seen = System.currentTimeMillis()
            } catch (e: Exception) {
                // paket tidak sah diabaikan
            }
        }
    }

    /** Ruangan yang terlihat dalam 5 detik terakhir (tanpa alamat IP). */
    fun list(): JSONArray {
        val a = JSONArray()
        val now = System.currentTimeMillis()
        rooms.values.filter { now - it.seen <= 5000L }.sortedBy { it.rid.substring(1).toIntOrNull() ?: 0 }.forEach {
            a.put(JSONObject().put("id", it.rid).put("nama", it.name).put("pemain", it.count).put("maks", it.max))
        }
        return a
    }

    /** Tamu: sambung ke ruangan dengan kode pasangan. Hasil lewat cb (thread latar). */
    fun connect(rid: String, codeIn: String, cb: (JSONObject) -> Unit): JSONObject {
        if (!running || isHost) return JSONObject().put("ditolak", "bukan tamu")
        if (guestPeer != null) return JSONObject().put("ditolak", "sudah tersambung")
        if (connecting) return JSONObject().put("ditolak", "sedang menyambung")
        val c = codeIn.trim().uppercase()
        if (!codeOk(c)) return JSONObject().put("ditolak", "kode tidak sah")
        val room = rooms[rid]?.takeIf { System.currentTimeMillis() - it.seen <= 8000L }
            ?: return JSONObject().put("ditolak", "ruangan tidak ada")
        connecting = true
        pool.execute {
            var s: Socket? = null
            try {
                val k = deriveKey(c, room.nonce)
                s = Socket()
                s.connect(InetSocketAddress(room.addr, room.port), 5000)
                s.tcpNoDelay = true
                s.soTimeout = 30_000
                val ins = DataInputStream(BufferedInputStream(s.getInputStream()))
                val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                writeFrame(out, k, JSONObject().put("t", "hi").put("g", game).put("n", hostNick))
                val r = try { readFrame(ins, k) } catch (e: Exception) { throw IOException("kode salah atau ruangan tidak merespons") }
                if (r.optString("t") != "ok") throw IOException(
                    when (r.optString("w")) { "penuh" -> "ruangan penuh"; "ditolak" -> "ditolak tuan rumah"; "game" -> "game berbeda"; else -> "ditolak" },
                )
                key = k
                myId = r.optString("id", "p2")
                s.soTimeout = 0
                val p = Peer("p1", "Tuan rumah", s, ins, out)
                guestPeer = p
                touch()
                connecting = false
                cb(JSONObject().put("ok", true).put("saya", myId).put("pemain", r.optJSONArray("p") ?: JSONArray()))
                guestReadLoop(p, k)
                if (running) stop("putus")
            } catch (e: Exception) {
                connecting = false
                try { s?.close() } catch (e2: Exception) { }
                if (guestPeer == null) cb(JSONObject().put("gagal", e.message ?: "galat"))
            }
        }
        return JSONObject().put("ok", true)
    }

    private fun guestReadLoop(p: Peer, k: SecretKeySpec) {
        while (running) {
            val m = try { readFrame(p.ins, k) } catch (e: Exception) { return }
            touch()
            when (m.optString("t")) {
                "m" -> {
                    val d = m.opt("d") ?: JSONObject.NULL
                    emit(JSONObject().put("aksi", "pesan").put("dari", m.optString("f")).put("ke", m.optString("k")).put("data", d))
                }
                "in" -> emit(JSONObject().put("aksi", "masuk").put("id", m.optString("id")).put("nama", m.optString("n")))
                "out" -> emit(JSONObject().put("aksi", "keluar").put("id", m.optString("id")))
                "end" -> { stop("bubar"); return }
            }
        }
    }

    // ---------- kirim ----------

    /** Kirim data (JSON) ke "semua" atau satu id pemain. */
    fun send(dataJson: String, to: String): JSONObject {
        if (!running) return JSONObject().put("ditolak", "tidak aktif")
        if (dataJson.toByteArray(Charsets.UTF_8).size > MAX_MSG) return JSONObject().put("ditolak", "terlalu besar")
        val d = try { JSONTokener(dataJson).nextValue() ?: JSONObject.NULL } catch (e: Exception) { return JSONObject().put("ditolak", "bukan JSON") }
        val target = to.ifEmpty { "semua" }
        if (target != "semua" && !Regex("p[0-9]{1,2}").matches(target)) return JSONObject().put("ditolak", "tujuan tidak sah")
        if (!hostBucket.allow()) return JSONObject().put("ditolak", "terlalu cepat")
        touch()
        if (isHost) {
            val relay = JSONObject().put("t", "m").put("f", "p1").put("k", target).put("d", d)
            if (target == "semua") peers.values.forEach { enqueue(it, relay) }
            else {
                val p = peers[target] ?: return JSONObject().put("ditolak", "pemain tidak ada")
                enqueue(p, relay)
            }
        } else {
            val p = guestPeer ?: return JSONObject().put("ditolak", "belum tersambung")
            enqueue(p, JSONObject().put("t", "m").put("k", target).put("d", d))
        }
        return JSONObject().put("ok", true)
    }

    // ---------- berhenti ----------

    private fun hardClose() {
        running = false
        try { server?.close() } catch (e: Exception) { }
        try { udp?.close() } catch (e: Exception) { }
        server = null
        udp = null
        peers.values.forEach { try { it.sock.close() } catch (e: Exception) { } }
        guestPeer?.let { try { it.sock.close() } catch (e: Exception) { } }
        peers.clear()
        pending.values.forEach { it.latch.countDown() }
        pending.clear()
        rooms.clear()
        ridOf.clear()
        guestPeer = null
        key = null
        code = ""
        nonce = ""
        try { mlock?.release() } catch (e: Exception) { }
        mlock = null
        try { pool.shutdownNow() } catch (e: Exception) { }
        try { sender.shutdownNow() } catch (e: Exception) { }
        try { scheduler.shutdownNow() } catch (e: Exception) { }
    }

    /** Hentikan dan buang semuanya. Aman dipanggil berulang. Alasan: tutup | hentikan | diam | bubar | putus | selesai. */
    fun stop(reason: String) {
        synchronized(this) {
            if (!running) return
            running = false
        }
        val wasHost = isHost
        // Beri tahu pemain lain (usaha terbaik, singkat)
        if (wasHost && peers.isNotEmpty()) {
            val k = key
            val snapshot = peers.values.toList()
            if (k != null) {
                val t = Thread {
                    snapshot.forEach { try { writeFrame(it.out, k, JSONObject().put("t", "end")) } catch (e: Exception) { } }
                }
                t.start()
                try { t.join(300) } catch (e: Exception) { }
            }
        }
        hardClose()
        isHost = false
        if (reason != "tutup") emit(JSONObject().put("aksi", "bubar").put("sebab", reason))
        try { onStopped(reason) } catch (e: Exception) { }
    }
}
