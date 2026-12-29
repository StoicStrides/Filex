package app.filex

import app.filex.core.Ask
import app.filex.core.Disk
import app.filex.core.Facts
import app.filex.core.LinkState
import app.filex.core.Msg
import app.filex.core.OutFile
import app.filex.core.Peers
import app.filex.core.Progress
import app.filex.core.Stage
import app.filex.core.Straight
import app.filex.core.There
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** A phone with everything that long distance needs, except a screen and Tor. */
class FarPhone(override val myId: String, override val myName: String, val dir: File, val node: Node, quietMs: Long = 5_000, waitMs: LongRange = 100L..400L, shelf: Shelf? = null, straight: Straight? = null) : Peers {
    private val exec = Executors.newSingleThreadExecutor()
    fun <R> on(f: FarPhone.() -> R): R = exec.submit(Callable { f() }).get()

    val secrets = ConcurrentHashMap<String, ByteArray>()
    override val hasPeers get() = secrets.isNotEmpty()
    override fun secret(id: String) = secrets[id]
    override fun name(id: String): String? = names[id]
    override fun remember(id: String, secret: ByteArray) { secrets[id] = secret }
    override fun rename(id: String, name: String) { names[id] = name }

    val saved = CopyOnWriteArrayList<Pair<String, ByteArray>>()
    @Volatile var onSave: () -> Unit = {}
    @Volatile var room: () -> Long = { 10_000_000_000L }
    @Volatile var saves: (Msg.Meta) -> Boolean = { true }
    @Volatile var reads: () -> Boolean = { true }
    @Volatile var slow = 0L
    @Volatile var free = true
    @Volatile var link: LinkState = LinkState.Off
    @Volatile var ask: Ask? = null
    @Volatile var stage: Stage? = null
    @Volatile var progress: Progress? = null
    @Volatile var waiting: List<Parcel> = emptyList()
    @Volatile var refused = 0
    val asks = AtomicInteger()
    /** Whose files come in without asking. */
    val noAsk: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Who files may go straight to, and whether they do. */
    val goes: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile var goesNow = false
    @Volatile var wentStraight = false
    /** Whether it leaves out what it has already, and how many files it has looked for. */
    @Volatile var skips = false
    @Volatile var looked = 0
    val names = ConcurrentHashMap<String, String>()
    val computers = CopyOnWriteArrayList<String>()
    @Volatile var meet: Meet? = null
    val met = CopyOnWriteArrayList<String>()
    var lastsMs = 600_000L
    val meeting by lazy {
        Meeting({ far }, { exec.execute(it) }, names::get, { meet = it }, onPaired = { far.set(far.everyone.map { p -> p.peer } + it) }, onDone = { met += it }, lastsMs, settleMs = 1_000)
    }
    /** The number on the screen. */
    val number get() = (meet?.link as? LinkState.Code)?.code
    val history = CopyOnWriteArrayList<Progress>()

    val far: Far = Far(this, node, { exec.execute(it) }, { System.nanoTime() / 1_000_000 }, disk = { peer ->
        object : Disk {
            override val room get() = this@FarPhone.room()
            override val inbox = File(dir, peer)
            override fun open(ref: Any): java.io.InputStream? = if (!reads()) null else object : java.io.ByteArrayInputStream(ref as? ByteArray ?: (ref as File).readBytes()) {
                /** [slow] is how many milliseconds 16 KB take. */
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (slow > 0) Thread.sleep((slow * len + 8_191) / 16_384)
                    return super.read(b, off, len)
                }
            }
            override fun look(ref: Any, open: java.io.InputStream) = (ref as? File)?.takeIf(File::isFile)?.let { Facts(it.length(), it.lastModified()) }
            override val skips get() = this@FarPhone.skips
            override fun there(files: List<Msg.Meta>, first: Boolean) =
                files.map { m -> saved.filter { it.first == m.name && it.second.size.toLong() == m.size }.map { (_, bytes) -> There(0, bytes::inputStream) } }.also { looked += files.size }
            override fun save(file: File, meta: Msg.Meta): Boolean {
                if (file.length() != meta.size || !saves(meta)) return false
                saved += meta.name to file.readBytes()
                onSave()
                return true
            }
        }
    }, free = { free }, events = { id, _ ->
        if (id < -1_000) meeting.events(id) else object : FarEvents {
            override fun onLink(state: LinkState) { link = state }
            override fun onBump() = Unit
            override fun onProgress(progress: Progress) { this@FarPhone.progress = progress; if (progress.finished) history += progress }
            override fun onUnsent(unsent: List<OutFile>) = Unit
            override fun onPeerStage(stage: Stage?) { this@FarPhone.stage = stage }
            override fun onPeerPreview(index: Int, image: ByteArray) = Unit
            override fun onPeerDrag(position: Float) = Unit
            override fun onAsked(ask: Ask?) { this@FarPhone.ask = ask; if (ask != null) asks.incrementAndGet() }
            override fun onWaiting(parcels: List<Parcel>) { waiting = parcels }
            override fun onRefused(parcel: Parcel) { refused++ }
            override fun onStraight(on: Boolean) { goesNow = on; if (on) wentStraight = true }
        }
    }, quietMs = quietMs, waitMs = waitMs, computer = myName == "Desktop", remember = { id, secret, pc -> remember(id, secret); if (pc) computers += id }, asks = { it !in noAsk }, shelf = shelf, straight = straight, goesStraight = { it in goes })

    fun send(to: FarPhone, vararg files: OutFile) = send(to.myId, *files)
    fun send(to: String, vararg files: OutFile) = on {
        far.person(to)!!.send(Parcel(files.toList(), Stage(files.size, files.sumOf { it.size }, files.map { Stage.Item(it.name, it.mime) })))
    }
    fun answer(yes: Boolean) = on { far.everyone.forEach { it.link.session?.answer(yes) } }
    val ready get() = link is LinkState.Ready
}

fun until(what: String, seconds: Int = 15, test: () -> Boolean) {
    val end = System.nanoTime() + seconds * 1_000_000_000L
    while (!test()) {
        if (System.nanoTime() > end) throw AssertionError("still waiting: $what")
        Thread.sleep(10)
    }
}
