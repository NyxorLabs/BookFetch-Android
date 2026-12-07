package ru.nyxor.bookfetch

import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AudioMetadataTest {
    @Test fun normalizedMetadataDoesNotDependOnYandex() {
        val tags=AudioMetadata.tags(AudioBookTags(title="Other book",authors="Other author",
            narrator="Narrator",series="Series",seriesIndex="3",date="2020",
            description="Description",source="https://catalog.example/books/opaque-42"))
        assertEquals(8,tags.length())
        assertEquals("Other book",tags.getString("book_title"))
        assertEquals("Other author",tags.getString("authors"))
        assertEquals("Narrator",tags.getString("narrator"))
        assertEquals("3",tags.getString("series_index"))
        assertEquals("https://catalog.example/books/opaque-42",tags.getString("source"))
        assertFalse(tags.toString().contains("yandex"))
    }

    @Test fun serverContractUsesOnlySourceFields() {
        val root = JSONObject("""{"narrators_objects":[{"name":"Чтец"}],"audiobook":{"title":"Книга","authors":"Автор","series_list":[{"title":"Цикл","position":2}],"publication_date":"2025","annotation":"Описание","access_token":"secret","url":"https://example.org/signed"}}""")
        val tags = AudioMetadata.tags(YandexBookMetadata.audio(root,"book-id"))
        assertEquals(8,tags.length())
        assertEquals("Книга",tags.getString("book_title"))
        assertEquals("Автор",tags.getString("authors"))
        assertEquals("Чтец",tags.getString("narrator"))
        assertEquals("Цикл",tags.getString("series"))
        assertEquals("2",tags.getString("series_index"))
        assertEquals("2025",tags.getString("date"))
        assertEquals("Описание",tags.getString("description"))
        assertEquals("https://books.yandex.ru/audiobooks/book-id",tags.getString("source"))
        assertFalse(tags.toString().contains("secret"))
        assertFalse(tags.toString().contains("signed"))
    }

    @Test fun titleUsesSourceAliasesBeforeSearchCardFallback() {
        assertEquals("Source name",AudioMetadata.tags(YandexBookMetadata.audio(JSONObject("""{"audiobook":{"name":"Source name"}}"""),"id","Search title")).getString("book_title"))
        assertEquals("Outer title",AudioMetadata.tags(YandexBookMetadata.audio(JSONObject("""{"title":"Outer title","audiobook":{}}"""),"id","Search title")).getString("book_title"))
        assertEquals("Search title",AudioMetadata.tags(YandexBookMetadata.audio(JSONObject("""{"audiobook":{}}"""),"id","Search title")).getString("book_title"))
        assertEquals("Source title",AudioMetadata.tags(YandexBookMetadata.audio(JSONObject("""{"audiobook":{"title":"Source title","name":"Other"}}"""),"id","Search title")).getString("book_title"))
    }

    @Test fun absentAndAmbiguousValuesRemainEmpty() {
        val tags = AudioMetadata.tags(YandexBookMetadata.audio(JSONObject("""{"audiobook":{"title":"Книга","series_list":[{"title":"A"},{"title":"B"}]}}"""),"id"))
        for (key in listOf("authors","narrator","series","series_index","date","description"))
            assertEquals("",tags.getString(key))
    }

    @Test fun writesUtf8AndPreservesBothSidecarsAtChapterLimit() {
        val dir = Files.createTempDirectory("audio-tags-test").toFile()
        try {
            val file = AudioMetadata.write(YandexBookMetadata.audio(JSONObject("""{"title":"Книга"}"""),"id"),java.io.File(dir,"metadata.json"))
            assertEquals("Книга",JSONObject(file.readText(Charsets.UTF_8)).getString("book_title"))
            val files = (1..500).map { AudioOutputFile("content://media/external/downloads/$it",1L) } +
                AudioOutputFile("content://media/external/downloads/501",1024L) +
                AudioOutputFile("content://media/external/downloads/502",file.length())
            assertEquals(files,AudioOutput.decode(AudioOutput.encode(files),1524L+file.length()))
        } finally { dir.deleteRecursively() }
    }
}
