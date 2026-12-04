package ru.nyxor.bookfetch

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class YandexTokenVault(context: Context, profileOnly: Boolean = false) {
    private val prefs = context.applicationContext.getSharedPreferences(if (profileOnly) "yandex_id_vault" else "yandex_vault", Context.MODE_PRIVATE)
    private val alias = if (profileOnly) "bookfetch.yandex.id.v1" else "bookfetch.yandex.oauth.v1"
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        val ks = keyStore()
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        require(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    @Synchronized fun save(clientId: String, result: YandexOAuth.Result) {
        val expiresAt = System.currentTimeMillis() + result.expiresIn * 1000L
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val aad = "$clientId:$expiresAt".toByteArray(Charsets.UTF_8)
        cipher.updateAAD(aad)
        val encrypted = cipher.doFinal(result.token.toByteArray(Charsets.UTF_8))
        val encoder = Base64.getEncoder()
        check(prefs.edit().putString("client", clientId).putLong("expires", expiresAt)
            .putString("iv", encoder.encodeToString(cipher.iv))
            .putString("ciphertext", encoder.encodeToString(encrypted)).commit())
    }

    @Synchronized fun token(): String? {
        val encrypted = prefs.getString("ciphertext", null) ?: return null
        val expires = prefs.getLong("expires", 0)
        if (expires <= System.currentTimeMillis()) return null
        val client = requireNotNull(prefs.getString("client", null))
        val decoder = Base64.getDecoder()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false),
            GCMParameterSpec(128, decoder.decode(requireNotNull(prefs.getString("iv", null)))))
        cipher.updateAAD("$client:$expires".toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(decoder.decode(encrypted)), Charsets.UTF_8)
    }

    @Synchronized fun status(): String = try {
        when {
            !prefs.contains("ciphertext") -> "empty"
            prefs.getLong("expires", 0) <= System.currentTimeMillis() -> "expired"
            token() != null -> "stored"
            else -> "error"
        }
    } catch (_: Exception) { "error" }

    fun clientId(): String = prefs.getString("client", "") ?: ""

    @Synchronized fun clear() {
        check(prefs.edit().clear().commit())
        keyStore().deleteEntry(alias)
    }
}
