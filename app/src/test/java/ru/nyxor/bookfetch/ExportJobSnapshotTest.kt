package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class ExportJobSnapshotTest {
    @Test fun captureFreezesRootRulesAndSourceMetadata() {
        val book=BookReference("fixture","id","Название",authors=listOf("Автор"),
            kind=BookKind.TEXT,publisher="Publisher",relatedSeries=listOf(SeriesReference("series","Series",3)),
            metadata=BookMetadata(publicationDate="2024-06-01"))
        val prefs=ExportPreferences(separate=true,book=ExportRule(custom=true,
            folders="{author}/{series}",root="content://fixture/tree/books"))
        val snapshot=ExportJobSnapshot.capture(prefs,"content://fixture/tree/common",book)
        assertEquals(snapshot,ExportJobSnapshot.decode(snapshot.encode()))
        assertEquals("content://fixture/tree/books",snapshot.root)
        assertEquals("3",snapshot.metadata["series_index"])
        assertEquals("2024",snapshot.metadata["year"])
        assertFalse(snapshot.metadata.containsKey("narrator"))
        val row=DownloadJobEntity("job","fixture","id","Название",createdAt=1,
            exportSnapshot=snapshot.encode())
        assertEquals(row.exportSnapshot,QueueStates.reset(row).exportSnapshot)
        assertEquals(snapshot,ExportJobSnapshot.decode(requireNotNull(row.copy(state="PAUSED").exportSnapshot)))
        assertNull(ExportJobSnapshot.capture(prefs.copy(book=ExportRule(root="")),
            "content://fixture/tree/common",book).root)
    }

    @Test fun ambiguousSeriesIsNotInventedAndCommonRootIsInherited() {
        val book=BookReference("fixture","id","Title",kind=BookKind.SERIAL,
            relatedSeries=listOf(SeriesReference("1","One",1),SeriesReference("2","Two",2)))
        val snapshot=ExportJobSnapshot.capture(ExportPreferences(),"content://fixture/tree/common",book)
        assertEquals("content://fixture/tree/common",snapshot.root)
        assertFalse(snapshot.rule.custom)
        assertFalse(snapshot.metadata.containsKey("series"))
        assertFalse(snapshot.metadata.containsKey("series_index"))
        assertEquals(snapshot,ExportJobSnapshot.decode(snapshot.encode()))
    }

    @Test fun explicitDownloadsIsDifferentFromLegacyAndInvalidSnapshotFails() {
        val book=BookReference("fixture","id","Title",kind=BookKind.AUDIO)
        val snapshot=ExportJobSnapshot.capture(ExportPreferences(),null,book)
        assertNull(ExportJobSnapshot.decode(snapshot.encode()).root)
        assertNull(DownloadJobEntity("old","fixture","id","Title",createdAt=1).exportSnapshot)
        assertThrows(IllegalArgumentException::class.java) {
            ExportJobSnapshot.decode(snapshot.encode().replace("\"version\":1","\"version\":2"))
        }
    }
}
