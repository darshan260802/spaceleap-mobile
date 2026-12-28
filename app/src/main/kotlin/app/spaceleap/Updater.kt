package app.spaceleap

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import app.spaceleap.assistant.Notices
import app.spaceleap.core.Release
import app.spaceleap.core.Version
import app.spaceleap.providers.Http
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Looks for new versions and opens the download. It doesn't install them: an app that may use Accessibility and also install apps looks like
 * malware to Android, and rightly so. Android itself makes sure that an update comes from the same maker.
 */
class Updater(private val context: Context, private val scope: CoroutineScope, private val settings: SettingsStore) {
    sealed interface State {
        data object None : State
        data object Checking : State
        data object Current : State
        data class Available(val release: Release) : State
        data class Failed(val reason: String) : State
    }

    var state by mutableStateOf<State>(State.None)
        private set
    val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    /** Once a day at most, when Spaceleap is used anyway. */
    fun checkDaily() {
        val now = System.currentTimeMillis()
        if (settings.now.checksUpdates && now - settings.now.updatesCheckedAt > 24 * 3600_000L) check(byHand = false)
    }

    /** `byHand` shows the outcome whatever it is. */
    fun check(byHand: Boolean) {
        if (state == State.Checking) return
        val before = state
        state = State.Checking
        scope.launch {
            state = try {
                val release = withContext(Dispatchers.IO) { newest() }
                settings.update { it.copy(updatesCheckedAt = System.currentTimeMillis()) }
                val current = Version.of(version)
                if (release == null || current == null || release.version <= current) State.Current else State.Available(release).also { if (!byHand && before != it) Notices.tellAbout(context, release) }
            } catch (_: IOException) {
                // Nobody asked, so being offline is nothing to report.
                if (byHand) State.Failed("GitHub couldn’t be reached. Please try again later.") else before
            }
        }
    }

    /** Null while nothing has been published. */
    private fun newest(): Release? = Http.client.newCall(Request.Builder().url(FEED).header("Accept", "application/vnd.github+json").build()).execute().use { response ->
        when {
            response.code == 404 -> null
            !response.isSuccessful -> throw IOException()
            else -> Release.of(response.body.string())
        }
    }

    fun download(release: Release) = context.startActivity(Intent(Intent.ACTION_VIEW, release.download.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private companion object { const val FEED = "https://api.github.com/repos/darshan260802/spaceleap-mobile/releases/latest" }
}
