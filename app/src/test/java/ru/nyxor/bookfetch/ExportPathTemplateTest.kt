package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class ExportPathTemplateTest {
    private val values = mapOf("author" to "Сергей Лукьяненко", "title" to "Ночной Дозор")
    @Test fun missingSeriesAndUnicode() {
        val result = ExportPathTemplate.resolve("{author}/{series}","{title}",values,"EPUB","Book")
        assertEquals(listOf("Сергей Лукьяненко"),result.folders)
        assertEquals("Ночной Дозор.epub",result.fileName)
    }
    @Test fun rejectsUnsafeTemplates() {
        for (path in listOf("../x","/absolute","a//b","C:/x","a/..","a/CON","{unknown}","{title")) {
            assertThrows(IllegalArgumentException::class.java) {
                ExportPathTemplate.resolve(path,"{title}",values,"epub","Book")
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExportPathTemplate.resolve("","{title}",values,"../x","Book")
        }
    }
    @Test fun metadataCannotCreateDirectories() {
        val result = ExportPathTemplate.resolve("{author}","{title}",mapOf("author" to "a/b","title" to "x\\y"),"fb2.zip","Book")
        assertEquals(listOf("a_b"),result.folders)
        assertEquals("x_y.fb2.zip",result.fileName)
    }
    @Test fun missingNameUsesFallbackAndLongUnicodeIsBounded() {
        assertEquals("Book.epub",ExportPathTemplate.resolve("","{series}",values,"epub","Book").fileName)
        val name = ExportPathTemplate.resolve("","{title}",mapOf("title" to "😀".repeat(200)),"m4b","Book").fileName
        assertTrue(name.toByteArray(Charsets.UTF_8).size <= 184)
        assertFalse(name.contains('\uFFFD'))
    }
}
