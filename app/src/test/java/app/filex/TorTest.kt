package app.filex

import app.filex.core.Outcome
import app.filex.core.OutFile
import app.filex.core.Streams
import net.freehaven.tor.control.TorControlConnection
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.random.Random

/** Two phones over real Tor, in a private network on this computer. See src/test/tor/network.py. */
class TorTest {
    @get:Rule val tmp = TemporaryFolder()
    private val phones = ArrayList<FarPhone>()

    /** Everything that Filex does with Tor, apart from starting it, which is Android's business. */
    internal class Real(private val n: Int) : TorNode() {
        private val loop = InetAddress.getLoopbackAddress()
        override val port = 9100 + n
        private val connection by lazy {
            TorControlConnection(Socket(loop, 9200 + n)).apply { launchThread(true); authenticate(ByteArray(0)) }
        }
        @Synchronized public override fun control() = connection
        override fun dial(address: String, seconds: Long, lane: Int): Streams {
            val t = System.nanoTime()
            val got = runCatching { super.dial(address, seconds, lane) }
            println("TOR  call by $n: ${got.exceptionOrNull() ?: "through"} after ${(System.nanoTime() - t) / 100_000_000 / 10.0} s, at ${System.nanoTime() / 1_000_000_000 % 1000}")
            return got.getOrThrow()
        }
        override fun door(onStreams: (Streams) -> Unit): Pair<String, AutoCloseable> {
            val d = ServerSocket(0, 4, loop)
            thread(isDaemon = true) {
                while (true) {
                    val s = runCatching { d.accept() }.getOrNull() ?: break
                    println("TOR  a visitor for $n at ${System.nanoTime() / 1_000_000_000 % 1000}")
                    onStreams(Streams(s.getInputStream(), s.getOutputStream(), s::close))
                }
            }
            return "127.0.0.1:${d.localPort}" to d
        }
    }

    /**
     * The way from Tor to the internet. What's connected can go silent without closing, like when a phone
     * leaves a network. New connections work, like over the network that comes after.
     */
    internal class Way : AutoCloseable {
        private val door = ServerSocket(0, 50, TorNode.HERE)
        val port get() = door.localPort
        private val open = CopyOnWriteArrayList<Pair<Socket, AtomicBoolean>>()

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = runCatching { door.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { pass(s) }.onFailure { s.close() } }
                }
            }
        }

        private fun pass(s: Socket) {
            val inp = DataInputStream(s.getInputStream())
            inp.readUnsignedByte()
            inp.readFully(ByteArray(inp.readUnsignedByte()))
            s.getOutputStream().write(byteArrayOf(5, 0))
            inp.readFully(ByteArray(3))
            check(inp.readUnsignedByte() == 1)
            val to = Socket(InetAddress.getByAddress(ByteArray(4).also(inp::readFully)), inp.readUnsignedShort())
            s.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            val gone = AtomicBoolean()
            open += s to gone
            open += to to gone
            for ((from, into) in listOf(s to to, to to s)) thread(isDaemon = true) {
                val b = ByteArray(1 shl 15)
                runCatching {
                    while (true) {
                        val n = from.getInputStream().read(b)
                        while (gone.get()) Thread.sleep(100)
                        if (n < 0) break
                        into.getOutputStream().write(b, 0, n)
                    }
                }
                runCatching { into.close() }
            }
        }

        fun vanish() = open.forEach { it.second.set(true) }

        override fun close() {
            door.close()
            open.forEach { (s, gone) -> runCatching { s.close() }; gone.set(false) }
        }
    }

    // The library was built for a newer Java than the other tests need, so don't even look at it without a network.
    private val nodes by lazy { List(2) { Real(it) } }

    @Before fun onlyWithNetwork() = assumeTrue(System.getenv("FILEX_TOR_NET") != null)

    private fun two(quietMs: Long = 20_000): Pair<FarPhone, FarPhone> {
        val secret = Random.nextBytes(32)
        val all = listOf('a' to "Oppo", 'b' to "Mum").mapIndexed { i, (c, name) ->
            FarPhone(c.toString().repeat(16), name, tmp.newFolder(), nodes[i], quietMs = quietMs, waitMs = 4_000L..60_000L)
        }
        phones += all
        val (a, b) = all
        a.secrets[b.myId] = secret
        b.secrets[a.myId] = secret
        a.on { far.set(listOf(b.myId)) }
        b.on { far.set(listOf(a.myId)) }
        return a to b
    }

    @After fun stop() {
        phones.forEach { p -> p.on { far.close() } }
        if (phones.isNotEmpty()) Thread.sleep(1_500)
    }

    @Test fun `closing an old door leaves the new one open`() {
        val (host, guest) = nodes
        val seed = Random.nextBytes(32)
        val both = nodes.map { n -> java.util.concurrent.CountDownLatch(1).also { up -> n.open { if (it == 100) up.countDown() } } }
        both.forEach { assertTrue(it.await(100, java.util.concurrent.TimeUnit.SECONDS)) }
        val old = host.host(seed) { it.close() }
        val visits = java.util.concurrent.atomic.AtomicInteger()
        val new = host.host(seed) { visits.incrementAndGet() }
        // As when the network changes twice, and the first one is only cleared away afterwards.
        old.close()
        until("a visitor", 90) { runCatching { guest.await(); guest.dial(Onion.address(seed), 20).close() }; visits.get() > 0 }
        new.close()
    }

    @Test fun `strangers meet with a code`() {
        val (a, b) = listOf('a' to "Desktop", 'b' to "Nick").mapIndexed { i, (c, name) ->
            FarPhone(c.toString().repeat(16), name, tmp.newFolder(), nodes[i], quietMs = 20_000, waitMs = 4_000L..60_000L)
        }.also { phones += it }
        for (both in listOf(false, true)) {
            listOf(a, b).forEach { p ->
                p.secrets.clear()
                p.met.clear()
                p.on { far.set(emptyList()); far.open(); meeting.start() }
            }
            timed("meeting, with ${if (both) "both codes" else "one code"} typed in") {
                b.on { meeting.enter(a.meet!!.code) }
                if (both) a.on { meeting.enter(b.meet!!.code) }
                until("numbers", 120) { a.number != null && a.number == b.number }
            }
            listOf(a, b).forEach { it.on { meeting.answer(true) } }
            until("paired", 30) { a.met.isNotEmpty() && b.met.isNotEmpty() }
            timed("and then the usual way") { until("connected", 120) { a.ready && b.ready } }
            Thread.sleep(1_500)
        }
        a.give(b, OutFile(Random.nextBytes(1_000_000), "a.jpg", "image/jpeg", 1_000_000))
    }

    private fun timed(what: String, block: () -> Unit) {
        val t = System.nanoTime()
        block()
        println("TOR $what: ${(System.nanoTime() - t) / 100_000_000 / 10.0} s")
    }

    private fun FarPhone.give(to: FarPhone, vararg f: OutFile) {
        val before = to.saved.size
        send(to, *f)
        until("asked", 60) { to.ask != null }
        to.answer(true)
        until("sent", 240) { to.saved.size == before + f.size && waiting.isEmpty() }
        f.forEach { x -> assertArrayEquals(x.ref as ByteArray, to.saved.last { it.first == x.name }.second) }
    }

    private fun file(name: String, size: Int) = OutFile(Random.nextBytes(size), name, "video/mp4", size.toLong())

    @Test fun `Tor agrees about the address`() {
        repeat(5) {
            val seed = Random.nextBytes(32)
            val told = nodes[0].control().addOnion(Onion.key(seed), mapOf(1 to "127.0.0.1:1"))
            assertEquals(told.toString(), Onion.address(seed).removeSuffix(".onion"), told.values.first { it.length >= 56 }.removeSuffix(".onion"))
            nodes[0].control().delOnion(Onion.address(seed).removeSuffix(".onion"))
        }
    }

    @Test fun `files arrive, and go on after the connection was gone`() {
        val (a, b) = two()
        timed("both opened, until connected") {
            listOf(a, b).forEach { it.on { far.open() } }
            until("connected", 150) { a.ready && b.ready }
        }
        timed("20 MB one way") { a.give(b, file("there.mp4", 20_000_000)) }
        timed("5 MB back") { b.give(a, file("back.mp4", 5_000_000), file("small.txt", 12)) }

        // A tunnel, or walking out of the Wi-Fi: Tor loses everything, then the network comes back.
        val big = file("big.mp4", 40_000_000)
        a.send(b, big)
        until("asked", 60) { b.ask != null }
        b.answer(true)
        until("halfway", 200) { (b.progress?.doneBytes ?: 0) > 15_000_000 }
        nodes[0].control().setConf("DisableNetwork", "1")
        until("noticed", 60) { b.history.lastOrNull()?.outcome == Outcome.LOST }
        val kept = b.dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        nodes[0].control().setConf("DisableNetwork", "0")
        timed("back, and the rest of 40 MB after $kept") { until("sent", 300) { b.saved.any { it.first == "big.mp4" } } }
        assertArrayEquals(big.ref as ByteArray, b.saved.last().second)
        // All but the last few seconds, because the parts of a file come in over several routes.
        assertTrue("kept $kept", kept > 2_000_000)
        assertEquals("asked once for each", 2, b.asks.get())
    }

    @Test fun `a lot goes over several routes, both ways`() {
        val (a, b) = two()
        listOf(a, b).forEach { it.on { far.open() } }
        until("connected", 150) { a.ready && b.ready }
        timed("150 MB") { a.give(b, *Array(3) { file("there$it.flac", 50_000_000) }) }
        timed("50 MB back") { b.give(a, file("back.mp4", 50_000_000)) }
    }

    @Test fun `again and again, with either phone losing its network`() {
        val (a, b) = two()
        listOf(a, b).forEach { it.on { far.open() } }
        until("connected", 150) { a.ready && b.ready }
        for (round in 0 until 8) {
            val loser = nodes[round % 2]
            loser.control().setConf("DisableNetwork", "1")
            until("noticed", 90) { !a.ready && !b.ready }
            Thread.sleep(listOf(0L, 0, 1_500, 6_000)[round / 2])
            loser.control().setConf("DisableNetwork", "0")
            timed("round $round, phone ${round % 2}, connected again") { until("connected again", 400) { a.ready && b.ready } }
        }
        a.give(b, file("a.jpg", 100_000))
    }

    @Test fun `big files survive losing the network, whichever phone loses it`() {
        val (a, b) = two()
        listOf(a, b).forEach { it.on { far.open() } }
        until("connected", 150) { a.ready && b.ready }
        for (round in 0 until 12) {
            val (from, to) = if (round % 4 < 2) a to b else b to a
            val loser = nodes[round % 2]
            val big = file("big$round.mp4", 30_000_000)
            from.send(to, big)
            until("asked", 60) { to.ask != null }
            to.answer(true)
            until("halfway", 200) { to.progress?.let { !it.finished && it.doneBytes > 12_000_000 } == true }
            loser.control().setConf("DisableNetwork", "1")
            until("noticed", 60) { to.history.lastOrNull()?.outcome == Outcome.LOST }
            loser.control().setConf("DisableNetwork", "0")
            timed("round $round, ${from.myName} sends, phone ${round % 2} was gone, until the rest is there") {
                until("sent", 200) { to.saved.any { it.first == big.name } && from.waiting.isEmpty() }
            }
            assertArrayEquals(big.ref as ByteArray, to.saved.last().second)
        }
        listOf(a, b).forEach { p -> assertTrue(p.history.none { it.failedFiles > 0 }) }
    }

    @Test fun `whoever comes later is found soon`() {
        for (late in 0..1) {
            val (a, b) = two()
            val (early, other) = if (late == 0) b to a else a to b
            early.on { far.open() }
            // Long enough to have looked in vain a few times.
            Thread.sleep(45_000)
            timed(if (late == 0) "the one who answers came 45 s later" else "the one who calls came 45 s later") {
                other.on { far.open() }
                until("connected", 150) { a.ready && b.ready }
            }
            a.give(b, file("a.jpg", 100_000))
            listOf(a, b).forEach { it.on { far.close() } }
            Thread.sleep(2_000)
        }
    }

    @Test fun `a phone that changes networks without a sound is found again`() {
        val ways = nodes.map { n -> Way().also { n.control().setConf("Socks5Proxy", "127.0.0.1:${it.port}") } }
        try {
            val both = two(QUIET).toList()
            both.forEach { it.on { far.open() } }
            until("connected", 150) { both.all { it.ready } }
            // Phone 0 answers, and phone 1 calls.
            for (mover in 0..1) for (sender in 0..1) {
                Thread.sleep(3_000)
                val (from, to) = if (sender == 0) both else both.reversed()
                ways[mover].vanish()
                both[mover].on { far.moved() }
                Thread.sleep(1_000)
                from.send(to, file("$mover$sender.jpg", 200_000))
                timed("phone $mover changed networks, phone $sender sends, until the other one is asked") {
                    until("asked, $mover $sender", 400) { to.ask != null }
                }
                to.answer(true)
                until("sent, $mover $sender", 60) { to.saved.any { it.first == "$mover$sender.jpg" } && from.waiting.isEmpty() }
            }
            for (mover in 0..1) for (sender in 0..1) {
                val (from, to) = if (sender == 0) both else both.reversed()
                val movie = file("$mover$sender.mp4", 60_000_000)
                from.send(to, movie)
                until("asked, $mover $sender", 60) { to.ask != null }
                to.answer(true)
                until("halfway, $mover $sender", 60) { to.progress?.let { !it.finished && it.doneBytes > 20_000_000 } == true }
                ways[mover].vanish()
                both[mover].on { far.moved() }
                timed("phone $mover changed networks while phone $sender was sending 60 MB, until the rest was there") {
                    until("sent, $mover $sender", 300) { to.saved.any { it.first == movie.name } && from.waiting.isEmpty() }
                }
                assertArrayEquals(movie.ref as ByteArray, to.saved.last().second)
            }
            both.forEach { p -> assertEquals("asked once for each", 4, p.asks.get()) }
        } finally {
            nodes.forEach { it.control().resetConf(listOf("Socks5Proxy")) }
            ways.forEach { it.close() }
        }
    }

    @Test fun `closing and opening again works`() {
        val (a, b) = two()
        listOf(a, b).forEach { it.on { far.open() } }
        until("connected", 150) { a.ready && b.ready }
        repeat(2) {
            a.on { far.close() }
            until("noticed", 60) { !b.ready }
            timed("opened again") {
                a.on { far.open() }
                until("connected again", 150) { a.ready && b.ready }
            }
        }
        b.give(a, file("a.jpg", 100_000))
    }

    private companion object {
        /** What a real phone uses. */
        const val QUIET = 30_000L
    }
}
