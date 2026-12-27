package app.filex

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.util.Log

/** Puts the paired devices in Android's share menu, by name, so that files go to one of them with a tap. Android keeps this on the phone. */
class ShareNames(private val context: Context) {
    private val shortcuts = context.getSystemService(ShortcutManager::class.java)
    private var shown: List<Triple<String, String, Boolean>>? = null

    fun show(people: List<Person>) {
        val new = people.filter { it.name.isNotBlank() }.map { Triple(it.peer, it.name, it.computer) }
        if (new == shown) return
        shown = new
        runCatching {
            shortcuts.dynamicShortcuts = new.take(shortcuts.maxShortcutCountPerActivity).mapIndexed { i, (peer, name, computer) ->
                ShortcutInfo.Builder(context, peer).setShortLabel(name).setRank(i).setLongLived(true).setCategories(setOf(DEVICE))
                    .setIcon(Icon.createWithResource(context, if (computer) R.mipmap.ic_computer else R.mipmap.ic_phone))
                    .setIntent(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW)).build()
            }
        }.onFailure { Log.w("Filex", "nobody in the share menu", it) }
    }

    /** Whoever gets something often comes first in the menu. */
    fun used(peer: String) {
        runCatching { shortcuts.reportShortcutUsed(peer) }
    }

    private companion object {
        const val DEVICE = "app.filex.DEVICE"
    }
}
