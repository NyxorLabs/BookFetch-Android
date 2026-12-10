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

    @Test fun observedRatingAndWrittenYearAreNotGuessed() {
        val book=FoundationLibraryProtocol.normalize(JSONObject("""{"data":[{"id":11,"title":"Fixture",
            "art_type":0,"date_written_at":"2007-01-01",
            "rating":{"rated_avg":4.45,"rated_total_count":11},
            "persons":[{"id":7,"role":"author","full_name":"Author"},
              {"id":8,"role":"reader","full_name":"Reader"}]}]}""")).books.single()
        assertEquals(4.45,book.metadata.ratingAverage!!,0.001)
        assertEquals(11,book.metadata.ratingCount)
        assertEquals(2007,book.metadata.writtenYear)
        assertEquals(listOf("person:7","person:8"),book.linkedPeople().map { it.id })
        assertEquals(listOf("Author","Reader"),book.linkedPeople().map { it.title })
        val invalid=FoundationLibraryProtocol.metadata(JSONObject("""{"date_written_at":"2007-02-31",
            "rating":{"rated_avg":8,"rated_total_count":0}}"""))
        assertNull(invalid.ratingAverage)
        assertNull(invalid.writtenYear)
        assertNull(FoundationLibraryProtocol.metadata(JSONObject("""{"rating":{"rated_avg":"4.5",
            "rated_total_count":10}}""")).ratingAverage)
    }

    @Test fun malformedMetadataIsOmitted() {
        assertEquals(BookMetadata(),FoundationLibraryProtocol.metadata(JSONObject("""{
            "subtitle":42,"language_code":"https://bad","publication_date":"2022-02-31","min_age":999}""")))
        assertEquals(BookMetadata(),FoundationLibraryProtocol.metadata(JSONObject()))
    }
}
