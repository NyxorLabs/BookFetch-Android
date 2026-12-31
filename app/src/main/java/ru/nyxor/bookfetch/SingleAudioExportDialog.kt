package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference

/** The playlist and its chapter table are only available after access is confirmed.
 * Embedded choices are local to this dialog and cannot become a batch default. */
@Composable
internal fun SingleAudioExportDialog(book: BookReference, profiles: List<AudioProfile>,
    initial: AudioProfileChoice, initialQuality: AudioQuality, existing: List<DownloadJobEntity>,
    onClose: () -> Unit, onConfirm: (AudioSelection, AudioQuality) -> Unit) {
    var quality by remember(book.id) { mutableStateOf(initialQuality) }
    var selected by remember(book.id) { mutableStateOf(initial) }
    val choices = linkedMapOf<String, AudioSelection>()
    val labels = linkedMapOf<String, String>()
    for (id in AudioProfiles.builtIn.keys + profiles.map { it.id }) {
        val value = AudioProfiles.find(id, profiles) ?: continue
        if (value.available(BuildConfig.MP3_NATIVE)) {
            choices[id] = value
            labels[id] = profileLabel(id, profiles)
        }
    }
    fun add(key: String, value: AudioSelection, label: String) {
        choices[key] = value.copy(splitNero = true).forJob()
        labels[key] = label
    }
    if (BuildConfig.MP3_NATIVE) for (encoding in Mp3Encoding.entries) {
        add("nero:${encoding.stored}", AudioSelection(AudioSaveMode.MP3_CHAPTERS, encoding),
            stringResource(R.string.audio_nero_mp3) + " · " + mp3EncodingLabel(encoding))
    }
    for (target in AudioProfiles.m4aChapterTargets) {
        add("nero:aac:${target.aacBitrateBps}", AudioSelection(target),
            stringResource(R.string.audio_nero_m4a, requireNotNull(target.aacBitrateBps) / 1000))
    }
    for (profile in profiles) {
        val output = profile.selection
        val label = when {
            output.target in AudioProfiles.m4aChapterTargets ->
                stringResource(R.string.audio_nero_m4a, requireNotNull(output.m4aChapterBitrate) / 1000)
            output.supportedMode == AudioSaveMode.MP3_CHAPTERS && BuildConfig.MP3_NATIVE ->
                stringResource(R.string.audio_nero_mp3) + " · " + mp3EncodingLabel(output.encoding)
            else -> continue
        }
        add("nero:profile:${profile.id}", output, stringResource(R.string.audio_source_custom_output, profile.name, label))
    }
    val output = selected.selection
    val variant = DownloadVariant(book.providerId, book.id, book.kind, BookKind.AUDIO, quality.stored, output.forJob())
    val duplicate = existing.any { DownloadVariant.of(it) == variant }
    AlertDialog(onDismissRequest = onClose, title = { Text(stringResource(R.string.queue_add)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DownloadConfirmationIdentity(book.title, R.string.kind_audio, null, book.authors)
                BookEditionDetails(book)
                Text(stringResource(R.string.audio_confirm))
                AudioSourceQualityPicker(quality) { quality = it }
                Text(stringResource(R.string.audio_profile_title), style = MaterialTheme.typography.titleSmall)
                AudioChoice(labels[selected.id] ?: profileLabel(selected.id, profiles), choices.keys.toList(),
                    { labels.getValue(it) }, selected = selected.id) {
                    selected = AudioProfileChoice(it, choices.getValue(it))
                }
                if (!output.splitNero) AudioProfileSummary(output)
                Text(stringResource(R.string.audio_nero_note), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.audio_profile_settings_hint), style = MaterialTheme.typography.bodySmall)
                if (duplicate) Text(stringResource(R.string.queue_duplicate), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            ExportDialogActions(stringResource(bookDownloadActionLabel(book.kind)),
                confirmEnabled = !duplicate, onConfirm = { if (!duplicate) onConfirm(output, quality) },
                onDismiss = onClose)
        })
}
