package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class ProviderDownloadRequestTest {
    @Test fun selectedEbookFormatSurvivesTransferAndQueueReset() {
        for (format in ru.nyxor.bookfetch.provider.EbookFormat.entries) {
            val row=DownloadJobEntity("job","fixture","opaque","Title",createdAt=1,
                state="PAUSED",exportAuthorized=true,bookKind=BookKind.TEXT,ebookFormat=format.id)
            assertEquals(format.id,row.toProviderDownloadRequest().ebookFormat)
            assertEquals(format.id,QueueStates.reset(row).toProviderDownloadRequest().ebookFormat)
        }
        val legacy=DownloadJobEntity("old","yandex","TextBook:1","Title",createdAt=1)
        assertNull(legacy.toProviderDownloadRequest().ebookFormat)
    }

    @Test fun m4aChaptersRequireAnExplicitSnapshotAndOneSupportedSource() {
        val target = AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 96000)
        fun row(rate: Int?) = DownloadJobEntity("job","litres","10","Book",createdAt=1,
            bookKind=BookKind.AUDIO, audioQuality="mobile_version_mp4", mergeAudio=true,
            audioContainer="mp3", audioEncoding="vbr4",
            audioSnapshot=AudioSelection(target.copy(aacBitrateBps=rate)).toJson().toString())
        val queued = row(96000)
        val request = QueueStates.reset(queued).toProviderDownloadRequest()
        assertFalse(request.mergeAudio)
        assertEquals("m4a", request.audioContainer)
        assertNull(request.audioEncoding)
        assertEquals(AudioSelection(target), request.audioOutput)
        assertNotEquals(DownloadVariant.of(queued), DownloadVariant.of(row(64000)))
        for (invalid in listOf(row(null), queued.copy(audioQuality="zip_with_mp3"),
            queued.copy(audioQuality="standard_quality_mp3"), queued.copy(providerId="yandex"))) {
            assertThrows(EpubFailure::class.java) { invalid.toProviderDownloadRequest() }
        }
    }

    @Test fun id3IsAnExplicitJobChoiceDistinctFromAnExistingMp3Chapter() {
        val existing = AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR96)
        val split = existing.copy(splitId3 = true)
        val row = DownloadJobEntity("job","litres","10","Book",createdAt=1, bookKind=BookKind.AUDIO,
            audioQuality="standard_quality_mp3", audioContainer="mp3", audioEncoding="cbr96",
            audioSnapshot=split.toJson().toString())
        val old = row.copy(audioSnapshot=null)
        assertEquals(existing, old.audioOutput())
        assertEquals(DownloadVariant.of(old), DownloadVariant.of(row.copy(audioSnapshot=existing.toJson().toString())))
        assertNotEquals(DownloadVariant.of(old), DownloadVariant.of(row))
        for (variant in listOf("standard_quality_mp3","standard_quality_mp3_64kbps")) {
            val request = QueueStates.reset(row.copy(audioQuality=variant, audioEncoding="cbr64")).toProviderDownloadRequest()
            assertEquals(split, request.audioOutput)
            assertEquals("cbr96", request.audioEncoding)
        }
        for (bad in listOf(row.copy(providerId="yandex"),row.copy(audioQuality="mobile_version_mp4"),
            row.copy(audioQuality="zip_with_mp3"),row.copy(audioQuality=null))) {
            assertThrows(EpubFailure::class.java) { bad.toProviderDownloadRequest() }
        }
        assertThrows(IllegalArgumentException::class.java) { AudioSelection().copy(splitId3=true) }
        assertThrows(IllegalArgumentException::class.java) { AudioSelection.fromJson(split.toJson().put("version",1)) }
        assertThrows(IllegalArgumentException::class.java) { AudioSelection.fromJson(split.toJson().put("chapterSource","unknown")) }
        assertThrows(IllegalArgumentException::class.java) {
            AudioProfiles.upsert(emptyList(), AudioProfile("split","Split",split))
        }
    }

    @Test fun id3SnapshotsRetainSourceCodecAndBitrateOnRetry() {
        val old = """{"version":2,"chapterSource":"ID3","codec":"MP3","container":"MP3","layout":"CHAPTERS","mp3Encoding":"cbr64"}"""
        val row = DownloadJobEntity("job","litres","10","Book",createdAt=1, bookKind=BookKind.AUDIO,
            audioQuality="standard_quality_mp3", audioContainer="mp3", audioEncoding="cbr64", audioSnapshot=old)
        assertEquals(AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.CBR64).copy(splitId3=true),
            row.toProviderDownloadRequest().audioOutput)
        val profile = AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 96000))
        val split = profile.copy(splitId3=true)
        val json = split.copy(encoding=Mp3Encoding.CBR64).forJob().toJson()
        assertEquals("ID3", json.getString("chapterSource"))
        assertEquals(96000, json.getInt("aacBitrateBps"))
        assertFalse(json.has("mp3Encoding"))
        val queued = row.copy(audioSnapshot=json.toString())
        assertNotEquals(DownloadVariant.of(row), DownloadVariant.of(queued))
        for (variant in listOf("standard_quality_mp3","standard_quality_mp3_64kbps")) {
            val request = QueueStates.reset(queued.copy(audioQuality=variant)).toProviderDownloadRequest()
            assertEquals(split, request.audioOutput)
            assertFalse(request.mergeAudio)
            assertEquals("m4a", request.audioContainer)
            assertNull(request.audioEncoding)
        }
        for (invalid in listOf(queued.copy(audioQuality="mobile_version_mp4"), queued.copy(audioQuality="zip_with_mp3"),
            queued.copy(providerId="yandex"), queued.copy(audioSnapshot=profile.toJson().toString()),
            queued.copy(audioSnapshot=split.toJson().put("aacBitrateBps",1).toString()))) {
            assertThrows(EpubFailure::class.java) { invalid.toProviderDownloadRequest() }
        }
        assertThrows(IllegalArgumentException::class.java) { AudioSelection.fromJson(split.toJson().put("layout","BOOK")) }
        assertThrows(IllegalArgumentException::class.java) {
            AudioSelection.fromJson(split.toJson().apply { remove("aacBitrateBps") })
        }
    }

    @Test fun neroSnapshotsAreDistinctFromOrdinaryFilesAndKeepQualityAcrossRetry() {
        val ordinary = AudioSelection(AudioSaveMode.MP3_CHAPTERS, Mp3Encoding.VBR6)
        val old = DownloadJobEntity("job","yandex","AudioBook:abc","Title",createdAt=1,
            audioQuality="min", audioContainer="mp3", audioEncoding="vbr6")
        assertEquals(DownloadVariant.of(old), DownloadVariant.of(old.copy(audioSnapshot=ordinary.toJson().toString())))
        val choices = Mp3Encoding.entries.map { ordinary.copy(encoding=it, splitNero=true) } +
            AudioProfiles.m4aChapterTargets.map { AudioSelection(it, splitNero=true) }
        val variants = choices.map { choice ->
            val json = choice.toJson()
            assertEquals("NERO", json.getString("chapterSource"))
            val row = old.copy(audioSnapshot=json.toString())
            val request = QueueStates.reset(row).toProviderDownloadRequest()
            assertEquals(choice, request.audioOutput)
            assertEquals("min", request.audioQuality)
            assertEquals(choice.encoding.stored.takeIf { choice.m4aChapterBitrate == null }, request.audioEncoding)
            assertNotEquals(DownloadVariant.of(old), DownloadVariant.of(row))
            assertNotEquals(DownloadVariant.of(row.copy(audioQuality="max")), DownloadVariant.of(row))
            assertThrows(EpubFailure::class.java) { row.copy(providerId="litres").toProviderDownloadRequest() }
            assertThrows(IllegalArgumentException::class.java) { AudioSelection.fromJson(json.put("version",1)) }
            DownloadVariant.of(row)
        }
        assertEquals(choices.size, variants.distinct().size)
        assertThrows(IllegalArgumentException::class.java) { ordinary.copy(splitId3=true,splitNero=true) }
        assertThrows(IllegalArgumentException::class.java) { AudioSelection().copy(splitNero=true) }
        assertThrows(IllegalArgumentException::class.java) {
            AudioProfiles.upsert(emptyList(), AudioProfile("nero","Nero",choices.first()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            AudioSelection(AudioProfiles.m4aChapterTargets.first().copy(aacBitrateBps=1), splitNero=true)
        }
    }

    @Test fun preservesAllTransferInputs() {
        val row = DownloadJobEntity("job","another","opaque","Title",createdAt=1,
            state="PAUSED", bytesDownloaded=123, exportAuthorized=true, coverUrl="https://example.org/cover",
            chaptersDone=2, chaptersTotal=5, audioQuality="min", mergeAudio=true,
            audioContainer="m4b", audioEncoding="vbr4", comicFormat="pdf", bookKind=BookKind.AUDIO)
        assertEquals(ProviderDownloadRequest("job","another","opaque","Title",BookKind.AUDIO,
            true,"https://example.org/cover",123,2,5,"min",true,"m4b","vbr4","pdf", audioOutput=AudioSelection(AudioSaveMode.M4B)),
            row.toProviderDownloadRequest())
    }
}
