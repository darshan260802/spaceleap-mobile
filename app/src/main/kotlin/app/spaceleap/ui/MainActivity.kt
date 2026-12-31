package app.spaceleap.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import app.spaceleap.assistant
import app.spaceleap.core.SetupStep
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Goes up on every return, because Android sends no notice when a permission changes. */
    private val visits = mutableIntStateOf(0)
    /** Null shows the list of pages. */
    private var page by mutableStateOf<Page?>(null)
    /** The setup is on the screen, and began with this step. */
    private var setup by mutableStateOf<SetupStep?>(null)
    private val permissions = registerForActivityResult(RequestMultiplePermissions()) { granted ->
        visits.intValue += 1
        // After two refusals Android stops asking, and only its own page can change it.
        if (granted[Manifest.permission.RECORD_AUDIO] == false && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) openAppInfo()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Page.of(savedInstanceState?.getString(PAGE) ?: intent.getStringExtra(PAGE))
        // Shown by itself once. Whoever asked for a page gets that page.
        setup = assistant.settings.now.setup.run { start.takeIf { !isOver && page == null } }
        enableEdgeToEdge()
        setContent { SpaceleapTheme { SettingsScreen(assistant, visits.intValue, page, { page = it }, links, setup, ::endSetup) } }
    }

    private fun endSetup() {
        setup = null
        page = null
        assistant.change { it.copy(setup = it.setup.ended()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Page.of(intent.getStringExtra(PAGE)).let { asked -> page = asked; if (asked != null) setup = null }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(PAGE, page?.word)
    }

    override fun onResume() {
        super.onResume()
        visits.intValue += 1
        assistant.controlChanged()
        lifecycleScope.launch { if (assistant.access.planModels.isEmpty()) assistant.access.loadModels() }
    }

    override fun onStop() {
        super.onStop()
        assistant.cancelRecording("Recording stopped, because you left this page.")
    }

    private fun openAppInfo() = startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))

    private val links = object : SettingsLinks {
        override fun askForMicrophone() = permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS))
        override fun openAccessibility() = startActivity(Intent(ACTION_ACCESSIBILITY_SETTINGS))
        override fun openAssistantChoice() = startActivity(Intent(ACTION_VOICE_INPUT_SETTINGS))
        override fun openAppInfo() = this@MainActivity.openAppInfo()
        override fun showSetup() { setup = SetupStep.entries.first() }
    }

    companion object {
        private const val PAGE = "page"

        /** `page` is a page's name in commands, such as "voice". Without one, the list of pages opens. */
        fun intent(context: Context, page: String? = null): Intent = Intent(context, MainActivity::class.java).putExtra(PAGE, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

interface SettingsLinks {
    fun askForMicrophone()
    fun openAccessibility()
    fun openAssistantChoice()
    fun openAppInfo()
    fun showSetup()
}
