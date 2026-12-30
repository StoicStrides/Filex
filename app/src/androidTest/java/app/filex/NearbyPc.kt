package app.filex

import app.filex.core.Shelves
import app.filex.core.Shared
import app.filex.core.Finder
import app.filex.core.Entry
import app.filex.core.Browse
import app.filex.core.Carrier
import app.filex.core.Disk
import app.filex.core.Facts
import app.filex.core.Hub
import app.filex.core.Itself
import app.filex.core.LanCaller
import app.filex.core.Link
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Spot
import app.filex.core.Stage
import app.filex.core.Streams
import app.filex.core.Update
import app.filex.core.Updates
import java.io.File
import java.io.InputStream
import java.net.DatagramSocket
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** A computer in the same process, which only reads a few MB per second. */
class NearbyPc(private val app: FilexApp) : Peers, Disk {
    private val exec = Executors.newSingleThreadExecutor()
    fun <R> on(f: NearbyPc.() -> R): R = exec.submit(Callable { f() }).get()
    override val myId = "c0c0c0c0c0c0c0c0"
    override val myName = "Desk"
    private val secrets = ConcurrentHashMap<String, ByteArray>()
    override val hasPeers get() = secrets.isNotEmpty()
    override fun secret(id: String) = secrets[id]
    override fun name(id: String): String? = null
    override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
    /** What the phone calls itself. */
    @Volatile var phone: String? = null
    /** How many bytes it reads in a millisecond. */
    @Volatile var pace = 6_000L
    /** What's on its clipboard. */
    @Volatile var copied: String? = null
    @Volatile var goods: List<File>? = null
    val carrier = Carrier(File(app.cacheDir, "deskclip"), Executors.newSingleThreadExecutor(), { exec.execute(it) }, { true }, { 1_000_000_000 }) { _, _, files, _ -> goods = files }
    var updates: Updates? = null
    /** Files that the phone can get from it. */
    @Volatile var shares = mapOf<String, ByteArray>()
    @Volatile var browse: Browse? = null
    @Volatile var offered = emptyMap<String, List<Shared>>()
    val finder = Finder(
        Executors.newSingleThreadExecutor(), { exec.execute(it) }, { _, _ -> }, object : Shelves {
            override fun shared(peer: String) = if (shares.isEmpty()) emptyList() else listOf(Shared("d", "Desk files"))
            override fun list(id: String, path: List<String>) = shares.map { Entry(it.key, it.value.size.toLong()) }
            override fun collect(id: String, path: List<String>, names: Set<String>) = names.map { OutFile(shares.getValue(it), it, "application/pdf", shares.getValue(it).size.toLong()) }
        }, { "Phone" }, { _, _, files -> check(hub.ready.single().link.session!!.send(files)) }, { offered = it }, { browse = it },
    )
    /** Has a version of Filex to pass on. */
    fun offers(me: Itself) {
        updates = Updates(me, object : Updates.Host {
            override val folder = File(app.cacheDir, "deskupdates")
            override val free = true
            override fun onChange(update: Update?) = Unit
            override fun say(text: String) = Unit
            override fun later(ms: Long, f: () -> Unit) = Unit
        }, Executors.newSingleThreadExecutor()) { exec.execute(it) }.also { u ->
            u.start()
            hub.ready.forEach { u.onLink(it.id, it.link, it.state) }
        }
    }
    override fun rename(id: String, name: String) { phone = name }
    override fun spots(id: String) = listOf(Spot("", "Filex"), Spot("m", "Memories"))
    val places = ConcurrentHashMap<String, String>()
    override val inbox = File(app.cacheDir, "desk")
    override val room = 10_000_000_000L
    override fun open(ref: Any): InputStream = (ref as ByteArray).inputStream()
    /** When its files were last changed. */
    @Volatile var date = 0L
    override fun look(ref: Any, open: InputStream) = date.takeIf { it > 0 }?.let { Facts((ref as ByteArray).size.toLong(), it) }
    @Volatile var progress: Progress? = null
    val saved = ConcurrentHashMap<String, ByteArray>()
    override fun save(file: File, meta: Msg.Meta): Boolean {
        places[meta.name] = meta.place
        saved[meta.name] = file.readBytes()
        return file.length() == meta.size
    }

    private fun slow(s: Streams): Streams = Streams(object : InputStream() {
        override fun read() = s.input.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = s.input.read(b, off, minOf(len, 64 * 1024))
            synchronized(secrets) { Thread.sleep(n.coerceAtLeast(0) / pace) }
            return n
        }
    }, s.output, s.close).apply { again = s.again?.let { make -> { slow(make()) } } }

    val caller: LanCaller = LanCaller(
        { exec.execute(it) }, taken = { hub.has(it) }, hearPort = DatagramSocket().use { it.localPort }, onLane = { id, s -> hub.lane(id, s) },
    ) { s, first, computer -> hub.attach(slow(s), first, computer) }
    val hub: Hub = Hub(this, caller, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, { this }, { true }, { id ->
        object : Link.Events {
            override fun onLink(state: LinkState) {
                if (state is LinkState.Code && !state.waiting) exec.execute { hub[id]?.answerCode(true) }
                updates?.onLink(id, hub[id], state)
                finder.onLink(hub[id], state)
            }
            override fun onPeerFinds(data: ByteArray) = finder.onMessage(hub[id]!!, data)
            override fun onPeerUpdate(data: ByteArray) { updates?.onMessage(hub[id]!!, data) }
            override fun onPeerGoods(data: ByteArray) = carrier.onMessage(hub[id]!!, data)
            override fun onPeerClip(text: String) { copied = text }
            override fun onBump() = Unit
            override fun onProgress(progress: Progress) { this@NearbyPc.progress = progress }
            override fun onUnsent(unsent: List<OutFile>) = Unit
            override fun onPeerStage(stage: Stage?) = Unit
            override fun onPeerPreview(index: Int, image: ByteArray) = Unit
            override fun onPeerDrag(position: Float) = Unit
        }
    })
}
