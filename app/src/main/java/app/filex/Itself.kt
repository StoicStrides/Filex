package app.filex

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import app.filex.core.Itself
import app.filex.core.News
import java.io.File

/**
 * The Filex on this phone. Android asks the person before it replaces it, and checks for itself who the new one is from.
 * [screen] is Filex on the screen, if it's there. When the installer comes from there, Android lets Filex open again.
 */
fun itself(app: Context, screen: () -> Context? = { null }): Itself {
    val packages = app.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val mine = packages.getPackageInfo(app.packageName, flags)
    fun signers(info: PackageInfo) = info.signingInfo?.apkContentsSigners.orEmpty().mapTo(HashSet()) { it.toCharsString() }
    return Itself(
        "android", mine.longVersionCode.toInt(),
        own = { File(app.applicationInfo.sourceDir).takeIf { it.canRead() && app.applicationInfo.splitSourceDirs.isNullOrEmpty() } },
        real = { file, build ->
            val new = packages.getPackageArchiveInfo(file.path, flags)
            new != null && new.packageName == app.packageName && new.longVersionCode == build.toLong() && signers(new).let { it.isNotEmpty() && it == signers(mine) }
        },
        install = { file ->
            Prefs(app).updatingAt = System.currentTimeMillis()
            val from = screen()
            (from ?: app).startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(app, "${app.packageName}.files", file), "application/vnd.android.package-archive")
                    // Android's installer makes way for Filex when it's done, instead of saying so.
                    .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or if (from == null) Intent.FLAG_ACTIVITY_NEW_TASK else 0),
            )
        },
    )
}

/** What changed since the version that was here before. Someone who's new doesn't need to hear about that. */
fun unread(app: Context, prefs: Prefs): List<News> {
    val mine = app.packageManager.getPackageInfo(app.packageName, 0)
    val build = mine.longVersionCode.toInt()
    // Versions up to 55 didn't say which one it was.
    if (prefs.newsRead == 0) prefs.newsRead = if (mine.firstInstallTime == mine.lastUpdateTime) build else 55
    return app.assets.open("news.txt").bufferedReader().useLines { News.since(News.read(it, computer = false), prefs.newsRead, build) }
}
