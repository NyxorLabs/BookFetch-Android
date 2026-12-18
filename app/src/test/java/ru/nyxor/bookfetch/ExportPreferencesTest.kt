package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class ExportPreferencesTest {
    @Test fun defaultsAndInheritanceKeepOldDestination() {
        val defaults=ExportPreferences()
        for(slot in ExportSlot.entries) {
            assertFalse(defaults.effective(slot).custom)
            assertEquals("content://old",defaults.rootFor(slot,"content://old"))
        }
        val rules=defaults.copy(separate=true,
            audio=ExportRule(custom=true,root="content://audio"),
            comic=ExportRule(root=""))
        assertEquals("content://audio",rules.rootFor(ExportSlot.AUDIO,"content://old"))
        assertNull(rules.rootFor(ExportSlot.COMIC,"content://old"))
        assertEquals("content://old",rules.rootFor(ExportSlot.BOOK,"content://old"))
        assertEquals("content://old",rules.copy(separate=false).rootFor(ExportSlot.AUDIO,"content://old"))
        assertFalse(rules.copy(separate=false).effective(ExportSlot.AUDIO).custom)
    }

    @Test fun validatesAllTemplates() {
        ExportRule().validate()
        for(rule in listOf(ExportRule(folders="../bad"),ExportRule(name="{unknown}"),
            ExportRule(chapterName="bad/name"))) {
            assertThrows(IllegalArgumentException::class.java) { rule.validate() }
        }
    }
}
