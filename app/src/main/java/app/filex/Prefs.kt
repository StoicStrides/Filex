package app.filex

import app.filex.core.Watch
import app.filex.core.Shared
import android.content.Context
import android.net.Uri
import android.provider.Settings
import androidx.core.content.edit
import app.filex.core.BumpDetector
import app.filex.core.Going
import app.filex.core.Peers
import app.filex.core.Protocol
import app.filex.core.Spot
import app.filex.core.Twice
import java.security.SecureRandom

/** What the usual folder is called on a phone, which has one for each kind of file. */
const val SORTED = "Sorted by type"

/** This phone's identity, what it is paired with, and settings. [computers] is a separate address book. */
class Prefs(context: Context, private val computers: Boolean = false) : Peers {
    private val p = context.getSharedPreferences("filex", Context.MODE_PRIVATE)

    override val myId: String = p.getString("id", null)
        ?: Protocol.hex(ByteArray(8).also { SecureRandom().nextBytes(it) }).also { id -> p.edit { putString("id", id) } }

    private val ownName: String =
        (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: android.os.Build.MODEL)
            .take(40)

    /** What the others see. It goes by what Android calls this phone until the person says something else. */
    override val myName get() = p.getString("myName", null) ?: ownName
    fun setMyName(name: String) = p.edit { putString("myName", tidy(name).ifEmpty { null }) }

    /** The latest version that the person has seen the changes of, or 0 if that isn't known. */
    var newsRead: Int
        get() = p.getInt("newsRead", 0)
        set(v) = p.edit { putInt("newsRead", v) }

    /** When the person last had a new version installed from here, to open Filex again afterwards. */
    var updatingAt: Long
        get() = p.getLong("updatingAt", 0)
        // Right away, because this one is about to be stopped.
        set(v) = p.edit(commit = true) { putLong("updatingAt", v) }

    /** For [app.filex.core.Introducer]. */
    var introductions: String
        get() = p.getString("introductions", null).orEmpty()
        set(v) = p.edit { putString("introductions", v) }

    /** What happens to files that are there already. Before each kind had its own, there was one for all of them, and before that it said whether to skip. */
    fun twice(kind: Kind): Twice = listOf("twice.$kind", "twice").firstNotNullOfOrNull { key -> p.getString(key, null)?.let { t -> Twice.entries.firstOrNull { it.name == t } } }
        ?: if (p.getBoolean("skips", false)) Twice.SKIP else Twice.BOTH
    fun setTwice(kind: Kind, v: Twice) = p.edit { putString("twice.$kind", v.name) }

    /** Whether what's copied here goes to computers when Filex opens, and when the last thing that went was copied. */
    var sendsClips: Boolean
        get() = p.getBoolean("sendsClips", false)
        set(v) = p.edit { putBoolean("sendsClips", v) }
    var clipAt: Long
        get() = p.getLong("clipAt", 0)
        set(v) = p.edit { putLong("clipAt", v) }

    var threshold: Float
        get() = p.getFloat("threshold", BumpDetector.NORMAL)
        set(v) = p.edit { putFloat("threshold", v) }

    var look: Look
        get() {
            val d = Look()
            return Look(
                p.getString("glow", d.glow)!!, p.getFloat("hue", d.hue), p.getFloat("thickness", d.thickness),
                p.getInt("haptics", d.haptics), Mode.entries.getOrElse(p.getInt("mode", 0)) { Mode.AUTO }, p.getBoolean("glass", d.glass),
            )
        }
        set(v) = p.edit {
            putString("glow", v.glow)
            putFloat("hue", v.hue)
            putFloat("thickness", v.thickness)
            putInt("haptics", v.haptics)
            putInt("mode", v.mode.ordinal)
            putBoolean("glass", v.glass)
        }

    override val hasPeers: Boolean get() = p.all.keys.any { it.startsWith(peer) }

    override fun secret(id: String): ByteArray? = p.getString(peer + id, null)?.let(Protocol::unhex)

    override fun remember(id: String, secret: ByteArray) = p.edit { putString(peer + id, Protocol.hex(secret)) }

    /** What the person here calls it, or else what it calls itself. */
    override fun name(id: String): String? = p.getString("nick:$id", null) ?: p.getString(names + id, null)
    fun setName(id: String, name: String) = p.edit { putString("nick:$id", tidy(name).ifEmpty { null }) }
    private fun tidy(name: String) = name.filterNot(Char::isISOControl).trim().take(40)

    override fun rename(id: String, name: String) = p.edit { putString(names + id, name) }

    fun forget(id: String) = p.edit { for (about in ABOUT + peer + names) remove(about + id) }

    fun forgetAll() = p.edit {
        for (id in everyone) for (about in ABOUT) remove(about + id)
        p.all.keys.filter { it.startsWith(peer) || it.startsWith(names) }.forEach(::remove)
    }

    /** The places on a computer, also for when it's off. */
    fun spotsOf(id: String): List<Spot> =
        p.getString("spots:$id", null).orEmpty().split('\n').mapNotNull { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { Spot(it[0], it[1]) } }
    fun setSpotsOf(id: String, spots: List<Spot>) = p.edit { putString("spots:$id", spots.joinToString("\n") { "${it.id}\t${it.name}" }.ifEmpty { null }) }

    /** Which of them files went to the last time. */
    fun wentOf(id: String) = Going.read(p.getString("went:$id", null))
    fun setWentOf(id: String, went: Map<String, String>) = p.edit { putString("went:$id", Going.write(went)) }

    /** Everyone that this phone is paired with. */
    val everyone: List<String> get() = p.all.keys.filter { it.startsWith(peer) }.map { it.removePrefix(peer) }

    /** Who may send files from far away, and get them. Nobody, until the person turns someone on. */
    var far: Set<String>
        get() = p.getStringSet("far", null).orEmpty().toSet()
        set(v) = p.edit { putStringSet("far", v) }

    /** Who files may go straight to, without Tor. Only ever some of [far]. */
    var straight: Set<String>
        get() = p.getStringSet("straight", null).orEmpty().toSet()
        set(v) = p.edit { putStringSet("straight", v) }

    /** Whose files are saved without asking. Only ever some of [far]. */
    var noAsk: Set<String>
        get() = p.getStringSet("noAsk", null).orEmpty().toSet()
        set(v) = p.edit { putStringSet("noAsk", v) }

    /** Whether that may use mobile data. */
    var farMobile: Boolean
        get() = p.getBoolean("farMobile", false)
        set(v) = p.edit { putBoolean("farMobile", v) }

    /** Whether Android has asked the person if Filex may keep going out of sight. Once is enough. */
    var askedToStay: Boolean
        get() = p.getBoolean("askedToStay", false)
        set(v) = p.edit { putBoolean("askedToStay", v) }

    /** Whether that goes on while Filex is closed. */
    var farAlways: Boolean
        get() = p.getBoolean("farAlways", false)
        set(v) = p.edit { putBoolean("farAlways", v) }

    /** Whether Filex has already asked to show notifications. It asks once. */
    var askedToNotify: Boolean
        get() = p.getBoolean("askedToNotify", false)
        set(v) = p.edit { putBoolean("askedToNotify", v) }

    /** Whether Filex has already asked to see where photos were taken. It asks once. */
    var askedForPlaces: Boolean
        get() = p.getBoolean("askedForPlaces", false)
        set(v) = p.edit { putBoolean("askedForPlaces", v) }

    /** Whether computers can reach this phone while Filex is closed. Off until the person wants it. */
    var background: Boolean
        get() = p.getBoolean("background", false)
        set(v) = p.edit { putBoolean("background", v) }

    /** Whether to take over what's copied on a computer. The computer only sends it if that's on there too. */
    var takesClips: Boolean
        get() = p.getBoolean("takesClips", true)
        set(v) = p.edit { putBoolean("takesClips", v) }

    /** The folder that was picked for saving something in, or null for the usual one. */
    fun place(kind: Kind): Uri? = p.getString("place:$kind", null)?.let(Uri::parse)

    /** Folders that something was moved to, which Android lets Filex read for the list of recent files. */
    var movedTo: Set<Uri>
        get() = p.getStringSet("movedTo", emptySet())!!.mapTo(HashSet(), Uri::parse)
        set(v) = p.edit { putStringSet("movedTo", v.mapTo(HashSet(), Uri::toString)) }

    fun setPlace(kind: Kind, folder: Uri?) = p.edit { putString("place:$kind", folder?.toString()) }

    /** The folders that the person added, for others to pick. */
    var own: List<Own>
        get() = p.getString("own", null).orEmpty().split('\n').mapNotNull { line ->
            line.split('\t').takeIf { it.size == 4 }?.let { (id, name, twice, folder) -> Own(Spot(id, name), Uri.parse(folder), Twice.entries.firstOrNull { it.name == twice } ?: Twice.BOTH) }
        }
        set(v) = p.edit { putString("own", v.joinToString("\n") { "${it.spot.id}\t${it.spot.name}\t${it.twice.name}\t${it.folder}" }.ifEmpty { null }) }

    /** Whether a device may pick one of those. The person's own devices may, until they say something else. */
    fun mayPick(id: String) = p.getBoolean("picks:$id", id in noAsk)
    fun setMayPick(id: String, may: Boolean) = p.edit { putBoolean("picks:$id", may) }

    override fun spots(id: String): List<Spot> = own.takeIf { it.isNotEmpty() && mayPick(id) }?.let { all -> listOf(Spot("", SORTED)) + all.map { it.spot } }.orEmpty()

    /** Whether something is still saved in [folder]. Android lets go of the others. */
    fun uses(folder: Uri) = Kind.entries.any { place(it) == folder } || own.any { it.folder == folder } || shared.any { it.second == folder } || watches.any { Uri.parse(it.folder) == folder }

    /** The folders that others can get files from, and who may do that. Nobody, until the person says so. */
    var shared: List<Pair<Shared, Uri>>
        get() = p.getString("shared", null).orEmpty().split('\n').mapNotNull { line -> line.split('\t').takeIf { it.size == 3 }?.let { Shared(it[0], it[1]) to Uri.parse(it[2]) } }
        set(v) = p.edit { putString("shared", v.joinToString("\n") { (s, f) -> "${s.id}\t${s.name}\t$f" }.ifEmpty { null }) }
    /** The folders whose new files go to another device. */
    var watches: List<Watch>
        get() = Watch.read(p.getString("watches", null))
        set(v) = p.edit { putString("watches", Watch.write(v).ifEmpty { null }) }

    /** Where files that were asked for go, if they aren't sorted by type. */
    var into: String
        get() = p.getString("into", null).orEmpty()
        set(v) = p.edit { putString("into", v.ifEmpty { null }) }

    fun mayGet(id: String) = p.getBoolean("gets:$id", false)
    fun setMayGet(id: String, may: Boolean) = p.edit { if (may) putBoolean("gets:$id", true) else remove("gets:$id") }

    /** Who's on the screen where the person says who files are for. */
    var front: Front
        get() = Front.read(p.getString("front", null))
        set(v) = p.edit { putString("front", v.write()) }

    private companion object {
        val ABOUT = listOf("spots:", "went:", "nick:", "picks:", "gets:")
    }

    private val peer get() = if (computers) "computer:" else "peer:"
    private val names get() = if (computers) "computerName:" else "name:"
}
