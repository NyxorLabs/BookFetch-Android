package ru.nyxor.bookfetch.provider.litres

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.BookKind

class LitresAudioMetadataTest {
    @Test fun normalizesOnlyPublicBookMetadata() {
        val art = JSONObject().put("id",10).put("art_type",1).put("title","Book")
            .put("url","/audiobook/author/book-10/")
            .put("cover_url","/pub/c/cover/10.jpg")
            .put("persons",JSONArray()
                .put(JSONObject().put("role","author").put("full_name","Author"))
                .put(JSONObject().put("role","reader").put("full_name","Reader")))
            .put("sid","synthetic-secret")
        val book = requireNotNull(FoundationAudioExport.metadata(art,"10"))
        assertEquals(BookKind.AUDIO,book.kind)
        assertEquals(listOf("Author"),book.authors)
        assertEquals(listOf("Reader"),book.narrators)
        assertEquals("https://www.litres.ru/audiobook/author/book-10/",FoundationLibraryProtocol.source(book))
        assertEquals("https://cdn.litres.ru/pub/c/cover/10.jpg",book.coverUrl)
        assertFalse(book.toString().contains("synthetic-secret"))
        assertNull(FoundationAudioExport.metadata(art,"11"))
        assertNull(FoundationAudioExport.metadata(JSONObject(),"10"))
    }
}
