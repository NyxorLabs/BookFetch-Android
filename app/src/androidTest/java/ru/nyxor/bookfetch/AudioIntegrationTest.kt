package ru.nyxor.bookfetch

import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun work() = File(context.cacheDir,"audio-test-"+UUID.randomUUID()).apply { check(mkdir()) }
    private fun fixture(dir: File,name:String) = File(dir,name).apply {
        instrumentation.context.assets.open(name).use { input -> outputStream().use { input.copyTo(it) } }
    }
    private fun hash(file:File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    private fun media(file:File,rate:Int,channels:Int,durationRange:LongRange) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val index = (0 until extractor.trackCount).single {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)=="audio/mpeg"
            }
            val format = extractor.getTrackFormat(index)
            assertEquals(rate,format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            assertEquals(channels,format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            extractor.selectTrack(index)
            var samples=0
            while(extractor.sampleTrackIndex>=0) {
                assertTrue(extractor.sampleTime>=0)
                samples++
                if(!extractor.advance()) break
            }
            assertTrue("MP3 packet count: "+samples,samples>20)
        } finally { extractor.release() }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(file.absolutePath)
            val duration = requireNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
            assertTrue("Duration: "+duration,duration in durationRange)
        } finally { reader.release() }
    }

    @Test fun androidCbrVbrAndTaggedOutput() = runBlocking {
        assertTrue("CI must use the native MP3 build",BuildConfig.MP3_NATIVE)
        // Exercise real RemoteViews inflation with Android resources, both bars,
        // queue visibility and the state-dependent notification action.
        instrumentation.runOnMainSync {
            val job=DownloadJobEntity(UUID.randomUUID().toString(),"yandex","AudioBook:fixture","Fixture",createdAt=1,
                state=QueueStates.RUNNING,stage="audio_transcode",chaptersDone=13,chaptersTotal=13,
                currentChapter=2,chapterBytes=1360,chapterTotalBytes=13000,
                audioContainer="mp3",audioEncoding="vbr4",transcodeChapterPermille=360)
            val parent=android.widget.FrameLayout(context)
            val compact=context.transcodeNotificationView(job,0,null,false).apply(context,parent)
            assertEquals(10,compact.findViewById<android.widget.ProgressBar>(R.id.notify_overall_bar).progress)
            val big=context.transcodeNotificationView(job,0,NotificationTiming(30000,120000),true).apply(context,parent)
            assertEquals(36,big.findViewById<android.widget.ProgressBar>(R.id.notify_chapter_bar).progress)
            assertEquals(10,big.findViewById<android.widget.ProgressBar>(R.id.notify_overall_bar).progress)
            assertEquals(android.view.View.GONE,big.findViewById<android.view.View>(R.id.notify_pending).visibility)
            assertEquals(1,context.downloadNotification(listOf(job),0).actions.size)
            assertNull(context.downloadNotification(listOf(job.copy(mergeAudio=true)),0).actions)
        }
        val dir=work()
        try {
            val first=fixture(dir,"first.m4a")
            val second=fixture(dir,"second.m4a")
            val original=hash(first)
            val originalSecond=hash(second)
            val cbr=File(dir,"cbr.mp3")
            val vbr=File(dir,"vbr.mp3")
            val progress=mutableListOf<Long>()
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(listOf(first),cbr,Mp3Encoding.CBR64,2L*1024*1024,{progress.add(it.unitsDone)},{})
                Mp3Transcoder.convert(listOf(first,second),vbr,Mp3Encoding.VBR4,2L*1024*1024,{},{})
            }
            val longer=fixture(dir,"longer.m4a")
            val longMp3=File(dir,"longer.mp3")
            val detailed=mutableListOf<Mp3Progress>()
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(listOf(longer),longMp3,Mp3Encoding.VBR4,8L*1024*1024,{detailed.add(it)},{})
            }
            assertEquals(0,detailed.first().chapterIndex)
            assertEquals(1000L,detailed.last().unitsDone)
            assertTrue(detailed.any { (it.permille ?: 0) in 1..999 && it.decodedMs > 0 })
            assertTrue(detailed.zipWithNext().all { (a,b)->b.unitsDone>=a.unitsDone && b.decodedMs>=a.decodedMs })
            media(longMp3,44100,2,89000L..92000L)
            val fragmented=fixture(dir,"fragmented.m4a")
            val fragmentedMp3=File(dir,"fragmented.mp3")
            val fragmentedProgress=mutableListOf<Mp3Progress>()
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(listOf(fragmented),fragmentedMp3,Mp3Encoding.VBR4,
                    8L*1024*1024,{fragmentedProgress.add(it)},{})
            }
            media(fragmentedMp3,44100,2,19000L..21000L)
            assertEquals(1000L,fragmentedProgress.last().unitsDone)
            assertTrue(fragmentedProgress.any { (it.permille ?: 0) in 1..900 && it.decodedMs > 0 })
            assertTrue(fragmentedProgress.zipWithNext().all { (a,b)->b.unitsDone>=a.unitsDone })
            assertEquals(0L,progress.first())
            assertEquals(1000L,progress.last())
            assertTrue(progress.zipWithNext().all { (a,b)->b>=a })
            media(cbr,44100,2,1800L..2300L)
            // Real finalized MP3 checkpoint can be restored by a new cache instance.
            val cacheRoot=File(dir,"checkpoints")
            val jobId=UUID.randomUUID().toString()
            val cache=AudioChapterCache(cacheRoot)
            val owner=cache.prepare(jobId,"b".repeat(64),1)
            val key="a".repeat(64)
            val input=cache.temporary(jobId).also { first.copyTo(it,overwrite=true) }
            val cachedSource=cache.commit(jobId,"01.m4a",key,input) {}
            val identity=cache.transcodeIdentity(jobId,owner,AudioSaveMode.MP3_CHAPTERS,Mp3Encoding.CBR64,1,0,
                listOf(cachedSource),listOf(key)) {}
            val working=cache.transcodeTemporary(jobId,"01.mp3")
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(listOf(cachedSource),working,Mp3Encoding.CBR64,2L*1024*1024,{},{})
            }
            media(working,44100,2,1800L..2300L)
            val checkpoint=cache.commitTranscoded(jobId,"01.mp3",identity,working,2L*1024*1024) {}
            val checkpointHash=hash(checkpoint)
            val reopened=AudioChapterCache(cacheRoot)
            // Reopening the same job must use the exact same opaque owner key.
            assertEquals(owner,reopened.prepare(jobId,owner,1))
            assertTrue("Committed checkpoint must survive same-owner prepare",checkpoint.isFile)
            assertArrayEquals(checkpointHash,hash(requireNotNull(reopened.loadTranscoded(jobId,"01.mp3",identity,2L*1024*1024) {})))
            // A different owner must invalidate the old checkpoint.
            reopened.prepare(jobId,"c".repeat(64),1)
            assertFalse("Previous owner's checkpoint must not survive",checkpoint.exists())
            assertNull(reopened.loadTranscoded(jobId,"01.mp3",identity,2L*1024*1024) {})
            reopened.clear(jobId)
            media(vbr,44100,2,3800L..4500L)
            assertTrue("CBR Info header",String(cbr.readBytes().take(4096).toByteArray(),Charsets.ISO_8859_1).contains("Info"))
            assertTrue("VBR Xing header",String(vbr.readBytes().take(4096).toByteArray(),Charsets.ISO_8859_1).contains("Xing"))
            val cover=fixture(dir,"cover.jpg").readBytes()
            val tagged=File(dir,"tagged.mp3")
            val fields=AudioTags.Fields("Тест BookFetch","Тест BookFetch","Тестовый автор","",
                "","","","", "synthetic",1,1,cover)
            assertTrue(AudioTags.write(vbr,tagged,fields){})
            media(tagged,44100,2,3800L..4500L)
            val reader=MediaMetadataRetriever()
            try {
                reader.setDataSource(tagged.absolutePath)
                assertEquals(fields.title,reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE))
                assertEquals(fields.artist,reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST))
                assertEquals(fields.album,reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM))
                val picture=requireNotNull(reader.embeddedPicture)
                val decoded=requireNotNull(BitmapFactory.decodeByteArray(picture,0,picture.size))
                assertEquals(64,decoded.width)
                assertEquals(64,decoded.height)
                decoded.recycle()
            } finally { reader.release() }
            // Exercise the real Android MP3 decoder on the new encoded stream.
            val decodedAgain=File(dir,"decoded-again.mp3")
            withContext(Dispatchers.IO) {
                Mp3Transcoder.convert(listOf(vbr),decodedAgain,Mp3Encoding.CBR96,2L*1024*1024,{},{})
            }
            media(decodedAgain,44100,2,3800L..4700L)
            assertArrayEquals(original,hash(first))
            assertArrayEquals(originalSecond,hash(second))
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun conversionFailureNeverPublishesPartialFile() = runBlocking {
        assertTrue(BuildConfig.MP3_NATIVE)
        val dir=work()
        try {
            val first=fixture(dir,"first.m4a")
            val mismatch=fixture(dir,"mismatch.m4a")
            val original=hash(first)
            val limited=File(dir,"limited.mp3")
            val wrong=File(dir,"mismatch.mp3")
            val canceled=File(dir,"canceled.mp3")
            withContext(Dispatchers.IO) {
                try {
                    Mp3Transcoder.convert(listOf(first),limited,Mp3Encoding.CBR64,128,{},{})
                    fail("Output limit must be enforced")
                } catch(e:EpubFailure) { assertEquals("audio_transcode_limit",e.code) }
                try {
                    Mp3Transcoder.convert(listOf(first,mismatch),wrong,Mp3Encoding.CBR64,2L*1024*1024,{},{})
                    fail("Incompatible PCM must fail")
                } catch(e:EpubFailure) { assertEquals("audio_transcode",e.code) }
                var checks=0
                try {
                    Mp3Transcoder.convert(listOf(first),canceled,Mp3Encoding.CBR64,2L*1024*1024,{},
                        { if(++checks>20) throw CancellationException("Test cancellation") })
                    fail("Cancellation must propagate")
                } catch(_:CancellationException) { }
            }
            assertFalse(limited.exists())
            assertFalse(wrong.exists())
            assertFalse(canceled.exists())
            assertArrayEquals(original,hash(first))
        } finally { dir.deleteRecursively() }
        Unit
    }

    @Test fun profilesPersistAndDefaultResetsOnDelete() = runBlocking {
        val repository=SettingsRepository(context)
        val previous=repository.settings.first().defaultAudioProfile
        val id=UUID.randomUUID().toString()
        val p=AudioProfile(id,"CI profile "+id,AudioSelection(AudioSaveMode.MP3_BOOK,Mp3Encoding.VBR4))
        try {
            repository.upsertAudioProfile(p)
            repository.setDefaultAudioProfile(id)
            val reopened=SettingsRepository(context).settings.first()
            assertEquals(id,reopened.defaultAudioProfile)
            assertEquals(p,reopened.audioProfiles.single { it.id==id })
            val edited=p.copy(selection=p.selection.copy(encoding=Mp3Encoding.CBR128))
            repository.upsertAudioProfile(edited)
            val after=repository.settings.first()
            assertEquals(edited,after.audioProfiles.single { it.id==id })
            assertEquals(Mp3Encoding.VBR4,p.selection.encoding)
            repository.deleteAudioProfile(id)
            val removed=repository.settings.first()
            assertEquals(AudioProfiles.DEFAULT,removed.defaultAudioProfile)
            assertFalse(removed.audioProfiles.any { it.id==id })
        } finally {
            repository.deleteAudioProfile(id)
            if(AudioProfiles.find(previous,repository.settings.first().audioProfiles)!=null)
                repository.setDefaultAudioProfile(previous)
        }
        Unit
    }

    @Test fun actualRoomVersion8DatabaseMigratesWithoutLosingJobs() = runBlocking {
        withContext(Dispatchers.IO) {
            val name="migration-"+UUID.randomUUID()+".db"
            val path=context.getDatabasePath(name)
            path.parentFile?.mkdirs()
            try {
                SQLiteDatabase.openOrCreateDatabase(path,null).use { db ->
                    db.execSQL("CREATE TABLE catalogs (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, endpoint TEXT NOT NULL, providerType TEXT NOT NULL, enabled INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE download_jobs (id TEXT NOT NULL PRIMARY KEY, providerId TEXT NOT NULL, bookId TEXT NOT NULL, title TEXT NOT NULL, state TEXT NOT NULL, bytesDownloaded INTEGER NOT NULL, totalBytes INTEGER, createdAt INTEGER NOT NULL, stage TEXT, errorCode TEXT, outputUri TEXT, exportAuthorized INTEGER NOT NULL DEFAULT 0, coverUrl TEXT, chaptersDone INTEGER, chaptersTotal INTEGER, chapterBytes INTEGER, chapterTotalBytes INTEGER, currentChapter INTEGER, audioQuality TEXT, mergeAudio INTEGER NOT NULL DEFAULT 0, audioContainer TEXT)")
                    db.execSQL("INSERT INTO download_jobs(id,providerId,bookId,title,state,bytesDownloaded,createdAt,exportAuthorized,audioQuality,mergeAudio,audioContainer) VALUES ('old','yandex','AudioBook:old','Legacy','COMPLETED',1234,1,1,'min',1,'m4b')")
                    db.execSQL("INSERT INTO download_jobs(id,providerId,bookId,title,state,bytesDownloaded,createdAt) VALUES ('old-text','yandex','TextBook:old','Text','PAUSED',0,2),('old-serial','yandex','TextSerial:old','Serial','FAILED',0,3),('old-comic','yandex','ComicBook:old','Comic','COMPLETED',0,4),('foreign','test','AudioBook:old','Foreign','PAUSED',0,5)")
                    db.version=8
                }
                fun open()=Room.databaseBuilder(context,BookFetchDatabase::class.java,name)
                    .addMigrations(BookFetchDatabase.MIGRATION_8_9,BookFetchDatabase.MIGRATION_9_10,BookFetchDatabase.MIGRATION_10_11,BookFetchDatabase.MIGRATION_11_12,BookFetchDatabase.MIGRATION_12_13,BookFetchDatabase.MIGRATION_13_14,BookFetchDatabase.MIGRATION_14_15, BookFetchDatabase.MIGRATION_15_16).build()
                val migrated=open()
                try {
                    val old=requireNotNull(migrated.downloads().find("old"))
                    assertEquals("AudioBook",old.bookKind)
                    assertEquals("TextBook",migrated.downloads().find("old-text")?.bookKind)
                    assertEquals("TextSerial",migrated.downloads().find("old-serial")?.bookKind)
                    assertEquals("ComicBook",migrated.downloads().find("old-comic")?.bookKind)
                    assertEquals("unknown",migrated.downloads().find("foreign")?.bookKind)
                    assertEquals("AudioBook:old",old.bookId)
                    assertEquals(1234L,old.bytesDownloaded)
                    assertEquals(AudioSaveMode.M4B,AudioSaveMode.fromStored(old.mergeAudio,old.audioContainer))
                    assertNull(old.audioSnapshot)
                    assertEquals(AudioSelection(AudioSaveMode.M4B), old.toProviderDownloadRequest().audioOutput)
                    assertNull(old.audioEncoding)
                    assertNull(old.transcodeChapterPermille)
                    assertNull(old.transcodeStartedAtMs)
                    assertNull(old.transcodeAudioMs)
                    assertNull(old.transcodeReusedChapters)
                    assertNull(old.comicFormat)
                    migrated.downloads().upsert(old.copy(id="comic",bookId="ComicBook:new",bookKind="ComicBook",audioContainer=null,audioQuality=null,mergeAudio=false,comicFormat="pdf"))
                    migrated.downloads().upsert(old.copy(id="new",bookId="AudioBook:new",bookKind="AudioBook",audioContainer="mp3",audioEncoding="vbr4",audioSnapshot=AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4).toJson().toString(),transcodeChapterPermille=360,transcodeStartedAtMs=1000,transcodeAudioMs=2000,transcodeReusedChapters=1))
                } finally { migrated.close() }
                val reopened=open()
                try {
                    val new=requireNotNull(reopened.downloads().find("new"))
                    assertEquals(AudioSaveMode.MP3_BOOK,AudioSaveMode.fromStored(new.mergeAudio,new.audioContainer))
                    assertEquals(Mp3Encoding.VBR4,Mp3Encoding.fromStored(new.audioEncoding))
                    assertNotNull(new.audioSnapshot)
                    assertEquals(AudioSelection(AudioSaveMode.MP3_BOOK, Mp3Encoding.VBR4), new.toProviderDownloadRequest().audioOutput)
                    assertEquals(360,new.transcodeChapterPermille)
                    assertEquals(1000L,new.transcodeStartedAtMs)
                    assertEquals(2000L,new.transcodeAudioMs)
                    assertEquals(1,new.transcodeReusedChapters)
                    assertNotNull(reopened.downloads().find("old"))
                    assertEquals("pdf",reopened.downloads().find("comic")?.comicFormat)
                    assertEquals("ComicBook",reopened.downloads().find("comic")?.bookKind)
                    assertEquals("AudioBook",new.bookKind)
                } finally { reopened.close() }
            } finally { context.deleteDatabase(name) }
        }
        Unit
    }

    @Test fun exactUpstreamNoticesArePresentInNativeApk() {
        assertTrue(BuildConfig.MP3_NATIVE)
        for(name in listOf("COPYING","LICENSE","SOURCE.txt")) {
            val contents=context.assets.open("licenses/lame/"+name).bufferedReader().use { it.readText() }
            assertTrue(name,contents.isNotBlank())
            if(name=="SOURCE.txt") assertTrue(contents.contains("ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e"))
        }
    }
}
