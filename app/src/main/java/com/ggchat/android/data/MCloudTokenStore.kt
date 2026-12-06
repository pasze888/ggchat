package com.ggchat.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** MCloud 的移动账号令牌不入 Provider JSON，也不进入现有的 Provider 备份。 */
class MCloudTokenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mcloud_tokens", Context.MODE_PRIVATE)

    fun read(providerId: String): String {
        if (providerId.isBlank()) return ""
        val encoded = prefs.getString(providerId, null) ?: return ""
        return synchronized(LOCK) {
            runCatching { decrypt(providerId, encoded) }.getOrDefault("")
        }
    }

    /** 先完成所有加密，再一次性写 Preferences；加密失败时保留旧值。 */
    fun sync(tokens: Map<String, String>) = synchronized(LOCK) {
        val encrypted = tokens.mapValues { (providerId, token) ->
            if (token.isBlank()) "" else encrypt(providerId, token)
        }
        val editor = prefs.edit()
        prefs.all.keys.filter { it !in tokens }.forEach(editor::remove)
        encrypted.forEach { (providerId, value) ->
            if (value.isEmpty()) editor.remove(providerId) else editor.putString(providerId, value)
        }
        editor.apply()
    }

    private fun encrypt(providerId: String, token: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val data = Base64.encodeToString(cipher.doFinal(token.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$VERSION.$iv.$data"
    }

    private fun decrypt(providerId: String, encoded: String): String {
        val parts = encoded.split('.', limit = 3)
        require(parts.size == 3 && parts[0] == VERSION) { "Unsupported token format" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val iv = Base64.decode(parts[1], Base64.NO_WRAP)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        cipher.updateAAD(providerId.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val VERSION = "v1"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val KEY_ALIAS = "ggchat.mcloud.tokens"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        val LOCK = Any()
    }
}
