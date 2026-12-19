package com.example.taskprocessmanager

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Base64
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.Mac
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

    private class Bucket(private val limit: Int = RATE_PER_SEC) {
        private var win = 0L
        private var n = 0
        @Synchronized
        fun allow(): Boolean {
            val now = System.currentTimeMillis()
            if (now - win >= 1000) { win = now; n = 0 }
            n++
            return n <= limit
        }
    }

    private class Peer(
        val id: String, val nick: String, val sock: Socket, val ins: DataInputStream, val out: DataOutputStream,
        val rs: String = "",
    ) {
        val bucket = Bucket()
        val chatB = Bucket(3)
        val dataB = Bucket(10)
        val fileLock = Any()
        val ip: String = try { sock.inetAddress?.hostAddress.orEmpty() } catch (e: Exception) { "" }
        @Volatile var left = false
    }

    private class Held(val nick: String, val rs: String, val until: Long)

    private class InFile(val kind: String, val name: String, val size: Int, val hash: String, val skip: Boolean) {
        val buf = ByteArrayOutputStream()
        var next = 0
    }

    private class Room(val rid: String, val addr: InetAddress, val port: Int, val nonce: String, var name: String, var count: Int, var max: Int, var sid: String = "") {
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

    // Server Virtual
    @Volatile private var sid = ""
    @Volatile private var sdir: File? = null
    private var myRs = ""
    private val held = ConcurrentHashMap<String, Held>()
    private val banned = java.util.Collections.synchronizedSet(HashSet<String>())
    private val chatLog = ArrayList<JSONObject>()
    private val muted = java.util.Collections.synchronizedSet(HashSet<String>())
    private val roster = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
    @Volatile private var autoResume: ServerStore.Resume? = null
    @Volatile private var reconnecting = false
    @Volatile private var inFile: InFile? = null
    private val chatBucket = Bucket(3)
    private val dataBucket = Bucket(10)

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

    private fun jsonText(v: Any?): String {
        val s = JSONArray().put(v ?: JSONObject.NULL).toString()
        return s.substring(1, s.length - 1)
    }

    private fun hmacHex(secret: String, msg: String): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return m.doFinal(msg.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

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

    // ---------- info Server Virtual ----------

    private fun playersNow(): JSONArray {
        if (isHost) return playersJson()
        val a = JSONArray()
        synchronized(roster) { roster.forEach { (id, n) -> a.put(JSONObject().put("id", id).put("nama", n)) } }
        return a
    }

    private fun writeRoominfo() {
        val d = sdir ?: return
        try {
            val old = ServerStore.readJson(d, "Roominfo.json")
            ServerStore.writeJson(d, "Roominfo.json", JSONObject().put("nama", roomName).put("game", game).put("maks", maxP)
                .put("pemain", playersNow()).put("dibuat", old.optLong("dibuat", System.currentTimeMillis())))
        } catch (e: Exception) {
            // abaikan
        }
    }

    private fun setupServer(newSid: String, role: String): Boolean {
        ServerStore.sweep(ctx, appCode)
        val d = ServerStore.ensure(ctx, appCode, newSid) ?: return false
        sid = newSid
        sdir = d
        ServerStore.markAlive(d)
        ServerStore.updateInfo(d) {
            it.put("peran", role).put("game", game).put("batas", JSONObject()
                .put("data", ServerStore.MAX_DATA_BYTES).put("aset", ServerStore.ASSET_TOTAL).put("berkas", ServerStore.FILE_TOTAL))
        }
        writeRoominfo()
        return true
    }

    fun serverId(): String = if (running) sid else ""
    fun serverDir(): File? = if (running) sdir else null

    /** Ringkasan Server Virtual untuk halaman. Tidak pernah memuat IP, port, kunci, atau rahasia. */
    fun info(): JSONObject {
        if (!running) return JSONObject().put("aktif", false)
        val d = sdir
        val o = JSONObject().put("aktif", true).put("id", sid).put("peran", if (isHost) "tuan rumah" else "tamu")
            .put("ruangan", roomName).put("saya", myId).put("pemain", playersNow()).put("maks", maxP)
        if (isHost && held.isNotEmpty()) {
            val a = JSONArray()
            held.forEach { (id, h) -> a.put(JSONObject().put("id", id).put("nama", h.nick).put("sisaDetik", maxOf(0L, (h.until - System.currentTimeMillis()) / 1000))) }
            o.put("terputus", a)
        }
        if (d != null) {
            o.put("data", JSONObject().put("jumlah", ServerStore.dataCount(d)).put("ukuran", ServerStore.dataSize(d)).put("batas", ServerStore.MAX_DATA_BYTES))
            o.put("aset", JSONObject().put("jumlah", ServerStore.fileNames(d, "a").size).put("ukuran", ServerStore.kindBytes(d, "a")).put("batas", ServerStore.ASSET_TOTAL))
            o.put("berkas", JSONObject().put("jumlah", ServerStore.fileNames(d, "f").size).put("ukuran", ServerStore.kindBytes(d, "f")).put("batas", ServerStore.FILE_TOTAL))
        }
        o.put("sambungan", if (isHost) "baik" else if (reconnecting) "menyambung" else if (guestPeer != null) "baik" else "putus")
        o.put("diam", (System.currentTimeMillis() - lastAct) / 1000)
        return o
    }

    // ---------- mulai ----------

    /** Tuan rumah: buka ruangan. Hasil: {ok, kode, nama, maks, saya, server} atau {gagal|ditolak}. */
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
            setupServer(randomHex(6), "tuan rumah")
            val ss = ServerSocket(0)
            server = ss
            acquireLock()
            freshPools()
            running = true
            touch()
            pool.execute { acceptLoop(ss) }
            pool.execute { announceLoop() }
            startWatchdog()
            JSONObject().put("ok", true).put("kode", code).put("nama", this.roomName).put("maks", maxP).put("saya", "p1").put("server", sid)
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
            ServerStore.sweep(ctx, appCode)
            autoResume = ServerStore.findResume(ctx, appCode, game)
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
            JSONObject().put("ok", true).put("peran", 0).put("menyambungKembali", autoResume != null)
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
                    .put("c", peers.size + held.size + 1).put("x", maxP).put("p", port).put("s", nonce).put("i", sid)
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
            val ip = try { s.inetAddress?.hostAddress.orEmpty() } catch (e: Exception) { "" }
            if (now < lockUntil || peers.size + pending.size >= maxP - 1 || ip in banned) {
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
        held.entries.sortedBy { it.key.substring(1).toIntOrNull() ?: 0 }.forEach { a.put(JSONObject().put("id", it.key).put("nama", it.value.nick).put("terputus", true)) }
        return a
    }

    private fun nickOf(id: String): String = when {
        id == myId && !isHost -> hostNick
        id == "p1" && isHost -> hostNick
        else -> peers[id]?.nick ?: held[id]?.nick ?: roster[id] ?: "Pemain"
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
            val t = hi.optString("t")
            if (t != "hi" && t != "re") { s.close(); return }
            fun refuse(why: String) {
                try { writeFrame(out, k, JSONObject().put("t", "no").put("w", why)) } catch (e: Exception) { }
                try { s.close() } catch (e: Exception) { }
            }
            val rejoin = t == "re"
            val id: String
            val nick: String
            val rs: String
            if (rejoin) {
                val rid = hi.optString("id")
                val h = held[rid]
                if (h == null || hi.optString("i") != sid || h.until < System.currentTimeMillis()) { refuse("tidak ada"); return }
                val ch = randomHex(16)
                writeFrame(out, k, JSONObject().put("t", "ch").put("c", ch))
                val pr = readFrame(ins, k)
                val want = hmacHex(h.rs, ch)
                if (pr.optString("t") != "pr" || !MessageDigest.isEqual(want.toByteArray(), pr.optString("h").toByteArray())) {
                    noteFail(); refuse("tidak sah"); return
                }
                if (!held.remove(rid, h)) { refuse("tidak ada"); return }
                id = rid; nick = h.nick; rs = h.rs
            } else {
                if (hi.optString("g") != game) { refuse("game"); return }
                nick = cleanNick(hi.optString("n"))
                id = "p" + nextId.getAndIncrement()
                if (!auto) {
                    val pd = Pending(nick)
                    pending[id] = pd
                    emit(JSONObject().put("aksi", "minta").put("id", id).put("nama", nick))
                    val got = pd.latch.await(20, TimeUnit.SECONDS)
                    pending.remove(id)
                    if (!got || !pd.accepted) { refuse("ditolak"); return }
                }
                if (!running || peers.size + held.size >= maxP - 1) { refuse("penuh"); return }
                rs = randomHex(16)
            }
            val p = Peer(id, nick, s, ins, out, rs)
            val ok = JSONObject().put("t", "ok").put("id", id).put("p", playersJson()).put("sv", sid).put("rn", roomName).put("mx", maxP).put("re", rejoin)
            if (!rejoin) ok.put("rs", rs)
            writeFrame(out, k, ok)
            sendSnapshot(p, k, !rejoin)
            peers[id] = p
            peer = p
            s.soTimeout = 0
            touch()
            val note = JSONObject().put("t", if (rejoin) "back" else "in").put("id", id).put("n", nick)
            peers.values.filter { it.id != id }.forEach { enqueue(it, note) }
            writeRoominfo()
            emit(JSONObject().put("aksi", if (rejoin) "kembali" else "masuk").put("id", id).put("nama", nick).put("pemain", playersJson()))
            hostReadLoop(p, k)
        } catch (e: Exception) {
            // putus
        } finally {
            peer?.let { dropPeer(it, "keluar") } ?: try { s.close() } catch (e: Exception) { }
        }
    }

    /** Kirim data, aset, berkas, dan (bila baru masuk) riwayat chat ke satu pemain. */
    private fun sendSnapshot(p: Peer, k: SecretKeySpec, withChat: Boolean) {
        val d = sdir ?: return
        for (kk in ServerStore.dataKeys(d)) {
            val v = ServerStore.dataGet(d, kk) ?: continue
            val parsed = try { JSONTokener(v).nextValue() } catch (e: Exception) { continue }
            writeFrame(p.out, k, JSONObject().put("t", "sv").put("f", "p1").put("k", kk).put("v", parsed ?: JSONObject.NULL).put("h", 1))
        }
        for (kind in listOf("a", "f")) for (n in ServerStore.fileNames(d, kind)) pushFile(p, k, kind, n)
        if (withChat) {
            val hist = synchronized(chatLog) { chatLog.filter { !it.optBoolean("pribadi") }.takeLast(50) }
            for (h in hist) {
                writeFrame(p.out, k, JSONObject().put("t", "c").put("f", h.optString("dari")).put("n", h.optString("nama")).put("x", h.optString("teks"))
                    .put("k", "semua").put("w", h.optLong("waktu")).put("h", 1))
            }
        }
    }

    private fun pushFile(p: Peer, k: SecretKeySpec, kind: String, name: String) {
        val d = sdir ?: return
        val b = ServerStore.readFile(d, kind, name) ?: return
        synchronized(p.fileLock) {
            writeFrame(p.out, k, JSONObject().put("t", "fh").put("kd", kind).put("n", name).put("z", b.size).put("h", ServerStore.sha256(b)))
            var o = 0
            var i = 0
            while (o < b.size) {
                val n = minOf(4096, b.size - o)
                writeFrame(p.out, k, JSONObject().put("t", "fc").put("i", i).put("b", Base64.encodeToString(b, o, n, Base64.NO_WRAP)))
                o += n
                i++
            }
            writeFrame(p.out, k, JSONObject().put("t", "fe"))
        }
    }

    private fun hostReadLoop(p: Peer, k: SecretKeySpec) {
        while (running) {
            val m = try { readFrame(p.ins, k) } catch (e: Exception) { return }
            touch()
            when (m.optString("t")) {
                "m" -> {
                    if (!p.bucket.allow()) continue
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
                "c" -> {
                    if (!p.chatB.allow()) continue
                    val text = cleanChat(m.optString("x"))
                    val to = m.optString("k", "semua")
                    if (text.isEmpty() || (to != "semua" && !Regex("p[0-9]{1,2}").matches(to))) continue
                    hostRelayChat(p.id, text, to)
                }
                "sv" -> {
                    if (!p.dataB.allow()) continue
                    val d = sdir ?: continue
                    val kk = m.optString("k")
                    val text = jsonText(m.opt("v"))
                    if (ServerStore.dataPut(d, kk, text) != null) continue
                    val relay = JSONObject().put("t", "sv").put("f", p.id).put("k", kk).put("v", m.opt("v") ?: JSONObject.NULL)
                    peers.values.filter { it.id != p.id }.forEach { enqueue(it, relay) }
                    emit(JSONObject().put("aksi", "data").put("kunci", kk).put("nilai", m.opt("v") ?: JSONObject.NULL).put("dari", p.id))
                }
                "sd" -> {
                    if (!p.dataB.allow()) continue
                    val d = sdir ?: continue
                    val kk = m.optString("k")
                    if (!ServerStore.dataDel(d, kk)) continue
                    val relay = JSONObject().put("t", "sd").put("f", p.id).put("k", kk)
                    peers.values.filter { it.id != p.id }.forEach { enqueue(it, relay) }
                    emit(JSONObject().put("aksi", "data").put("kunci", kk).put("hapus", true).put("dari", p.id))
                }
                "bye" -> { p.left = true; return }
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
        if (!p.left && p.rs.isNotEmpty()) {
            // putus tak terduga: kursi ditahan 5 menit, pemain boleh masuk lagi dengan ID Server + rahasia sambung ulang
            val until = System.currentTimeMillis() + ServerStore.GRACE_MS
            val h = Held(p.nick, p.rs, until)
            held[p.id] = h
            peers.values.forEach { enqueue(it, JSONObject().put("t", "tmp").put("id", p.id)) }
            writeRoominfo()
            emit(JSONObject().put("aksi", "terputus").put("id", p.id).put("nama", p.nick).put("batas", ServerStore.GRACE_MS / 1000).put("pemain", playersJson()))
            try {
                scheduler.schedule({
                    val cur = held[p.id]
                    if (cur === h && running) { held.remove(p.id, h); finalDrop(p.id, p.nick, "waktu habis") }
                }, ServerStore.GRACE_MS + 500, TimeUnit.MILLISECONDS)
            } catch (e: Exception) { }
        } else {
            finalDrop(p.id, p.nick, why)
        }
    }

    private fun finalDrop(id: String, nick: String, why: String) {
        peers.values.forEach { enqueue(it, JSONObject().put("t", "out").put("id", id)) }
        writeRoominfo()
        emit(JSONObject().put("aksi", "keluar").put("id", id).put("nama", nick).put("sebab", why).put("pemain", playersJson()))
    }

    /** Tuan rumah: terima atau tolak tamu yang menunggu. */
    fun decide(id: String, accept: Boolean): JSONObject {
        if (!isHost) return JSONObject().put("ditolak", "bukan tuan rumah")
        val pd = pending[id] ?: return JSONObject().put("ditolak", "tidak ada permintaan")
        pd.accepted = accept
        pd.latch.countDown()
        return JSONObject().put("ok", true)
    }

    /** Tuan rumah: keluarkan pemain. Perangkatnya tidak bisa masuk lagi selama ruangan ini hidup. */
    fun kick(id: String): JSONObject {
        if (!running || !isHost) return JSONObject().put("ditolak", "bukan tuan rumah")
        if (!Regex("p[0-9]{1,2}").matches(id) || id == "p1") return JSONObject().put("ditolak", "id tidak sah")
        val p = peers[id]
        val h = held.remove(id)
        if (p == null && h == null) return JSONObject().put("ditolak", "pemain tidak ada")
        if (p != null) {
            p.left = true
            if (p.ip.isNotEmpty()) banned.add(p.ip)
            val k = key
            pool.execute {
                try { if (k != null) writeFrame(p.out, k, JSONObject().put("t", "kick")) } catch (e: Exception) { }
                dropPeer(p, "dikeluarkan")
            }
        } else if (h != null) {
            finalDrop(id, h.nick, "dikeluarkan")
        }
        return JSONObject().put("ok", true)
    }

    // ---------- chat ----------

    private fun cleanChat(s: String?): String = (s ?: "").filter { !it.isISOControl() }.trim().take(500)

    private fun logChat(e: JSONObject) {
        synchronized(chatLog) {
            chatLog.add(e)
            while (chatLog.size > 50) chatLog.removeAt(0)
        }
    }

    private fun emitChat(from: String, nama: String, text: String, w: Long, priv: Boolean, history: Boolean) {
        if (from in muted) return
        val e = JSONObject().put("dari", from).put("nama", nama).put("teks", text).put("waktu", w).put("pribadi", priv)
        logChat(e)
        emit(JSONObject().put("aksi", "chat").put("dari", from).put("nama", nama).put("teks", text).put("waktu", w).put("pribadi", priv).put("riwayat", history))
    }

    private fun hostRelayChat(from: String, text: String, to: String) {
        val w = System.currentTimeMillis()
        val nama = nickOf(from)
        val frame = JSONObject().put("t", "c").put("f", from).put("n", nama).put("x", text).put("k", to).put("w", w)
        when (to) {
            "semua" -> {
                peers.values.filter { it.id != from }.forEach { enqueue(it, frame) }
                if (from != "p1") emitChat(from, nama, text, w, false, false)
                else logChat(JSONObject().put("dari", from).put("nama", nama).put("teks", text).put("waktu", w).put("pribadi", false))
            }
            "p1" -> if (from != "p1") emitChat(from, nama, text, w, true, false)
            else -> peers[to]?.let { enqueue(it, frame) }
        }
    }

    fun sendChat(raw: String, to: String): JSONObject {
        if (!running) return JSONObject().put("ditolak", "tidak aktif")
        if (!isHost && guestPeer == null) return JSONObject().put("ditolak", "belum tersambung")
        val text = cleanChat(raw)
        if (text.isEmpty()) return JSONObject().put("ditolak", "kosong")
        val target = to.ifEmpty { "semua" }
        if (target != "semua" && !Regex("p[0-9]{1,2}").matches(target)) return JSONObject().put("ditolak", "tujuan tidak sah")
        if (target == myId) return JSONObject().put("ditolak", "tujuan tidak sah")
        if (!chatBucket.allow()) return JSONObject().put("ditolak", "terlalu cepat")
        touch()
        val w = System.currentTimeMillis()
        if (isHost) {
            if (target != "semua" && peers[target] == null) return JSONObject().put("ditolak", "pemain tidak ada")
            hostRelayChat("p1", text, target)
        } else {
            val p = guestPeer ?: return JSONObject().put("ditolak", "belum tersambung")
            enqueue(p, JSONObject().put("t", "c").put("x", text).put("k", target))
        }
        val e = JSONObject().put("dari", myId).put("nama", hostNick).put("teks", text).put("waktu", w).put("pribadi", target != "semua")
        if (!isHost || target != "semua") logChat(e)
        emit(JSONObject().put("aksi", "chat").put("dari", myId).put("nama", hostNick).put("teks", text).put("waktu", w)
            .put("pribadi", target != "semua").put("riwayat", false).put("saya", true))
        return JSONObject().put("ok", true)
    }

    fun chatHistory(): JSONArray {
        val a = JSONArray()
        synchronized(chatLog) { chatLog.forEach { a.put(it) } }
        return a
    }

    fun mute(id: String, on: Boolean): JSONObject {
        if (!Regex("p[0-9]{1,2}").matches(id)) return JSONObject().put("ditolak", "id tidak sah")
        if (on) muted.add(id) else muted.remove(id)
        return JSONObject().put("ok", true).put("bisu", on)
    }

    // ---------- Server Virtual: data dan berkas ----------

    private fun connectedForData(): String? {
        if (!running || sdir == null) return "tidak aktif"
        if (!isHost && guestPeer == null) return "belum tersambung"
        return null
    }

    fun serverSave(k: String, valueJson: String): JSONObject {
        connectedForData()?.let { return JSONObject().put("ditolak", it) }
        if (!dataBucket.allow()) return JSONObject().put("ditolak", "terlalu cepat")
        val d = sdir ?: return JSONObject().put("ditolak", "tidak aktif")
        ServerStore.dataPut(d, k, valueJson)?.let { return JSONObject().put("ditolak", it) }
        val v = try { JSONTokener(valueJson).nextValue() ?: JSONObject.NULL } catch (e: Exception) { JSONObject.NULL }
        touch()
        if (isHost) {
            val f = JSONObject().put("t", "sv").put("f", "p1").put("k", k).put("v", v)
            peers.values.forEach { enqueue(it, f) }
        } else {
            guestPeer?.let { enqueue(it, JSONObject().put("t", "sv").put("k", k).put("v", v)) }
        }
        return JSONObject().put("ok", true)
    }

    fun serverDelete(k: String): JSONObject {
        connectedForData()?.let { return JSONObject().put("ditolak", it) }
        if (!dataBucket.allow()) return JSONObject().put("ditolak", "terlalu cepat")
        val d = sdir ?: return JSONObject().put("ditolak", "tidak aktif")
        if (!ServerStore.dataDel(d, k)) return JSONObject().put("ditolak", "kunci tidak ada")
        touch()
        if (isHost) peers.values.forEach { enqueue(it, JSONObject().put("t", "sd").put("f", "p1").put("k", k)) }
        else guestPeer?.let { enqueue(it, JSONObject().put("t", "sd").put("k", k)) }
        return JSONObject().put("ok", true)
    }

    fun serverLoad(k: String): String? {
        val d = sdir ?: return null
        return ServerStore.dataGet(d, k)
    }

    fun serverKeys(): JSONArray {
        val a = JSONArray()
        sdir?.let { d -> ServerStore.dataKeys(d).forEach { a.put(it) } }
        return a
    }

    fun clientSave(k: String, valueJson: String): JSONObject {
        val d = sdir ?: return JSONObject().put("ditolak", "tidak aktif")
        ServerStore.clientPut(d, k, valueJson)?.let { return JSONObject().put("ditolak", it) }
        return JSONObject().put("ok", true)
    }

    fun clientLoad(k: String): String? = sdir?.let { ServerStore.clientGet(it, k) }

    fun fileList(kind: String): JSONArray = sdir?.let { ServerStore.listFiles(it, kind) } ?: JSONArray()

    /** Tuan rumah menambah aset ("a") atau berkas pendukung ("f"); langsung dikirim ke semua pemain. */
    fun addFile(kind: String, name: String, bytes: ByteArray): JSONObject {
        if (!running || !isHost) return JSONObject().put("ditolak", "hanya tuan rumah")
        val d = sdir ?: return JSONObject().put("ditolak", "tidak aktif")
        ServerStore.putFile(d, kind, name, bytes)?.let { return JSONObject().put("ditolak", it) }
        touch()
        val k = key
        if (k != null) {
            pool.execute {
                for (p in peers.values.toList()) {
                    try { pushFile(p, k, kind, name) } catch (e: Exception) { dropPeer(p, "putus") }
                }
            }
        }
        return JSONObject().put("ok", true).put("ukuran", bytes.size)
    }

    private fun onFileHeader(m: JSONObject) {
        val d = sdir ?: return
        val kind = m.optString("kd")
        val name = m.optString("n")
        val size = m.optInt("z", -1)
        val hash = m.optString("h")
        inFile = null
        if (ServerStore.fileAllowed(kind, name, size.toLong()) != null) return
        inFile = InFile(kind, name, size, hash, ServerStore.hasFileHash(d, kind, name, hash))
    }

    private fun onFileChunk(m: JSONObject) {
        val f = inFile ?: return
        if (f.skip) return
        if (m.optInt("i", -1) != f.next) { inFile = null; return }
        val b = try { Base64.decode(m.optString("b"), Base64.NO_WRAP) } catch (e: Exception) { inFile = null; return }
        if (f.buf.size() + b.size > f.size) { inFile = null; return }
        f.buf.write(b)
        f.next++
    }

    private fun onFileEnd() {
        val f = inFile ?: return
        inFile = null
        val d = sdir ?: return
        if (f.skip) return
        val bytes = f.buf.toByteArray()
        if (bytes.size != f.size || ServerStore.sha256(bytes) != f.hash) return
        if (ServerStore.putFile(d, f.kind, f.name, bytes) == null) {
            emit(JSONObject().put("aksi", "berkas").put("jenis", if (f.kind == "a") "aset" else "berkas").put("nama", f.name).put("ukuran", bytes.size))
        }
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
                r.sid = j.optString("i").takeIf { ServerStore.sidOk.matches(it) } ?: ""
                r.seen = System.currentTimeMillis()
                maybeAutoResume(r)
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

    private fun openSock(room: Room): Triple<Socket, DataInputStream, DataOutputStream> {
        val s = Socket()
        try {
            s.connect(InetSocketAddress(room.addr, room.port), 5000)
            s.tcpNoDelay = true
            s.soTimeout = 30_000
            return Triple(s, DataInputStream(BufferedInputStream(s.getInputStream())), DataOutputStream(BufferedOutputStream(s.getOutputStream())))
        } catch (e: Exception) {
            try { s.close() } catch (e2: Exception) { }
            throw e
        }
    }

    /** Tamu: sambung ke ruangan dengan kode pasangan. Hasil lewat cb (thread latar). */
    fun connect(rid: String, codeIn: String, cb: (JSONObject) -> Unit): JSONObject {
        if (!running || isHost) return JSONObject().put("ditolak", "bukan tamu")
        if (guestPeer != null) return JSONObject().put("ditolak", "sudah tersambung")
        if (connecting || reconnecting) return JSONObject().put("ditolak", "sedang menyambung")
        val c = codeIn.trim().uppercase()
        if (!codeOk(c)) return JSONObject().put("ditolak", "kode tidak sah")
        val room = rooms[rid]?.takeIf { System.currentTimeMillis() - it.seen <= 8000L }
            ?: return JSONObject().put("ditolak", "ruangan tidak ada")
        connecting = true
        pool.execute {
            var s: Socket? = null
            try {
                val k = deriveKey(c, room.nonce)
                val t = openSock(room)
                s = t.first
                val ins = t.second
                val out = t.third
                writeFrame(out, k, JSONObject().put("t", "hi").put("g", game).put("n", hostNick))
                val r = try { readFrame(ins, k) } catch (e: Exception) { throw IOException("kode salah atau ruangan tidak merespons") }
                if (r.optString("t") != "ok") throw IOException(
                    when (r.optString("w")) { "penuh" -> "ruangan penuh"; "ditolak" -> "ditolak tuan rumah"; "game" -> "game berbeda"; else -> "ditolak" },
                )
                key = k
                myId = r.optString("id", "p2")
                code = c
                roomName = room.name
                maxP = room.max.coerceIn(2, MAX_PLAYERS)
                myRs = r.optString("rs")
                roster.clear()
                val pl = r.optJSONArray("p") ?: JSONArray()
                for (i in 0 until pl.length()) pl.optJSONObject(i)?.let { roster[it.optString("id")] = it.optString("nama") }
                roster[myId] = hostNick
                val newSid = r.optString("sv").takeIf { ServerStore.sidOk.matches(it) } ?: room.sid
                if (ServerStore.sidOk.matches(newSid) && setupServer(newSid, "tamu")) {
                    sdir?.let { ServerStore.resumeSave(it, ServerStore.Resume(newSid, c, myId, myRs, hostNick, game, 0L)) }
                }
                s.soTimeout = 0
                val p = Peer("p1", "Tuan rumah", s, ins, out)
                guestPeer = p
                touch()
                connecting = false
                cb(JSONObject().put("ok", true).put("saya", myId).put("pemain", pl).put("server", sid))
                guestRun(p, k)
            } catch (e: Exception) {
                connecting = false
                try { s?.close() } catch (e2: Exception) { }
                if (guestPeer == null) cb(JSONObject().put("gagal", e.message ?: "galat"))
            }
        }
        return JSONObject().put("ok", true)
    }

    /** Sambung ulang ke ruangan yang sama (ID Server + rahasia). Null bila gagal. */
    private fun rejoinDial(code: String, id: String, rs: String, room: Room): Pair<Peer, SecretKeySpec>? {
        var s: Socket? = null
        return try {
            val k = deriveKey(code, room.nonce)
            val t = openSock(room)
            s = t.first
            val ins = t.second
            val out = t.third
            writeFrame(out, k, JSONObject().put("t", "re").put("i", room.sid).put("id", id))
            val ch = readFrame(ins, k)
            if (ch.optString("t") != "ch") throw IOException("ditolak")
            writeFrame(out, k, JSONObject().put("t", "pr").put("h", hmacHex(rs, ch.optString("c"))))
            val ok = readFrame(ins, k)
            if (ok.optString("t") != "ok") throw IOException("ditolak")
            s.soTimeout = 0
            roster.clear()
            val pl = ok.optJSONArray("p") ?: JSONArray()
            for (i in 0 until pl.length()) pl.optJSONObject(i)?.let { roster[it.optString("id")] = it.optString("nama") }
            key = k
            Pair(Peer("p1", "Tuan rumah", s, ins, out), k)
        } catch (e: Exception) {
            try { s?.close() } catch (e2: Exception) { }
            null
        }
    }

    private fun maybeAutoResume(r: Room) {
        val rec = autoResume ?: return
        if (r.sid != rec.sid || isHost || !running || guestPeer != null || connecting || reconnecting) return
        if (System.currentTimeMillis() - rec.lastDown > ServerStore.GRACE_MS) { autoResume = null; return }
        connecting = true
        pool.execute {
            try {
                val res = rejoinDial(rec.code, rec.id, rec.rs, r)
                if (res == null) { connecting = false; return@execute }
                autoResume = null
                code = rec.code
                myId = rec.id
                myRs = rec.rs
                roomName = r.name
                maxP = r.max.coerceIn(2, MAX_PLAYERS)
                setupServer(rec.sid, "tamu")
                roster[myId] = hostNick
                sdir?.let { ServerStore.resumeSave(it, ServerStore.Resume(rec.sid, rec.code, rec.id, rec.rs, hostNick, game, 0L)) }
                guestPeer = res.first
                touch()
                connecting = false
                emit(JSONObject().put("aksi", "kembali").put("id", myId).put("saya", true).put("otomatis", true).put("pemain", playersNow()).put("server", sid))
                guestRun(res.first, res.second)
            } catch (e: Exception) {
                connecting = false
            }
        }
    }

    /** Jalankan bacaan; bila putus tak terduga, coba sambung ulang sampai 5 menit. */
    private fun guestRun(first: Peer, k0: SecretKeySpec) {
        var p = first
        var k = k0
        while (running) {
            guestReadLoop(p, k)
            if (!running) return
            guestPeer = null
            try { p.sock.close() } catch (e: Exception) { }
            val np = reconnect()
            if (np == null) { stop("putus"); return }
            p = np.first
            k = np.second
        }
    }

    private fun reconnect(): Pair<Peer, SecretKeySpec>? {
        reconnecting = true
        try {
            val until = System.currentTimeMillis() + ServerStore.GRACE_MS
            val d = sdir
            d?.let { dd -> ServerStore.resumeRead(dd)?.let { ServerStore.resumeSave(dd, ServerStore.Resume(it.sid, it.code, it.id, it.rs, it.nick, it.game, System.currentTimeMillis())) } }
            emit(JSONObject().put("aksi", "terputus").put("id", myId).put("saya", true).put("batas", ServerStore.GRACE_MS / 1000))
            while (running && System.currentTimeMillis() < until) {
                try { Thread.sleep(2000) } catch (e: InterruptedException) { return null }
                if (!running) return null
                val now = System.currentTimeMillis()
                val room = rooms.values.firstOrNull { it.sid == sid && sid.isNotEmpty() && now - it.seen <= 8000L } ?: continue
                val res = rejoinDial(code, myId, myRs, room) ?: continue
                guestPeer = res.first
                touch()
                d?.let { dd -> ServerStore.resumeRead(dd)?.let { ServerStore.resumeSave(dd, ServerStore.Resume(it.sid, it.code, it.id, it.rs, it.nick, it.game, 0L)) } }
                emit(JSONObject().put("aksi", "kembali").put("id", myId).put("saya", true).put("pemain", playersNow()))
                return res
            }
            return null
        } finally {
            reconnecting = false
        }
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
                "c" -> {
                    val from = m.optString("f")
                    val text = cleanChat(m.optString("x"))
                    if (text.isNotEmpty() && Regex("p[0-9]{1,2}").matches(from)) {
                        val priv = m.optString("k") != "semua"
                        emitChat(from, cleanNick(m.optString("n")), text, m.optLong("w", System.currentTimeMillis()), priv, m.optInt("h", 0) == 1)
                    }
                }
                "sv" -> {
                    val d = sdir
                    val kk = m.optString("k")
                    if (d != null && ServerStore.dataPut(d, kk, jsonText(m.opt("v"))) == null && m.optInt("h", 0) != 1) {
                        emit(JSONObject().put("aksi", "data").put("kunci", kk).put("nilai", m.opt("v") ?: JSONObject.NULL).put("dari", m.optString("f")))
                    }
                }
                "sd" -> {
                    val d = sdir
                    val kk = m.optString("k")
                    if (d != null && ServerStore.dataDel(d, kk)) {
                        emit(JSONObject().put("aksi", "data").put("kunci", kk).put("hapus", true).put("dari", m.optString("f")))
                    }
                }
                "fh" -> onFileHeader(m)
                "fc" -> onFileChunk(m)
                "fe" -> onFileEnd()
                "in" -> {
                    roster[m.optString("id")] = cleanNick(m.optString("n"))
                    writeRoominfo()
                    emit(JSONObject().put("aksi", "masuk").put("id", m.optString("id")).put("nama", m.optString("n")).put("pemain", playersNow()))
                }
                "out" -> {
                    roster.remove(m.optString("id"))
                    writeRoominfo()
                    emit(JSONObject().put("aksi", "keluar").put("id", m.optString("id")).put("pemain", playersNow()))
                }
                "tmp" -> emit(JSONObject().put("aksi", "terputus").put("id", m.optString("id")).put("batas", ServerStore.GRACE_MS / 1000))
                "back" -> emit(JSONObject().put("aksi", "kembali").put("id", m.optString("id")).put("nama", m.optString("n")))
                "kick" -> { stop("dikeluarkan"); return }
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
        held.clear()
        pending.values.forEach { it.latch.countDown() }
        pending.clear()
        rooms.clear()
        ridOf.clear()
        guestPeer = null
        key = null
        code = ""
        nonce = ""
        myRs = ""
        autoResume = null
        inFile = null
        try { mlock?.release() } catch (e: Exception) { }
        mlock = null
        try { pool.shutdownNow() } catch (e: Exception) { }
        try { sender.shutdownNow() } catch (e: Exception) { }
        try { scheduler.shutdownNow() } catch (e: Exception) { }
    }

    /** Hentikan dan buang semuanya. Aman dipanggil berulang. Alasan: tutup | hentikan | diam | bubar | putus | selesai | dikeluarkan. */
    fun stop(reason: String) {
        synchronized(this) {
            if (!running) return
            running = false
        }
        val wasHost = isHost
        val d = sdir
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
        } else if (!wasHost) {
            val gp = guestPeer
            val k = key
            if (gp != null && k != null && reason != "tutup" && reason != "bubar" && reason != "dikeluarkan") {
                val t = Thread { try { writeFrame(gp.out, k, JSONObject().put("t", "bye")) } catch (e: Exception) { } }
                t.start()
                try { t.join(300) } catch (e: Exception) { }
            }
            // Mini Aplikasi ditutup: catatan sambung ulang tetap ada 5 menit; selain itu dibuang
            if (d != null) {
                val rec = ServerStore.resumeRead(d)
                if (rec != null) {
                    if (reason == "tutup") ServerStore.resumeSave(d, ServerStore.Resume(rec.sid, rec.code, rec.id, rec.rs, rec.nick, rec.game, System.currentTimeMillis()))
                    else ServerStore.resumeDelete(d)
                }
            }
        }
        hardClose()
        ServerStore.markEnded(d)
        isHost = false
        reconnecting = false
        sdir = null
        sid = ""
        roster.clear()
        synchronized(chatLog) { chatLog.clear() }
        muted.clear()
        banned.clear()
        if (reason != "tutup") emit(JSONObject().put("aksi", "bubar").put("sebab", reason))
        try { onStopped(reason) } catch (e: Exception) { }
    }
}
