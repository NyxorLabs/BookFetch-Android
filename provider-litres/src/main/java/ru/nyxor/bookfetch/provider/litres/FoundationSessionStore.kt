package ru.nyxor.bookfetch.provider.litres

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal sealed interface FoundationSessionRead {
    data object Missing : FoundationSessionRead
    data object Unavailable : FoundationSessionRead
    class Available(val session: FoundationSession) : FoundationSessionRead
}

/** App-private, non-backed-up storage. Call on an IO dispatcher. */
internal class FoundationSessionStore(context: Context) {
    private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, "litres-foundation-session.v1"))

    fun save(session: FoundationSession): Boolean = synchronized(lock) {
        try {
            val store = keyStore()
            val key = existingKey(store) ?: generateKey()
            val encrypted = FoundationSessionCipher.encrypt(session, key)
            val output = file.startWrite()
            try {
                output.write(encrypted)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            // AtomicFile can log rather than throw on a failed rename. Verify the committed bytes.
            file.openRead().use {
                it.readNBytesCompat(FoundationSessionCipher.MAX_ENVELOPE_BYTES + 1)
                    .contentEquals(encrypted)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun read(): FoundationSessionRead = synchronized(lock) {
        try {
            val bytes = try {
                file.openRead().use {
                    it.readNBytesCompat(FoundationSessionCipher.MAX_ENVELOPE_BYTES + 1)
                }
            } catch (_: FileNotFoundException) {
                return@synchronized if (file.baseFile.exists()) FoundationSessionRead.Unavailable
                else FoundationSessionRead.Missing
            }
            val key = existingKey(keyStore()) ?: return@synchronized FoundationSessionRead.Unavailable
            FoundationSessionRead.Available(FoundationSessionCipher.decrypt(bytes, key))
        } catch (_: Exception) {
            FoundationSessionRead.Unavailable
        }
    }

    /** Local logout. Server-side revocation is a separate operation. */
    fun clear(): Boolean = synchronized(lock) {
        try {
            val store = keyStore()
            try {
                store.deleteEntry(KEY_ALIAS)
            } finally {
                file.delete()
            }
            !store.containsAlias(KEY_ALIAS) && !file.baseFile.exists()
        } catch (_: Exception) {
            false
        }
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(store: KeyStore): SecretKey? =
        store.getKey(KEY_ALIAS, null) as? SecretKey

    private fun generateKey(): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(
                KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
        }.generateKey()

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            if (n == 0) throw java.io.IOException("No session bytes read")
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    private companion object {
        const val KEY_ALIAS = "bookfetch.litres.foundation.session.v1"
        val lock = Any()
    }
}
