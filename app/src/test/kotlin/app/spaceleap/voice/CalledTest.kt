package app.spaceleap.voice

import android.Manifest
import android.accessibilityservice.AccessibilityService
import androidx.test.core.app.ApplicationProvider
import app.spaceleap.Assistant
import app.spaceleap.Connection
import app.spaceleap.SpaceleapApp
import app.spaceleap.control.ControlService
import app.spaceleap.core.ProviderConfig
import app.spaceleap.core.ProviderKind
import app.spaceleap.providers.Secrets
import app.spaceleap.voice.Room.Companion.pause
import app.spaceleap.voice.Room.Companion.phrase
import app.spaceleap.voice.Room.Companion.waitFor
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.time.Duration
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

class PitchApp : SpaceleapApp() { override fun create() = Assistant(this, PitchModel) }

/** The whole way through the assistant itself: recorded in the settings, saved, waited for in the background, and called. */
@RunWith(RobolectricTestRunner::class)
@Config(application = PitchApp::class)
class CalledTest {
    @Before fun prepare() {
        Security.addProvider(PhoneKeys)
        // The bar draws without end, so its frames have to take time as on a screen.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }
    @After fun removeKeys() = Security.removeProvider(PhoneKeys.name)

    @Test fun recordedOnceItOpensTheBarEveryTime() {
        val app = ApplicationProvider.getApplicationContext<SpaceleapApp>()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val assistant = app.assistant
        val control = Robolectric.buildService(ControlService::class.java).create().get()
        // The bar is there. Only the keys can't be watched, because Accessibility itself isn't connected here.
        runCatching { AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(control) }
        assistant.controlChanged()
        // Nothing answers there, and nothing is asked.
        assistant.change { it.copy(checksUpdates = false, connection = Connection.ANTHROPIC, anthropic = ProviderConfig(ProviderKind.ANTHROPIC, "http://127.0.0.1:9", "none")) }
        assertTrue(assistant.hasControl && assistant.access.hasModel && !assistant.settings.now.wakeIsTaught)

        // The first try is interrupted by leaving the page. It says so, and the second one works.
        Room().play(pause() + phrase() + pause(60.0))
        assistant.recordPhrase("Hello there")
        waitFor("one") { (assistant.wakeRecorder.state as? WakeRecorder.State.Recording)?.count == 1 }
        assistant.cancelRecording("Recording stopped, because you left this page.")
        assertEquals(WakeRecorder.State.Failed("Recording stopped, because you left this page."), assistant.wakeRecorder.state)
        assertFalse(assistant.settings.now.wakes)
        Room().play(pause() + phrase() + pause() + phrase() + pause() + phrase() + pause())
        assistant.recordPhrase("Hello there")
        // It waits for the phrase the moment it is saved, so by then the room has to be quiet.
        waitFor("saving", { assistant.wakeRecorder.state }) { (assistant.wakeRecorder.state as? WakeRecorder.State.Recording)?.count == 2 }
        waitFor("saving", { assistant.wakeRecorder.state }) { !assistant.wakeRecorder.isRecording }
        assertEquals(WakeRecorder.State.Saved("Hello there"), assistant.wakeRecorder.state)
        assertEquals(listOf("Hello there"), assistant.settings.now.wakePhrases)
        assertNull(assistant.wakeProblem)

        // What is on the disk is enough after a restart.
        assertTrue(WakeStore(Secrets(app)).profile != null)

        repeat(2) {
            // It listens on by itself after the bar is closed.
            Room().play(pause(3.0) + phrase() + pause(60.0))
            assistant.close()
            assertFalse(assistant.isOpen)
            waitFor("the bar", { assistant.wakeProblem }) { assistant.isOpen }
        }
        // The button in the bar ends it, whether the phrase or a request is being heard.
        assistant.stopListening()
        assertFalse(assistant.isListening)
        // Turned off, it lets go of the microphone. Otherwise it would go on into the next test.
        assistant.change { it.copy(wakes = false) }
        assistant.close()
        Thread.sleep(100)
    }
}

/** Stands in for the phone's secure hardware. */
@Suppress("DEPRECATION") private object PhoneKeys : Provider("AndroidKeyStore", 1.0, "") {
    val kept = mutableMapOf<String, Key>()
    init { put("KeyStore.AndroidKeyStore", Store::class.java.name); put("KeyGenerator.AES", Generator::class.java.name) }
    private fun readResolve(): Any = PhoneKeys

    class Generator : KeyGeneratorSpi() {
        override fun engineInit(random: SecureRandom?) = Unit
        override fun engineInit(params: AlgorithmParameterSpec?, random: SecureRandom?) = Unit
        override fun engineInit(size: Int, random: SecureRandom?) = Unit
        override fun engineGenerateKey(): SecretKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES").also { kept["spaceleap"] = it }
    }

    class Store : KeyStoreSpi() {
        override fun engineGetKey(alias: String, password: CharArray?) = kept[alias]
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date? = null
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases() = Collections.enumeration(kept.keys)
        override fun engineContainsAlias(alias: String?) = alias in kept
        override fun engineSize() = kept.size
        override fun engineIsKeyEntry(alias: String?) = alias in kept
        override fun engineIsCertificateEntry(alias: String?) = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
    }
}
