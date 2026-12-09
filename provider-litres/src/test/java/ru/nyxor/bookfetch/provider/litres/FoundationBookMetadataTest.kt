package ru.nyxor.bookfetch.provider.litres

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class FoundationBookMetadataTest {
    @Test fun catalogMetadataIsRetained() {
        val page=FoundationLibraryProtocol.normalize(JSONObject("""{"data":[{"id":11,"title":"Fixture","art_type":0,
            "subtitle":"Subtitle","language_code":"ru","publication_date":"2022-01-01","min_age":16,
            "series":[{"id":42,"name":"Series","art_order":2}]}]}"""))
        val book=page.books.single()
        assertEquals(BookMetadata("Subtitle","ru","2022-01-01",16),book.metadata)
        assertEquals(2,book.relatedSeries.single().position)
    }

    @Test fun malformedMetadataIsOmitted() {
        assertEquals(BookMetadata(),FoundationLibraryProtocol.metadata(JSONObject("""{
            "subtitle":42,"language_code":"https://bad","publication_date":"2022-02-31","min_age":999}""")))
        assertEquals(BookMetadata(),FoundationLibraryProtocol.metadata(JSONObject()))
    }
}
