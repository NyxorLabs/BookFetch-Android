package ru.nyxor.bookfetch

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs against real app storage across three separately installed APK phases. */
@RunWith(AndroidJUnit4::class)
class ProviderSwitchIntegrationTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as BookFetchApplication
    private val savedId = "485b1578-e551-48a1-92f6-2a6a4b11c001"
    private val pendingId = "485b1578-e551-48a1-92f6-2a6a4b11c002"
    private val owner = "b".repeat(64)
    private val chapterKey = "a".repeat(64)
    private val chapter = byteArrayOf(7,8,9)
    private val savedTitle = "QA provider switch saved"
    private val pendingTitle = "QA provider switch pending"
    private val proof get() = File(app.filesDir,"provider-switch-fixture.epub")
    private fun cache() = AudioChapterCache(File(app.cacheDir,"audio-chapters"))

    @Test fun providerSwitch() {
        val phase = InstrumentationRegistry.getArguments().getString("providerPhase")
        val settings = runBlocking {
            withTimeout(20000) {
                val dao = app.database.downloads()
                val queue = app.downloadQueue
                when (phase) {
                    null -> {
                        assertEquals(listOf("yandex"),app.providers.all().map { it.id })
                        assertTrue(queue.hasHandler("yandex"))
                    }
                    "seed" -> {
                        assertEquals(listOf("yandex"),app.providers.all().map { it.id })
                        assertTrue(queue.hasHandler("yandex"))
                        // Fresh disposable emulator; never overwrite existing records.
                        assertNull(dao.find(savedId))
                        assertNull(dao.find(pendingId))
                        assertTrue(dao.observeAll().first().none { it.state == QueueStates.QUEUED })
                        queue.runUntilIdle()
                        ZipOutputStream(proof.outputStream()).use { zip ->
                            fun entry(name: String, content: String) {
                                zip.putNextEntry(ZipEntry(name))
                                zip.write(content.toByteArray(Charsets.UTF_8))
                                zip.closeEntry()
                            }
                            entry("mimetype","application/epub+zip")
                            entry("META-INF/container.xml","""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
                            entry("book.opf","""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">fixture</dc:identifier><dc:title>Fixture</dc:title><dc:language>en</dc:language></metadata><manifest><item id="page" href="page.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="page"/></spine></package>""")
                            entry("page.xhtml","""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fixture</title></head><body><p>Synthetic test book</p></body></html>""")
                        }
                        val output = DownloadStorage(app,app.settings).saveEpub(null,savedTitle,proof) {}
                        dao.upsert(DownloadJobEntity(savedId,"yandex","TextBook:qa-switch-saved",savedTitle,
                            state=QueueStates.COMPLETED,createdAt=1,bytesDownloaded=output.bytes,totalBytes=output.bytes,
                            outputUri=output.uri,exportAuthorized=true,bookKind="TextBook"))
                        val audioCache = cache()
                        audioCache.prepare(pendingId,owner,2)
                        val part = audioCache.temporary(pendingId).apply { writeBytes(chapter) }
                        audioCache.commit(pendingId,"01.m4a",chapterKey,part) {}
                        dao.upsert(DownloadJobEntity(pendingId,"yandex","AudioBook:qa-switch-pending",pendingTitle,
                            state=QueueStates.QUEUED,createdAt=2,bytesDownloaded=3,chaptersDone=1,chaptersTotal=2,
                            exportAuthorized=true,audioQuality="min",audioContainer="mp3",audioEncoding="vbr4",
                            bookKind="AudioBook"))
                        app.settings.setTheme(AppTheme.DARK)
                        app.settings.setParallelDownloads(2)
                    }
                    "empty","restored" -> {
                        val present = phase == "restored"
                        assertEquals(if(present) listOf("yandex") else emptyList<String>(),app.providers.all().map { it.id })
                        assertEquals(present,queue.hasHandler("yandex"))
                        assertEquals(present,app.accountUis.get("yandex") != null)
                        // Empty build parks queued work. Restored build must not auto-resume.
                        queue.runUntilIdle()
                        val pending = requireNotNull(dao.find(pendingId))
                        assertEquals(QueueStates.PAUSED,pending.state)
                        assertEquals("yandex",pending.providerId)
                        assertEquals("AudioBook:qa-switch-pending",pending.bookId)
                        assertEquals("AudioBook",pending.bookKind)
                        assertEquals(3L,pending.bytesDownloaded)
                        assertEquals(1,pending.chaptersDone)
                        assertEquals(2,pending.chaptersTotal)
                        assertEquals("min",pending.audioQuality)
                        assertEquals("mp3",pending.audioContainer)
                        assertEquals("vbr4",pending.audioEncoding)
                        assertTrue(pending.exportAuthorized)
                        assertArrayEquals(chapter,requireNotNull(cache().load(pendingId,"01.m4a",chapterKey) {}).readBytes())
                        val saved = requireNotNull(dao.find(savedId))
                        assertEquals(QueueStates.COMPLETED,saved.state)
                        val members = SavedBookAccess.inspect(app,saved)
                        assertFalse(members.missing)
                        val member = members.files.single()
                        assertTrue(SavedBookAccess.verify(app,member))
                        assertEquals("application/epub+zip",member.mime)
                        assertArrayEquals(proof.readBytes(),app.contentResolver.openInputStream(member.uri)!!.use { it.readBytes() })
                        val prefs = app.settings.settings.first()
                        assertEquals(AppTheme.DARK,prefs.theme)
                        assertEquals(2,prefs.parallelDownloads)
                        if (!present) {
                            queue.resume(pendingId)
                            assertEquals(pending,dao.find(pendingId))
                        } else {
                            queue.remove(pendingId)
                            queue.remove(savedId,deleteFile=true)
                            assertNull(dao.find(pendingId))
                            assertNull(dao.find(savedId))
                            proof.delete()
                        }
                    }
                    else -> error("Unknown provider switch phase: "+phase)
                }
                app.settings.settings.first()
            }
        }
        if (phase == "empty") {
            compose.setContent {
                MaterialTheme { BookFetchApp(app,settings,false,{},app.downloadQueue,{}) }
            }
            compose.onNodeWithTag("nav-SEARCH").performClick()
            compose.onNodeWithText(app.getString(R.string.search_empty)).assertIsDisplayed()
            compose.onNodeWithTag("nav-CATALOGS").performClick()
            compose.onNodeWithText(app.getString(R.string.catalog_no_sources)).assertIsDisplayed()
            compose.onNodeWithTag("nav-LIBRARY").performClick()
            compose.waitUntil(10000) { compose.onAllNodesWithText(savedTitle).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(savedTitle).assertIsDisplayed()
        }
    }
}
