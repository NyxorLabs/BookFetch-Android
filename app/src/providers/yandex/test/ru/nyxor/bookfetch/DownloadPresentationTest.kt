package ru.nyxor.bookfetch

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.ProviderRegistry
import ru.nyxor.bookfetch.provider.YandexCatalogProvider
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class DownloadPresentationTest {
    @Test fun pdfFormatAndPageProgressAreIndependentOfDownloadBytes() {
        val job=DownloadJobEntity("id","yandex","ComicBook:fixture","Fixture",createdAt=1,
            state=QueueStates.RUNNING,stage="comic_pdf",bytesDownloaded=100,totalBytes=100,
            chaptersDone=2,chaptersTotal=8,comicFormat="pdf")
        assertEquals(ComicFormat.PDF,ComicFormat.fromStored(job.comicFormat))
        assertEquals(ComicFormat.CBZ,ComicFormat.fromStored(null))
        assertEquals("pdf",QueueStates.reset(job).comicFormat)
        assertEquals(0.25f,requireNotNull(DownloadPresentation.activeFraction(job)),0.0001f)
        assertEquals(25,jobNotificationPercent(job))
        assertNull(DownloadPresentation.activeFraction(job.copy(stage="comic_pdf_verify")))
        assertFalse(QueueStates.canPause(job))
        assertTrue(QueueStates.canCancel(job))
        assertEquals(QueueStates.QUEUED,interruptedTransferState(job,true))
    }

    @Test fun chapterProgressDoesNotPretendToKnowBookBytes() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            chaptersDone=2,chaptersTotal=10,chapterBytes=50,chapterTotalBytes=100)
        assertEquals(0.25f,requireNotNull(DownloadPresentation.chapterFraction(row)),0.0001f)
        assertEquals(0.2f,requireNotNull(DownloadPresentation.chapterFraction(row.copy(chapterTotalBytes=null))),0.0001f)
        assertEquals(1f,requireNotNull(DownloadPresentation.chapterFraction(row.copy(chaptersDone=10))),0.0001f)
        assertNull(DownloadPresentation.chapterFraction(row.copy(chaptersTotal=null)))
        assertNull(row.totalBytes)
    }

    @Test fun mergeProgressIsIndependentOfCompletedDownload() {
        val row = DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_merge",chaptersDone=82,chaptersTotal=82,
            bytesDownloaded=400000000L,chapterBytes=34,chapterTotalBytes=82)
        assertNull(DownloadPresentation.chapterFraction(row))
        assertEquals(34f/82,requireNotNull(DownloadPresentation.mergeFraction(row)),0.0001f)
        assertEquals(0.5f,requireNotNull(DownloadPresentation.mergeFraction(row.copy(stage="audio_merge_verify",chapterBytes=500,chapterTotalBytes=1000))),0.0001f)
        assertNull(DownloadPresentation.mergeFraction(row.copy(stage="audio_merge_finalize",chapterBytes=0,chapterTotalBytes=null)))
        assertNull(DownloadPresentation.mergeFraction(row.copy(stage="download")))
    }

    @Test fun transcodeReportsChapterAndOverallSeparately() {
        val job=DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_transcode",chaptersDone=13,chaptersTotal=13,
            currentChapter=2,chapterBytes=1360,chapterTotalBytes=13000,
            transcodeChapterPermille=360,transcodeStartedAtMs=1000,transcodeAudioMs=2000)
        assertEquals(0.36f,requireNotNull(DownloadPresentation.transcodeChapterFraction(job)),0.0001f)
        assertEquals(1360f/13000,requireNotNull(DownloadPresentation.mergeFraction(job)),0.0001f)
        assertEquals(20000L,DownloadPresentation.transcodeElapsedMs(job,21000))
        assertTrue(requireNotNull(DownloadPresentation.transcodeEtaMs(job,20000))>0)
        assertNull(DownloadPresentation.transcodeEtaMs(job.copy(transcodeChapterPermille=null),20000))
        assertNull(DownloadPresentation.transcodeEtaMs(job,1000))
        assertNull(DownloadPresentation.transcodeEtaMs(job.copy(chapterBytes=1000,transcodeReusedChapters=1),20000))
        assertTrue(requireNotNull(DownloadPresentation.transcodeEtaMs(job.copy(transcodeReusedChapters=1),20000)) >
            requireNotNull(DownloadPresentation.transcodeEtaMs(job,20000)))
        assertNull(DownloadPresentation.transcodeChapterFraction(job.copy(stage="download")))
        assertNull(DownloadPresentation.transcodeElapsedMs(job,999))
        assertEquals("01:01:01",DownloadPresentation.processingTime(3661000))
        assertNull(mp3ChapterPermille(5000,0))
        assertEquals(500,mp3ChapterPermille(5000,10000))
        assertEquals(999,mp3ChapterPermille(11000,10000))
        assertEquals(1000L,Mp3Progress(1,null,123).unitsDone)
    }

    @Test fun etaUpdatesAtIntervalsSmoothsAndSurvivesChapterTransitions() {
        val job=DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_transcode",chaptersDone=13,chaptersTotal=13,
            currentChapter=1,chapterBytes=100,chapterTotalBytes=13000,
            transcodeChapterPermille=100,transcodeStartedAtMs=1000,transcodeReusedChapters=0)
        val estimator=TranscodeEtaEstimator()
        assertNull(estimator.update(job,2000))
        val first=requireNotNull(estimator.update(job,6000))
        assertTrue(first>0)
        assertEquals(DownloadPresentation.transcodeEtaMs(job,5000),first)
        assertTrue(first/1000 % 60 != 0L)
        assertEquals(first-1000L,estimator.update(job.copy(chapterBytes=400),7000))
        assertEquals(first-2000L,estimator.update(job.copy(chapterBytes=500),8000))
        assertEquals(first-4000L,estimator.update(job.copy(chapterBytes=800),10000))
        val faster=requireNotNull(estimator.update(job.copy(chapterBytes=900),11000))
        assertTrue(faster<=first)
        assertTrue(first-faster<=120_000)
        val boundary=job.copy(currentChapter=2,chapterBytes=1000,transcodeChapterPermille=null)
        assertEquals(faster-5000L,estimator.update(boundary,16000))
        val resumedChapter=boundary.copy(transcodeChapterPermille=10,chapterBytes=1010)
        assertEquals(faster-6000L,estimator.update(resumedChapter,17000))
        assertEquals(faster-7000L,estimator.update(resumedChapter,18000))
        assertNull(estimator.update(resumedChapter,37000))
        val resumed=job.copy(currentChapter=6,chapterBytes=5000,transcodeReusedChapters=5)
        val fresh=TranscodeEtaEstimator()
        assertNull(fresh.update(resumed,6000))
        assertTrue(requireNotNull(fresh.update(resumed.copy(chapterBytes=5100),11000))>0)
        assertEquals(0L,fresh.update(resumed.copy(chapterBytes=13000),12000))
        assertNull(TranscodeEtaEstimator().update(job.copy(transcodeReusedChapters=null),6000))
    }

    @Test fun countdownDoesNotShowFalseZeroBeforeConversionCompletes() {
        val job=DownloadJobEntity("id","yandex","AudioBook:book","Title",createdAt=1,
            state=QueueStates.RUNNING,stage="audio_transcode",chaptersDone=1,chaptersTotal=1,
            currentChapter=1,chapterBytes=900,chapterTotalBytes=1000,
            transcodeChapterPermille=900,transcodeStartedAtMs=1000,transcodeReusedChapters=0)
        val estimator=TranscodeEtaEstimator()
        assertEquals(1000L,estimator.update(job,6000))
        assertNull(estimator.update(job,7000))
        assertEquals(0L,estimator.update(job.copy(chapterBytes=1000,transcodeChapterPermille=1000),8000))
    }

    @Test fun packetTimelineUsesActualPacketsAndRejectsBrokenTimestamps() {
        val timeline=Mp3PacketTimeline()
        for (i in 0..399) assertTrue(timeline.add(200_000L+i*25_000L))
        assertEquals(10_000_000L,timeline.durationUs())
        assertEquals(500,mp3ChapterPermille(5_000_000L,requireNotNull(timeline.durationUs())))
        val single=Mp3PacketTimeline()
        assertTrue(single.add(0))
        assertNull(single.durationUs())
        assertFalse(single.add(0))
        assertNull(single.durationUs())
        val gap=Mp3PacketTimeline()
        assertTrue(gap.add(0))
        assertFalse(gap.add(2_000_000L))
        assertNull(gap.durationUs())
        val backwards=Mp3PacketTimeline()
        assertTrue(backwards.add(30_000L))
        assertFalse(backwards.add(20_000L))
        assertNull(backwards.durationUs())
    }

    @Test fun coverUsesOnlySourceAllowlist() {
        val url = "https://api.bookmate.yandex.net/assets/abc/cover.jpg"
        val registry = ProviderRegistry(listOf(YandexCatalogProvider(OkHttpClient())))
        assertEquals(url,registry.coverUrl("yandex",url))
        assertEquals(url,YandexCoverPolicy.sourceCover(JSONObject().put("audiobook",
            JSONObject().put("cover",JSONObject().put("large",url)))))
        assertNull(registry.coverUrl("other",url))
        assertNull(registry.coverUrl("yandex","https://example.org/cover.jpg"))
        assertNull(registry.coverUrl("yandex",url+"?token=secret"))
    }
}
