package ru.nyxor.bookfetch

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import ru.nyxor.bookfetch.provider.BookReference

data class EpubProgress(val stage: String, val bytes: Long = 0, val total: Long? = null)
data class SavedEpub(val uri: String, val bytes: Long)

class YandexEpubDownloader(context: Context, private val vault: YandexTokenVault,
    private val settings: SettingsRepository) {
    private val app = context.applicationContext
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(180, TimeUnit.SECONDS).build()

    private fun request(url: String, token: String, content: Boolean): Request =
        Request.Builder().url(url)
            .header("auth-token", token).header("User-Agent", "BookFetch-Android/1")
            .header("Accept", if (content) "application/epub+zip, application/zip, application/octet-stream" else "application/json")
            .header("Accept-Encoding", "identity").build()

    private fun status(response: Response) {
        if (response.code != 200) throw EpubFailure(when(response.code) {
            401 -> "auth"
            403 -> "denied"
            404 -> "unavailable"
            429 -> "rate"
            in 300..399 -> "redirect"
            else -> "network"
        })
        if (!response.header("Content-Encoding", "identity").equals("identity", true))
            throw EpubFailure("invalid")
    }

    suspend fun download(book: BookReference, folder: String?, progress: suspend (EpubProgress) -> Unit): SavedEpub =
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            val uid = book.id.removePrefix("TextBook:")
            if (book.providerId != "yandex" || book.kind != "TextBook" ||
                !book.id.startsWith("TextBook:") || !uid.matches(Regex("[A-Za-z0-9_-]{1,160}")))
                throw EpubFailure("unavailable")
            if (folder == null || !settings.hasFolderAccess(folder)) throw EpubFailure("folder")
            val token = try { vault.token() } catch (_: Exception) { null } ?: throw EpubFailure("auth")
            val temp = File.createTempFile("epub-", ".part", app.cacheDir)
            var output: Uri? = null
            var complete = false
            try {
                progress(EpubProgress("metadata"))
                val archive = client.newCall(request("https://api.bookmate.yandex.net/api/v5/books/$uid", token, false)).execute().use { response ->
                    status(response)
                    val body = response.body ?: throw EpubFailure("invalid")
                    if (body.contentType()?.subtype != "json") throw EpubFailure("invalid")
                    val raw = java.io.ByteArrayOutputStream()
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            ctx.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (raw.size() + n > 1048576) throw EpubFailure("invalid")
                            raw.write(buffer, 0, n)
                        }
                    }
                    exportUrl(JSONObject(raw.toString("UTF-8")), uid)
                }
                ctx.ensureActive()
                client.newCall(request(archive, token, true)).execute().use { response ->
                    status(response)
                    val body = response.body ?: throw EpubFailure("invalid")
                    val total = body.contentLength().takeIf { it >= 0 }
                    if (total != null && total !in 1..EpubArchive.MAX_BYTES) throw EpubFailure("invalid")
                    var done = 0L
                    var last = 0L
                    progress(EpubProgress("download", 0, total))
                    temp.outputStream().use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                ctx.ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                done += n
                                if (done > EpubArchive.MAX_BYTES) throw EpubFailure("invalid")
                                out.write(buffer, 0, n)
                                val now = android.os.SystemClock.elapsedRealtime()
                                if (now - last >= 250) {
                                    progress(EpubProgress("download", done, total))
                                    last = now
                                }
                            }
                        }
                    }
                    if (done == 0L || (total != null && done != total)) throw EpubFailure("invalid")
                }
                progress(EpubProgress("validate", temp.length()))
                EpubArchive.validate(temp) { ctx.ensureActive() }
                progress(EpubProgress("save", temp.length()))
                ctx.ensureActive()
                val tree = Uri.parse(folder)
                val directory = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val resolver = app.contentResolver
                val document = DocumentsContract.createDocument(resolver, directory, "application/epub+zip",
                    EpubArchive.fileName(book.title)) ?: throw EpubFailure("folder")
                output = document
                (resolver.openOutputStream(document, "w") ?: throw EpubFailure("folder")).use { out ->
                    temp.inputStream().use { input ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            ctx.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                }
                ctx.ensureActive()
                complete = true
                SavedEpub(document.toString(), temp.length())
            } catch (e: CancellationException) { throw e }
            catch (e: EpubFailure) { throw e }
            catch (_: SecurityException) { throw EpubFailure("folder") }
            catch (_: IOException) { throw EpubFailure("network") }
            catch (_: Exception) { throw EpubFailure("invalid") }
            finally {
                temp.delete()
                if (!complete) output?.let { runCatching { DocumentsContract.deleteDocument(app.contentResolver, it) } }
            }
        }

    companion object {
        // Conservative experimental contract: no download inferred from reading access.
        // Require an explicit export grant AND a service-provided file URL.
        fun exportUrl(root: JSONObject, uid: String): String {
            val book = root.optJSONObject("book") ?: root
            if (book.opt("can_be_read") != true) throw EpubFailure("denied")
            if (book.optString("source_type") == "serial" || book.optString("uuid", uid) != uid)
                throw EpubFailure("unavailable")
            val export = book.optJSONObject("export") ?: throw EpubFailure("unavailable")
            if (export.opt("allowed") != true || book.opt("can_be_downloaded") == false)
                throw EpubFailure("denied")
            val url = export.opt("url") as? String ?: throw EpubFailure("unavailable")
            val uri = try { java.net.URI(url) } catch (_: Exception) { throw EpubFailure("invalid") }
            if (uri.scheme != "https" || uri.host != "api.bookmate.yandex.net" ||
                uri.port !in listOf(-1, 443) || uri.rawUserInfo != null || uri.rawFragment != null ||
                uri.rawPath != "/api/v5/books/$uid/content/v4" || uri.rawQuery != null)
                throw EpubFailure("unavailable")
            return url
        }
    }
}
