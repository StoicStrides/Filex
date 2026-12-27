package app.filex.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement

/** Somebody that a device is paired with. [far] is whether they're turned on for far away. */
data class About(val id: String, val name: String, val computer: Boolean, val far: Boolean)

/** The question whether to be paired with [who], who [by] is paired with already. */
data class Hello(val by: String, val who: List<String>, val far: Boolean)

/** Copying that isn't over yet: [to] gets connected with [who], once both have said yes. */
data class Copying(val to: String, val who: String)

/**
 * Pairs two devices that this one is paired with, so that nobody has to be in the same place or type in a code. Both are
 * asked. They agree on their secret by themselves: this device only passes on what they say, and can't work it out from
 * that. Anyone who isn't there just now is asked the next time. Runs on the main thread.
 */
class Introducer(private val host: Host) {
    interface Host {
        val myId: String
        /** Someone who's paired with this device, or null. */
        fun about(id: String): About?
        /** They're paired now. */
        fun connect(who: About, secret: ByteArray)
        /** Something to write down. */
        var notes: String
        fun onAsked(hello: Hello?)
        fun onCopying(all: List<Copying>)
        fun say(text: String)
        val now: Long
    }

    /** [who] is to be connected with [to]. First [to] is asked, who gives a [key] for each, and then [who] is, who gives one back. */
    private data class Step(val to: String, val who: String, val at: Int, val key: String = "")
    /** A question for the person here, from [by]. With a [key], it's about one, and the answer is a key too. */
    private class Asked(val link: Link, val by: String, val who: List<About>, val key: String?)

    private val steps = ArrayList<Step>()
    /** For whoever this device said yes to: its own half of the secret, until theirs comes. Only from the one who asked. */
    private val halves = HashMap<String, String>()
    /** What was given back for whom, and to the one who asked, in case it gets lost on the way: their half, and the one from here. */
    private val given = HashMap<String, Pair<String, String>>()
    private val links = HashMap<Any, Link>()
    private val questions = ArrayDeque<Asked>()
    /** Whoever was told no isn't listened to for a while. */
    private val refused = HashMap<String, Long>()

    init {
        runCatching {
            val j = JSONObject(host.notes.ifEmpty { "{}" })
            j.optJSONArray("s")?.let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { steps += Step(it.getString(0), it.getString(1), it.getInt(2), it.getString(3)) } }
            j.optJSONObject("h")?.let { h -> h.keys().forEach { halves[it] = h.getString(it) } }
            j.optJSONObject("g")?.let { g -> g.keys().forEach { k -> given[k] = g.getJSONArray(k).let { it.getString(0) to it.getString(1) } } }
        }
    }

    /** Tells the screen what was still going on when Filex ran before. */
    fun start() = tell()

    private fun write() {
        host.notes = JSONObject().put("s", JSONArray(steps.map { JSONArray(listOf(it.to, it.who, it.at, it.key)) })).put("h", JSONObject(halves as Map<*, *>))
            .put("g", JSONObject(given.mapValues { JSONArray(listOf(it.value.first, it.value.second)) })).toString()
        tell()
    }

    private fun tell() = host.onCopying(steps.mapNotNull { s -> Copying(host.about(s.to)?.name ?: return@mapNotNull null, host.about(s.who)?.name ?: return@mapNotNull null) })

    // --- In the middle ---------------------------------------------------------------------

    /** The person wants [to] to be connected with all of [who]. */
    fun copy(to: String, who: List<String>) {
        for (w in who) if (w != to && steps.none { it.to == to && it.who == w || it.to == w && it.who == to }) steps += Step(to, w, ASK)
        write()
        link(to)?.let(::go)
    }

    fun cancel() {
        steps.clear()
        write()
    }

    private fun link(id: String) = links.values.firstOrNull { it.peerId == id }

    fun onLink(id: Any, link: Link?, state: LinkState) {
        if (state is LinkState.Ready && link != null) {
            // They have found each other, so whatever was kept for that has done its job.
            link.peerId?.let { p -> if (given.keys.removeAll { it.endsWith(" $p") }) write() }
            if (links.put(id, link) !== link) go(link)
        } else links.remove(id)?.let { gone ->
            questions.removeAll { it.link === gone }
            show()
        }
    }

    /** Says whatever that device has to hear. */
    private fun go(link: Link) {
        val id = link.peerId ?: return
        // Whoever was forgotten in the meantime is out of it.
        if (steps.removeAll { host.about(it.to) == null || host.about(it.who) == null }) write()
        val asks = steps.filter { it.to == id && it.at == ASK }
        if (asks.isNotEmpty()) tx(link, "ask") { put("w", JSONArray(asks.map { about(host.about(it.who)!!) })) }
        for (s in steps) {
            if (s.who == id && s.at == MEET) tx(link, "meet") { put("w", about(host.about(s.to)!!)).put("k", s.key) }
            if (s.to == id && s.at == BACK) tx(link, "key") { put("w", about(host.about(s.who)!!)).put("k", s.key) }
        }
    }

    private fun about(a: About) = JSONObject().put("i", a.id).put("n", a.name).put("c", a.computer).put("f", a.far)
    private fun about(j: JSONObject): About? {
        val id = j.optString("i").takeIf { ID.matches(it) && it != host.myId } ?: return null
        return About(id, j.optString("n").filterNot(Char::isISOControl).trim().take(40).ifEmpty { "Another device" }, j.optBoolean("c"), j.optBoolean("f"))
    }

    private fun tx(link: Link, what: String, with: JSONObject.() -> Unit) { link.passHello(JSONObject().put("t", what).apply(with).toString().toByteArray()) }

    fun onMessage(link: Link, data: ByteArray) {
        val by = link.peerId ?: return
        val j = runCatching { JSONObject(String(data)) }.getOrNull() ?: return
        val key = j.optString("k").takeIf { it.length in 1..400 }
        when (j.optString("t")) {
            // For the device that gets connected.
            "ask" -> {
                val all = j.optJSONArray("w") ?: return
                val who = List(minOf(all.length(), MOST)) { all.optJSONObject(it)?.let(::about) }.filterNotNull().distinctBy { it.id }
                val (known, new) = who.partition { host.about(it.id) != null || it.id == by }
                if (known.isNotEmpty()) tx(link, "have") { put("i", JSONArray(known.map { it.id })) }
                if (new.isNotEmpty()) ask(Asked(link, by, new, null))
            }
            "key" -> {
                val who = j.optJSONObject("w")?.let(::about) ?: return
                val half = halves["$by ${who.id}"]
                if (half != null && host.about(who.id) == null) secret(half, key ?: return, who.id)?.let { host.connect(who, it) }
                halves -= "$by ${who.id}"
                write()
                // Also when it came twice, because the last answer got lost.
                tx(link, "done") { put("i", who.id) }
            }
            // For whoever it gets connected with.
            "meet" -> {
                val who = j.optJSONObject("w")?.let(::about) ?: return
                val theirs = key ?: return
                val before = given["$by ${who.id}"]?.takeIf { it.first == theirs }
                if (before != null) tx(link, "back") { put("i", who.id).put("k", before.second) }
                else if (host.about(who.id) != null || who.id == by) tx(link, "have") { put("i", JSONArray(listOf(who.id))) }
                else ask(Asked(link, by, listOf(who), theirs))
            }
            // For the one in the middle. Only the two that it's about have a say in it.
            "have" -> j.optJSONArray("i")?.let { a -> val ids = List(minOf(a.length(), MOST)) { a.optString(it) }; end { (it.to == by && it.who in ids || it.who == by && it.to in ids) && it.at != BACK } }
            "no" -> j.optJSONArray("i")?.let { a ->
                val ids = List(minOf(a.length(), MOST)) { a.optString(it) }
                if (end { it.to == by && it.who in ids || it.who == by && it.to in ids }) host.say("${host.about(by)?.name} said no")
            }
            "yes" -> {
                val keys = j.optJSONObject("k") ?: return
                for ((i, s) in steps.withIndex()) if (s.to == by && s.at == ASK) keys.optString(s.who).takeIf { it.length in 1..400 }?.let { steps[i] = s.copy(at = MEET, key = it) }
                write()
                steps.filter { it.to == by && it.at == MEET }.mapNotNull { link(it.who) }.distinct().forEach(::go)
            }
            "back" -> {
                val i = steps.indexOfFirst { it.who == by && it.to == j.optString("i") && it.at == MEET }
                if (i < 0 || key == null) return
                steps[i] = steps[i].copy(at = BACK, key = key)
                write()
                link(steps[i].to)?.let(::go)
            }
            "done" -> {
                val s = steps.firstOrNull { it.to == by && it.who == j.optString("i") && it.at == BACK } ?: return
                end { it === s }
                host.say("${host.about(s.to)?.name} is connected with ${host.about(s.who)?.name}")
            }
        }
    }

    private fun end(which: (Step) -> Boolean) = steps.removeAll(which).also { if (it) write() }

    // --- Being asked -----------------------------------------------------------------------

    private fun ask(a: Asked) {
        if (host.now < (refused[a.by] ?: 0)) return tx(a.link, "no") { put("i", JSONArray(a.who.map { it.id })) }
        // The same question again takes the place of the one that's there.
        questions.removeAll { it.by == a.by && it.who.any { w -> a.who.any { it.id == w.id } } }
        if (questions.count { it.by == a.by } >= MOST_QUESTIONS) return
        questions += a
        show()
    }

    private fun show() = host.onAsked(questions.firstOrNull()?.let { q -> Hello(host.about(q.by)?.name ?: "A device", q.who.map { it.name }, q.who.any { it.far }) })

    /** What the person said to the question on the screen. */
    fun answer(yes: Boolean) {
        val q = questions.removeFirstOrNull() ?: return
        if (!yes) {
            refused[q.by] = host.now + 600_000
            tx(q.link, "no") { put("i", JSONArray(q.who.map { it.id })) }
            questions.removeAll { it.by == q.by }
            return show()
        }
        if (q.key == null) {
            val keys = JSONObject()
            for (w in q.who) pair().let { (mine, open) -> halves["${q.by} ${w.id}"] = mine; keys.put(w.id, open) }
            write()
            tx(q.link, "yes") { put("k", keys) }
        } else {
            val who = q.who.single()
            val (mine, open) = pair()
            secret(mine, q.key, who.id)?.takeIf { host.about(who.id) == null }?.let { s ->
                // Turned on for far away only as far as the person here has done that for the one who asks.
                host.connect(who.copy(far = who.far && host.about(q.by)?.far == true), s)
                given["${q.by} ${who.id}"] = q.key to open
                write()
                tx(q.link, "back") { put("i", who.id).put("k", open) }
            }
        }
        show()
    }

    /** Someone was forgotten here, so nothing about them is left. */
    fun forget(id: String) {
        val any = halves.keys.removeAll { id in it } or given.keys.removeAll { id in it } or steps.removeAll { it.to == id || it.who == id }
        if (any) write()
    }

    // --- The secret ------------------------------------------------------------------------

    /** A new half to keep, and one to give away. */
    private fun pair() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        .let { Base64.getEncoder().run { encodeToString(it.private.encoded) + " " + encodeToString(it.public.encoded) to encodeToString(it.public.encoded) } }

    /** What both work out from their own half and the other one's, or null when that isn't a key. */
    private fun secret(mine: String, theirs: String, who: String): ByteArray? = runCatching {
        val keys = KeyFactory.getInstance("EC")
        val (private, public) = mine.split(' ')
        val shared = KeyAgreement.getInstance("ECDH").run {
            init(keys.generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(private))))
            doPhase(keys.generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(theirs))), true)
            generateSecret()
        }
        MessageDigest.getInstance("SHA-256").run {
            update("FILEX INTRODUCED".toByteArray())
            for (part in listOf(host.myId, who).sorted() + listOf(public, theirs).sorted()) update((part + "\n").toByteArray())
            digest(shared)
        }
    }.getOrNull()

    private companion object {
        const val ASK = 0
        const val MEET = 1
        const val BACK = 2
        const val MOST = 50
        const val MOST_QUESTIONS = 20
        val ID = Regex("[0-9a-f]{16}")
    }
}
