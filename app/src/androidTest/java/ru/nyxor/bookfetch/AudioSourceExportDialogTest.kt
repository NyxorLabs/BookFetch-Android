package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class AudioSourceExportDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun chapteredM4bRequiresExplicitChoiceAndResetsWhenSourceChanges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val book = "mobile_version_mp4"
        val multi = "standard_quality_mp3"
        val single = "standard_quality_mp3_64kbps"
        val provider = object : BookProvider {
            override val id = "litres"
            override val supportsAudioSourceVariants = true
            override fun acceptsAudioSourceVariant(id: String) = id in setOf(multi, single, book)
            override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
            override suspend fun acquisitions(bookId: String): List<Acquisition> = error("Unexpected acquisition")
            override suspend fun audioSourceVariants(bookId: String) =
                listOf(AudioSourceVariant(multi, 3, 30000), AudioSourceVariant(single, 1, 15000), AudioSourceVariant(book, 1, 50000))
        }
        val selection = AtomicReference<Pair<String, AudioSelection>>()
        compose.setContent {
            MaterialTheme {
                AudioSourceExportDialog(provider, BookReference(provider.id, "10", "Fixture", kind = BookKind.AUDIO),
                    AppSettings(), AudioProfileChoice(AudioProfiles.DEFAULT, AudioSelection()), onClose = {},
                    onConfirm = { variant, output -> selection.set(variant to output) })
            }
        }
        val confirm = compose.onNodeWithTag("audio-source-confirm")
        compose.waitUntil(10_000) {
            compose.onAllNodesWithTag("audio-source-confirm").fetchSemanticsNodes()
                .any { !it.config.contains(SemanticsProperties.Disabled) }
        }
        val m4b128 = compose.onNodeWithTag("audio-aac-m4b-128")
        m4b128.assertIsNotSelected()
        confirm.performClick()
        assertEquals(multi to AudioSelection(), selection.get())
        m4b128.performScrollTo().performClick().assertIsSelected()
        confirm.performClick()
        assertEquals(multi to AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4B, AudioLayout.BOOK, 128000)),
            selection.get())

        compose.onNodeWithTag("audio-source-$single").performScrollTo().performClick()
        m4b128.assertDoesNotExist()
        compose.onNodeWithTag("audio-aac-128").assertIsNotSelected()
        confirm.performClick()
        assertEquals(single to AudioSelection(), selection.get())

        val original = context.getString(R.string.audio_profile_original)
        compose.onNodeWithText(original).performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.audio_id3_m4a_chapters, 128)).performScrollTo().performClick()
        confirm.performClick()
        assertEquals(single to AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 128000),
            splitId3 = true), selection.get())
        compose.onNodeWithTag("audio-aac-64").performScrollTo().performClick()
        confirm.performClick()
        assertEquals(single to AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.BOOK, 64000)),
            selection.get())
        compose.onNodeWithTag("audio-source-$multi").performScrollTo().performClick()
        confirm.performClick()
        assertEquals(multi to AudioSelection(), selection.get())
        compose.onNodeWithTag("audio-source-$single").performScrollTo().performClick()
        confirm.performClick()
        assertEquals(single to AudioSelection(), selection.get())

        compose.onNodeWithTag("audio-source-$book").performScrollTo().performClick()
        compose.onNodeWithText(context.getString(R.string.audio_source_m4b_keep)).performScrollTo().performClick()
        val byChapter = context.getString(R.string.audio_m4a_chapters_bitrate, 128)
        compose.onNodeWithText(byChapter).performClick()
        confirm.performClick()
        assertEquals(book to AudioSelection(AudioTarget(AudioCodec.AAC, AudioContainer.M4A, AudioLayout.CHAPTERS, 128000)),
            selection.get())
        compose.onNodeWithTag("audio-source-$single").performScrollTo().performClick()
        compose.onNodeWithText(byChapter).assertDoesNotExist()
        compose.onNodeWithTag("audio-source-$book").performScrollTo().performClick()
        confirm.performClick()
        assertEquals(book to AudioSelection(AudioSaveMode.M4B), selection.get())
    }
}
