package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DownloadPresentationTest {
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
        assertEquals(url,DownloadPresentation.cover("yandex",url))
        assertEquals(url,DownloadPresentation.sourceCover(JSONObject().put("audiobook",
            JSONObject().put("cover",JSONObject().put("large",url)))))
        assertNull(DownloadPresentation.cover("other",url))
        assertNull(DownloadPresentation.cover("yandex","https://example.org/cover.jpg"))
        assertNull(DownloadPresentation.cover("yandex",url+"?token=secret"))
    }
}
