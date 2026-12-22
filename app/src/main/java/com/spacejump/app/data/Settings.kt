// Changed for the private build of SpaceJump (2026-12-22): no screenshot, no image in any
// request, one allowed host. See MODIFICATIONS.md.
package com.spacejump.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.spacejump.app.agent.SpeechLanguage
import com.spacejump.app.model.ApiKeys
import com.spacejump.app.model.Models
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small pieces of data with an AES key that never leaves the phone's Android Keystore.
 * Each [alias] is its own key.
 */
class Sealer(private val alias: String) {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return generator.generateKey()
    }

    /** The 12-byte IV followed by the sealed bytes. */
    fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    /** Null when the data can't be opened, for example after the key was reset. */
    fun open(sealed: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/** The API keys, each encrypted with a key that never leaves the phone's Android Keystore. */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val sealer = Sealer(ALIAS)

    /** The user's own free Google AI Studio key: the app's only brain. */
    var geminiKey: String
        get() = read(GEMINI)
        set(value) = write(GEMINI, value)

    private fun read(name: String): String {
        val stored = prefs.getString(name, null) ?: return ""
        val bytes = try {
            Base64.decode(stored, Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return ""
        }
        return sealer.open(bytes)?.toString(Charsets.UTF_8)?.let { ApiKeys.clean(it) } ?: ""
    }

    private fun write(name: String, value: String) {
        if (ApiKeys.clean(value).isEmpty()) {
            prefs.edit().remove(name).apply()
            return
        }
        val sealed = sealer.seal(ApiKeys.clean(value).toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)).apply()
    }

    companion object {
        private const val ALIAS = "spacejump_secrets"
        private const val GEMINI = "gemini"
    }
}

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The one model this build asks for. */
    var brainModel: String
        get() = prefs.getString("model_brain", Models.BRAIN) ?: Models.BRAIN
        set(value) = prefs.edit().putString("model_brain", value.trim().ifEmpty { Models.BRAIN }).apply()

    var language: String
        get() = prefs.getString("language", SpeechLanguage.AUTO) ?: SpeechLanguage.AUTO
        set(value) = prefs.edit().putString("language", value.trim()).apply()

    /** Ask for a yes before sending, calling, posting or deleting. Off: a 3-second countdown instead. */
    var askFirst: Boolean
        get() = prefs.getBoolean("ask_first", true)
        set(value) = prefs.edit().putBoolean("ask_first", value).apply()

    /** Let SpaceJump offer to remember things it learns during tasks. */
    var learnFromTasks: Boolean
        get() = prefs.getBoolean("learn_from_tasks", true)
        set(value) = prefs.edit().putBoolean("learn_from_tasks", value).apply()
}
