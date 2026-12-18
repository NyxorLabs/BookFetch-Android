package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class AudioExportNamingTest {
    @Test fun namesKeepOrderAndResolveCollisionsWithoutChangingExtensions() {
        val snapshot=ExportJobSnapshot(null,ExportRule(custom=true,folders="{author}/{series}/{title}",
            name="{title}",chapterName="{chapter_title}"),
            mapOf("author" to "Автор","title" to "Книга"))
        val plan=AudioExportNaming.plan(snapshot,listOf("mp3","mp3","m4a"),false,listOf("Глава","глава",null))
        assertEquals(listOf("Автор","Книга"),plan.folders)
        assertEquals(listOf("Глава.mp3","глава (1).mp3","03.m4a"),plan.names)
        assertEquals(listOf("Книга.m4b"),AudioExportNaming.plan(snapshot,listOf("m4b"),true).names)
    }

    @Test fun emptyPathUsesBookDirectoryAndUnknownTitlesUseNumber() {
        val snapshot=ExportJobSnapshot(null,ExportRule(custom=true),mapOf("title" to "Книга"))
        val plan=AudioExportNaming.plan(snapshot,listOf("mp3","m4a"),false)
        assertEquals(listOf("Книга"),plan.folders)
        assertEquals(listOf("01.mp3","02.m4a"),plan.names)
        assertTrue(AudioExportNaming.isPublishedName("Название (1).m4b"))
        assertFalse(AudioExportNaming.isPublishedName("../01.mp3"))
        assertFalse(AudioExportNaming.isPublishedName("metadata.json"))
        assertFalse(AudioOutput.isAudioName("Название (1).m4b"))
    }
}
