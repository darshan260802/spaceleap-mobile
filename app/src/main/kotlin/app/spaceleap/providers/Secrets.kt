package app.spaceleap.providers

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Keys and sign-ins, each in a file sealed with a key that never leaves the phone's secure hardware. */
class Secrets(context: Context) {
    private val folder = File(context.noBackupFilesDir, "secrets").apply { mkdirs() }

    fun read(name: String): String {
        val sealed = File(folder, name).takeIf(File::exists)?.readBytes() ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(METHOD)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV))
            cipher.updateAAD(name.toByteArray())
            String(cipher.doFinal(sealed, IV, sealed.size - IV))
        }.getOrDefault("")
    }

    fun write(name: String, value: String) {
        val file = File(folder, name)
        if (value.isEmpty()) { file.delete(); return }
        val cipher = Cipher.getInstance(METHOD)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        // Written beside the old one first, so a crash never leaves half a file.
        val next = File(folder, "$name.new")
        next.writeBytes(cipher.iv + cipher.doFinal(value.toByteArray()))
        next.renameTo(file)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    private companion object { const val METHOD = "AES/GCM/NoPadding"; const val ALIAS = "spaceleap"; const val IV = 12 }
}
