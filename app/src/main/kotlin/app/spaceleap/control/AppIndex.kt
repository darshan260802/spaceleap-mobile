package app.spaceleap.control

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** The apps that can be opened, by the names the user sees. */
class AppIndex(private val context: Context) {
    @Volatile private var apps: Map<String, String> = emptyMap()
    val names: Collection<String> get() = apps.keys

    fun refresh() {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val packages = context.packageManager
        apps = packages.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0)).associate { it.loadLabel(packages).toString() to it.activityInfo.packageName }
    }

    /** An app whose name is exactly these words, give or take spaces and capitals. */
    fun exactName(words: String): String? {
        val wanted = plain(words)
        return apps.keys.firstOrNull { plain(it) == wanted }
    }

    /** The package for a name from the model, which may leave out or add a word. Null when it could be more than one app. */
    fun find(name: String): String? {
        exactName(name)?.let { return apps[it] }
        val wanted = plain(name)
        if (wanted.length < 3) return null
        return apps.filterKeys { plain(it).let { known -> known.contains(wanted) || (known.length >= 4 && wanted.contains(known)) } }.values.distinct().singleOrNull()
    }

    fun nameOf(id: String): String = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(id, 0)).toString()
    }.getOrDefault(id)

    fun launch(id: String): Intent? = context.packageManager.getLaunchIntentForPackage(id)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun plain(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
}
