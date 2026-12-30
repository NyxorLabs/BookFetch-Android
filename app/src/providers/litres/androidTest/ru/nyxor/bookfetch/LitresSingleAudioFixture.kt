// Access the provider's internal staging bridge only from the test APK.
@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package ru.nyxor.bookfetch

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import ru.nyxor.bookfetch.provider.*
import ru.nyxor.bookfetch.provider.litres.*

internal suspend fun withSingleAudioQueue(variant: String, extension: String, mime: String,
    afterProgress: suspend (EpubProgress) -> Unit = {},
    fileCount: Int = 1,
    grantAllowed: (String) -> Boolean = { true },
    createSources: suspend (File) -> Map<String, ByteArray>,
    verify: suspend (BookProvider, DownloadQueue, DownloadDao, BookReference, AudioChapterCache) -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(context.cacheDir, "single-queue-" + UUID.randomUUID()).apply { check(mkdir()) }
    val cache = AudioChapterCache(File(root, "chapters"))
    val journal = PublicationJournal(File(root, "receipts"))
    val storage = DownloadStorage(context, SettingsRepository(context), journal)
    val db = Room.inMemoryDatabaseBuilder(context, BookFetchDatabase::class.java).build()
    val dao = db.downloads()
    try {
        val sources = createSources(root)
        val session = FoundationSession("1", "", "", 1, emptyList())
        val network = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Cookie"))
            val bytes = sources.getValue(requireNotNull(request.url.queryParameter("art_id")))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                .body(bytes.toResponseBody(mime.toMediaType())).build()
        }.build()
        val resolver = LitresAudioResolver { id, chapter, requested ->
            assertEquals(variant, requested)
            val entry = FoundationAudioChapter("98", 1, "fixture.$extension", sources.getValue(id).size.toLong(),
                mime)
            val entries = List(fileCount) { i -> entry.copy(id = (98 + i).toString(), position = i + 1) }
            val url = chapter?.takeIf { grantAllowed(id) }?.let {
                "https://content.litres.ru/download_book?art_id=$id&file_id=$it&mimetype=${mime.replace("/","%2F")}&fname=fixture.$extension"
                    .toHttpUrl()
            }
            FoundationAudioResult(session, entries, url)
        }
        val transfer = LitresAudioFileTransfer(cache, network)
        val fetcher = LitresChapterFetcher { job, id, chapter, grant, name, key, report ->
            transfer.fetch(job, id, chapter, grant, name, key, report)
        }
        val downloader = LitresAudioDownloader(LitresAudioChapters(cache, resolver, fetcher), storage, cache,
            mp3Native = ru.nyxor.bookfetch.BuildConfig.MP3_NATIVE)
        val catalog = object : BookProvider {
            override val id = "litres"
            override val downloadKinds = setOf(BookKind.AUDIO)
            override val supportsAudioSourceVariants = true
            override fun acceptsAudioSourceVariant(id: String) = id == variant
            override suspend fun audioSourceVariants(bookId: String) =
                listOf(AudioSourceVariant(variant, fileCount, sources.getValue(bookId).size.toLong() * fileCount))
            override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
        }
        val modules = ProviderModuleRegistry(listOf(ProviderModule(catalog, transfer = downloader)))
        val queue = DownloadQueue(dao, mapOf(catalog.id to DownloadHandler { job, report ->
            modules.download(job.toProviderDownloadRequest(), null) { event ->
                report(event)
                afterProgress(event)
            }
        }), deleteOutput = storage::deleteSavedOutput, clearPartial = { cache.clear(it) },
            readPartial = { 0L to null }, publicationJournal = journal, providers = modules.catalogs)
        val book = BookReference("litres", "10", "BookFetch $extension " + UUID.randomUUID(), kind = BookKind.AUDIO)
        verify(catalog, queue, dao, book, cache)
        assertFalse(queue.engineError.value)
    } finally {
        withContext(NonCancellable) {
            for (row in dao.observeAll().first()) {
                row.outputUri?.let { storage.deleteSavedOutput(it, row.bytesDownloaded) }
                assertEquals(PublicationJournal.State.None, journal.read(row.id))
            }
            db.close()
            root.deleteRecursively()
        }
    }
}
