package app.filex.core

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** An open connection of any kind: Bluetooth, Wi-Fi, or a pretend one in a test. */
class Streams(val input: InputStream, val output: OutputStream, val close: () -> Unit) {
    /** Makes another connection to the same place, where that's possible. */
    var again: (() -> Streams)? = null
}

/** What both ends know after agreeing on keys. [token] and [code] are the same on both. */
class Keys(val send: ByteArray, val receive: ByteArray, val token: ByteArray, val code: String)

/**
 * Agrees on fresh keys with whoever is at the other end.
 *
 * That alone doesn't show *who* it is. New phones compare [Keys.code] by eye, and paired phones
 * prove that they hold their shared secret (see [Session]). The first side commits to its key before
 * it sees the other's, so nobody in the middle can try keys until the two codes happen to match.
 */
object Handshake {
    private val MAGIC = "FILEX1".toByteArray()

    fun run(input: InputStream, output: OutputStream, first: Boolean): Keys {
        val inp = DataInputStream(input)
        val pair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val mine = pair.public.encoded + random(32)
        val theirs: ByteArray
        val commit: ByteArray
        if (first) {
            commit = sha256(MAGIC + mine)
            output.write(MAGIC + commit)
            output.flush()
            theirs = readBlock(inp)
            writeBlock(output, mine)
        } else {
            val head = ByteArray(MAGIC.size + 32).also(inp::readFully)
            if (!head.copyOf(MAGIC.size).contentEquals(MAGIC)) throw IOException("not Filex")
            commit = head.copyOfRange(MAGIC.size, head.size)
            writeBlock(output, mine)
            theirs = readBlock(inp)
            if (!MessageDigest.isEqual(commit, sha256(MAGIC + theirs))) throw IOException("key changed")
        }
        if (theirs.contentEquals(mine)) throw IOException("talking to itself")
        val shared = try {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs.copyOf(theirs.size - 32)))
            KeyAgreement.getInstance("ECDH").run {
                init(pair.private)
                doPhase(key, true)
                generateSecret()
            }
        } catch (e: java.security.GeneralSecurityException) {
            throw IOException("bad key", e)
        }
        val transcript = sha256(commit + if (first) mine + theirs else theirs + mine)
        return derive(shared, transcript, first)
    }

    /** Keys for a second connection, from a random [key] that was sent over the first. */
    fun fromKey(key: ByteArray, first: Boolean) = derive(key, "filex-wifi".toByteArray(), first)

    private fun derive(shared: ByteArray, salt: ByteArray, first: Boolean): Keys {
        val prk = hmac(salt, shared)
        fun part(label: String) = hmac(prk, label.toByteArray() + 1)
        val a = part("first to second")
        val b = part("second to first")
        val number = ByteBuffer.wrap(part("code")).long.ushr(1) % 1_000_000
        return Keys(if (first) a else b, if (first) b else a, part("token"), "%06d".format(number))
    }

    fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
    private fun hmac(key: ByteArray, data: ByteArray) =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    private fun writeBlock(out: OutputStream, b: ByteArray) {
        out.write(byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b)
        out.flush()
    }

    private fun readBlock(inp: DataInputStream): ByteArray {
        val n = inp.readUnsignedShort()
        if (n !in 64..512) throw IOException("bad length")
        return ByteArray(n).also(inp::readFully)
    }
}

/**
 * Sends and receives encrypted frames (AES-256-GCM). A frame that was changed, dropped, repeated or
 * moved doesn't decrypt, and the connection closes.
 */
class Pipe(
    private val streams: Streams,
    keys: Keys,
    /** How much of a file goes in one frame. */
    val chunk: Int,
    private val handler: Handler,
    quietMs: Long = 20_000,
    /**
     * Only answers heartbeats instead of sending its own. A sleeping phone can do that, because the
     * question wakes it up, but it can't be relied on to wake up by itself.
     */
    private val answers: Boolean = false,
) {
    /** Called on the pipe's own thread. */
    interface Handler {
        /** The other end has proved that it has the keys. */
        fun onUp(pipe: Pipe)
        fun onFrame(pipe: Pipe, type: Int, data: ByteBuffer)
        fun onClosed(pipe: Pipe)
    }

    private val sendKey = SecretKeySpec(keys.send, "AES")
    private val receiveKey = SecretKeySpec(keys.receive, "AES")
    private val closed = AtomicBoolean()
    private val beatWaiting = AtomicBoolean()
    private val poster = Executors.newSingleThreadExecutor { Thread(it, "filex-post").apply { isDaemon = true } }

    // Fair, so that small messages get their turn while a big file is going out.
    private val lock = ReentrantLock(true)
    private val sealer = Cipher.getInstance(CIPHER)
    // They grow when they're needed, because most connections carry files one way only.
    private var plainOut = EMPTY
    private var sealedOut = EMPTY
    private var sentFrames = 0L

    @Volatile private var heardAt = System.nanoTime()
    @Volatile private var beatMs = quietMs / 5
    @Volatile private var quietMs = quietMs
    private val rhythm = AtomicInteger()

    /** For how long nothing has come in, in milliseconds. */
    val quiet get() = (System.nanoTime() - heardAt) / 1_000_000
    /** How many frames have come in. */
    @Volatile var heard = 0L
        private set
    /** Closed because nothing came from the other side any more, not because either side closed it. */
    @Volatile var silent = false
        private set

    fun start() {
        thread(name = "filex-read", isDaemon = true, block = ::read)
        beat(rhythm.get())
    }

    /** Changes how often the two ends check on each other, and how long a silence may last. */
    fun pace(beatMs: Long, quietMs: Long) {
        this.beatMs = beatMs
        this.quietMs = quietMs
        heardAt = System.nanoTime()
        beat(rhythm.incrementAndGet())
    }

    private fun beat(mine: Int) {
        if (closed.get() || mine != rhythm.get()) return
        if (System.nanoTime() - heardAt > quietMs * 1_000_000) return giveUp()
        if (!answers) sendBeat()
        timer.schedule({ beat(mine) }, beatMs, TimeUnit.MILLISECONDS)
    }

    fun giveUp() {
        silent = true
        thread(isDaemon = true) { close() }
    }

    private fun sendBeat() {
        if (beatWaiting.compareAndSet(false, true)) post(BEAT, ByteArray(0)) { beatWaiting.set(false) }
    }

    /** Queues a small message, and returns straight away. Messages keep their order. */
    fun post(type: Int, data: ByteArray, sent: () -> Unit = {}) {
        try {
            poster.execute {
                try {
                    write(type, data)
                    sent()
                } catch (_: IOException) {
                    close()
                }
            }
        } catch (_: RejectedExecutionException) {
            // Already closed.
        }
    }

    /** Sends one frame, and waits until it has gone. */
    fun write(type: Int, head: ByteArray, body: ByteArray = EMPTY, length: Int = body.size): Unit = lock.withLock {
        if (closed.get()) throw IOException("closed")
        val n = 1 + head.size + length
        if (n + 16 > MAX) throw IOException("too big")
        if (plainOut.size < n) plainOut = ByteArray(roomy(n))
        if (sealedOut.size < n + 20) sealedOut = ByteArray(roomy(n) + 20)
        plainOut[0] = type.toByte()
        head.copyInto(plainOut, 1)
        body.copyInto(plainOut, 1 + head.size, 0, length)
        sealer.init(Cipher.ENCRYPT_MODE, sendKey, nonce(sentFrames++))
        val size = sealer.doFinal(plainOut, 0, n, sealedOut, 4)
        ByteBuffer.wrap(sealedOut).putInt(size)
        streams.output.write(sealedOut, 0, size + 4)
        streams.output.flush()
    }

    private fun read() {
        try {
            val inp = DataInputStream(streams.input)
            val opener = Cipher.getInstance(CIPHER)
            var sealed = EMPTY
            var plain = EMPTY
            var frames = 0L
            while (true) {
                val size = inp.readInt()
                if (size !in 17..MAX) throw IOException("bad length")
                if (sealed.size < size) {
                    sealed = ByteArray(roomy(size))
                    plain = ByteArray(roomy(size))
                }
                inp.readFully(sealed, 0, size)
                opener.init(Cipher.DECRYPT_MODE, receiveKey, nonce(frames++))
                val n = opener.doFinal(sealed, 0, size, plain, 0)
                heardAt = System.nanoTime()
                heard = frames
                if (frames == 1L) handler.onUp(this)
                val type = plain[0].toInt()
                if (type == BEAT) {
                    if (answers) sendBeat()
                    continue
                }
                handler.onFrame(this, type, ByteBuffer.wrap(plain, 1, n - 1).slice())
            }
        } catch (_: Exception) {
            // Whatever went wrong, this connection can't be trusted to continue.
        }
        close()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { streams.close() }
        poster.shutdownNow()
        handler.onClosed(this)
    }

    /** Enough for [n], and at once for a whole piece of a file if it's more than a message. */
    private fun roomy(n: Int) = if (n <= 1_024) 1_024 else maxOf(n, minOf(chunk + 128, n * 4))

    private fun nonce(n: Long) = GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(n).array())

    companion object {
        const val BEAT = 0
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val MAX = 1 shl 20
        private val EMPTY = ByteArray(0)
        val timer: ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { Thread(it, "filex-timer").apply { isDaemon = true } }
    }
}
