package ru.nyxor.bookfetch

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import ru.nyxor.bookfetch.provider.*

@Composable
internal fun audioSourceVariantLabel(id: String?): String? = when(id) {
    "standard_quality_mp3" -> stringResource(R.string.audio_source_mp3)
    "standard_quality_mp3_64kbps" -> stringResource(R.string.audio_source_mp3_64)
    "mobile_version_mp4" -> stringResource(R.string.audio_source_m4b)
    "zip_with_mp3" -> stringResource(R.string.audio_source_zip)
    else -> null
}

@Composable
internal fun AudioSourceExportDialog(provider: BookProvider, book: BookReference,
    settings: AppSettings, initial: AudioProfileChoice,
    onClose: () -> Unit, onConfirm: (String,AudioSelection) -> Unit) {
    val context = LocalContext.current
    var options by remember(provider,book.id) { mutableStateOf(emptyList<AudioSourceVariant>()) }
    var selected by remember(provider,book.id) { mutableStateOf<String?>(null) }
    var profileId by remember(provider,book.id) { mutableStateOf(initial.id) }
    var m4bProfileId by remember(provider,book.id,selected) { mutableStateOf(AudioProfiles.DEFAULT) }
    var aacBitrate by remember(provider, book.id, selected) { mutableStateOf<Int?>(null) }
    val zipSource = selected == "zip_with_mp3"
    val canConvertZip = AudioProfiles.allowsZipToM4b(provider.id, selected)
    val aacContainer = if (canConvertZip) AudioContainer.M4B else options.firstOrNull { it.id == selected }
        ?.takeIf { AudioProfiles.isLitresMp3(provider.id, it.id) }
        ?.let { option ->
            when (option.chapters) {
                1 -> AudioContainer.M4A
                in 2..AudioTags.MAX_EMBEDDED_CHAPTERS -> AudioContainer.M4B
                else -> null
            }
        }
    val aacOutput = if (aacContainer != null) aacBitrate?.let {
        AudioSelection(AudioTarget(AudioCodec.AAC, aacContainer, AudioLayout.BOOK, it))
    } else null
    val allProfileIds = AudioProfiles.builtIn.keys + settings.audioProfiles.map { it.id }
    // Keep an explicit ID3 action separate from the profile for already split files.
    var id3Choice by remember(provider, book.id, selected) { mutableStateOf<String?>(null) }
    val canSplitId3 = AudioProfiles.isLitresMp3(provider.id, selected) &&
        options.singleOrNull { it.id == selected }?.chapters == 1
    val mp3Choices = linkedMapOf<String, AudioSelection>()
    val mp3Labels = linkedMapOf<String, String>()
    for (id in allProfileIds) {
        val value = AudioProfiles.find(id, settings.audioProfiles) ?: continue
        if (AudioProfiles.mp3SourceSelection(value, BuildConfig.MP3_NATIVE) == null) continue
        mp3Choices[id] = value
        mp3Labels[id] = profileLabel(id, settings.audioProfiles)
        if (canSplitId3 && value.mode == AudioSaveMode.MP3_CHAPTERS) {
            val key = "id3:$id"
            mp3Choices[key] = value.copy(splitId3 = true)
            val label = stringResource(R.string.audio_id3_chapters) + " · " + mp3EncodingLabel(value.encoding)
            mp3Labels[key] = if (id in AudioProfiles.builtIn) label
                else stringResource(R.string.audio_source_custom_output, mp3Labels.getValue(id), label)
        }
    }
    if (canSplitId3) {
        for (target in AudioProfiles.m4aChapterTargets) {
            val key = "id3:m4a:${target.aacBitrateBps}"
            val output = AudioSelection(target, splitId3 = true)
            mp3Choices[key] = output
            mp3Labels[key] = id3M4aLabel(output)
        }
        for (profile in settings.audioProfiles) {
            if (profile.selection.target !in AudioProfiles.m4aChapterTargets) continue
            val key = "id3:${profile.id}"
            val output = profile.selection.copy(splitId3 = true).forJob()
            mp3Choices[key] = output
            mp3Labels[key] = stringResource(R.string.audio_source_custom_output, profile.name, id3M4aLabel(output))
        }
    }
    val mp3Id = id3Choice?.takeIf { it in mp3Choices } ?: profileId.takeIf { it in mp3Choices } ?: AudioProfiles.DEFAULT
    val mp3Selection = mp3Choices.getValue(mp3Id)
    // M4B inputs use their own chapter table and keep the original by default.
    val splitM4a = AudioProfiles.allowsM4aChapters(provider.id, selected) &&
        options.singleOrNull { it.id == selected }?.chapters == 1
    val m4bChoices = linkedMapOf(AudioProfiles.DEFAULT to AudioSelection(AudioSaveMode.M4B))
    val m4bLabels = linkedMapOf(AudioProfiles.DEFAULT to stringResource(R.string.audio_source_m4b_keep))
    if (splitM4a) for (target in AudioProfiles.m4aChapterTargets) {
        val id = "m4a:${target.aacBitrateBps}"
        m4bChoices[id] = AudioSelection(target)
        m4bLabels[id] = audioTargetLabel(target)
    }
    for (id in allProfileIds) {
        val selection = AudioProfiles.find(id,settings.audioProfiles) ?: continue
        val output = when {
            splitM4a && selection.target in AudioProfiles.m4aChapterTargets -> audioTargetLabel(selection.target)
            selection.supportedMode?.transcodes == true && BuildConfig.MP3_NATIVE ->
                stringResource(if (selection.mode == AudioSaveMode.MP3_CHAPTERS)
                    R.string.audio_source_m4b_chapters else R.string.audio_source_m4b_single_mp3,
                    mp3EncodingLabel(selection.encoding))
            else -> continue
        }
        m4bChoices[id] = selection
        m4bLabels[id] = if (id in AudioProfiles.builtIn) output
            else stringResource(R.string.audio_source_custom_output,profileLabel(id,settings.audioProfiles),output)
    }
    val m4bId = m4bProfileId.takeIf { it in m4bChoices } ?: AudioProfiles.DEFAULT
    val m4bSelection = m4bChoices.getValue(m4bId)
    var busy by remember(provider,book.id) { mutableStateOf(true) }
    var failure by remember(provider,book.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(provider,book.id) {
        try {
            if (book.providerId != provider.id || book.kind != BookKind.AUDIO) throw CatalogFailure("invalid")
            val variants = provider.audioSourceVariants(book.id)
            options = variants.filter { provider.acceptsAudioSourceVariant(it.id) && it.chapters > 0 && it.bytes > 0 }
                .distinctBy { it.id }
            selected = options.firstOrNull()?.id
        } catch (e: CancellationException) { throw e }
        catch (e: CatalogFailure) { failure = e.code }
        catch (_: Exception) { failure = "invalid" }
        finally { busy = false }
    }
    AlertDialog(onDismissRequest=onClose,title={ Text(stringResource(R.string.queue_add)) },
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                DownloadConfirmationIdentity(book.title,R.string.kind_audio,null,book.authors)
                BookEditionDetails(book)
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.audio_source_variants_loading))
                } else if (failure != null || options.isEmpty()) {
                    Text(stringResource(when(failure) {
                        "network" -> R.string.search_network
                        "rate" -> R.string.search_rate
                        "auth" -> R.string.epub_auth
                        "audio_access" -> R.string.audio_access_failed
                        "audio_access_profile" -> R.string.audio_access_profile
                        "audio_access_art" -> R.string.audio_access_art
                        "audio_access_identity" -> R.string.audio_access_identity
                        "audio_access_drm" -> R.string.audio_access_drm
                        "audio_access_pending" -> R.string.audio_access_pending
                        "audio_access_denied" -> R.string.audio_access_denied
                        "audio_access_purchase" -> R.string.audio_access_purchase
                        "audio_access_subscription" -> R.string.audio_access_subscription
                        "audio_access_subscription_false" -> R.string.audio_access_subscription_false
                        "audio_access_subscription_missing" -> R.string.audio_access_subscription_missing
                        "audio_access_subscription_null" -> R.string.audio_access_subscription_null
                        "audio_access_subscription_type" -> R.string.audio_access_subscription_type
                        "audio_access_availability" -> R.string.audio_access_availability
                        "audio_access_status" -> R.string.audio_access_status
                        "audio_manifest" -> R.string.audio_manifest_failed
                        "audio_link" -> R.string.audio_link_failed
                        else -> R.string.audio_source_variants_unavailable
                    }),color=MaterialTheme.colorScheme.error)
                    failure?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
                } else {
                    Text(stringResource(R.string.audio_source_variant),style=MaterialTheme.typography.titleSmall)
                    Column(Modifier.selectableGroup()) {
                        for (option in options) {
                            Row(Modifier.fillMaxWidth().selectable(selected==option.id,role=Role.RadioButton,
                                onClick={ selected=option.id }).testTag("audio-source-"+option.id).heightIn(min=48.dp).padding(vertical=4.dp),
                                verticalAlignment=Alignment.CenterVertically) {
                                RadioButton(selected==option.id,onClick=null)
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(audioSourceVariantLabel(option.id) ?: option.id)
                                    val details = if (option.id in setOf("mobile_version_mp4","zip_with_mp3"))
                                        stringResource(R.string.audio_source_single_file, Formatter.formatShortFileSize(context,option.bytes))
                                    else stringResource(R.string.audio_source_variant_details,option.chapters,
                                        Formatter.formatShortFileSize(context,option.bytes))
                                    Text(details,style=MaterialTheme.typography.bodySmall)
                                    val duration = option.durationSeconds?.takeIf { it > 0 }
                                    val bitrate = option.estimatedKbps.takeUnless { option.id == "zip_with_mp3" }
                                    val durationLabel = if (duration != null)
                                        stringResource(R.string.audio_source_duration, duration / 3600,
                                            duration / 60 % 60, duration % 60) else null
                                    val bitrateLabel = if (bitrate != null)
                                        stringResource(R.string.audio_source_estimated_bitrate, bitrate) else null
                                    val technical = listOfNotNull(bitrateLabel,durationLabel).joinToString(" · ")
                                    if (technical.isNotEmpty())
                                        Text(technical,style=MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    Text(stringResource(R.string.audio_profile_title),style=MaterialTheme.typography.titleSmall)
                    if (selected == "mobile_version_mp4") {
                        AudioChoice(m4bLabels.getValue(m4bId), m4bChoices.keys.toList(),
                            { m4bLabels.getValue(it) }, selected=m4bId) { m4bProfileId = it }
                        if (m4bSelection.m4aChapterBitrate != null) {
                            Text(stringResource(R.string.audio_m4a_chapters_note),style=MaterialTheme.typography.bodySmall)
                        } else if (m4bSelection.mode.transcodes) {
                            AudioProfileSummary(m4bSelection)
                            Text(stringResource(if (m4bSelection.mode == AudioSaveMode.MP3_CHAPTERS)
                                R.string.audio_source_m4b_chapters_note else R.string.audio_source_m4b_mp3_note),
                                style=MaterialTheme.typography.bodySmall)
                        } else Text(stringResource(R.string.audio_source_m4b_original))
                        Text(stringResource(R.string.audio_profile_settings_hint),style=MaterialTheme.typography.bodySmall)
                    } else {
                        if (!zipSource) {
                            AudioChoice(if (aacOutput == null) mp3Labels.getValue(mp3Id)
                                else stringResource(R.string.audio_profile_title), mp3Choices.keys.toList(),
                                { mp3Labels.getValue(it) }, selected = mp3Id.takeIf { aacOutput == null }) { id ->
                                val value = mp3Choices.getValue(id)
                                id3Choice = id.takeIf { value.splitId3 }
                                if (!value.splitId3) profileId = id
                                aacBitrate = null
                            }
                            if (aacOutput == null) {
                                if (mp3Selection.splitId3) {
                                    val note = if (mp3Selection.m4aChapterBitrate != null) R.string.audio_id3_m4a_note
                                        else R.string.audio_id3_chapters_note
                                    Text(stringResource(note), style=MaterialTheme.typography.bodySmall)
                                } else AudioProfileSummary(mp3Selection)
                            }
                        } else if (!canConvertZip) {
                            Text(stringResource(R.string.audio_source_zip_original))
                        }
                        if (aacContainer != null) {
                            val bookWithChapters = aacContainer == AudioContainer.M4B
                            Column(Modifier.selectableGroup()) {
                                if (canConvertZip) {
                                    val checked = aacOutput == null
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .selectable(checked, role = Role.RadioButton, onClick = {
                                            aacBitrate = null
                                        }).testTag("audio-zip-original"), verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(checked, onClick = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(R.string.audio_source_zip_original))
                                    }
                                }
                                for (kbps in listOf(64, 128)) {
                                    val checked = aacBitrate == kbps * 1000
                                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .selectable(checked, role = Role.RadioButton, onClick = {
                                            aacBitrate = kbps * 1000
                                        }).testTag(if (bookWithChapters) "audio-aac-m4b-$kbps" else "audio-aac-$kbps"),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        RadioButton(checked, onClick = null)
                                        Spacer(Modifier.width(8.dp))
                                        Text(stringResource(if (bookWithChapters) R.string.audio_aac_m4b_bitrate
                                            else R.string.audio_aac_m4a_bitrate, kbps))
                                    }
                                }
                            }
                            if (bookWithChapters) Text(stringResource(if (canConvertZip) R.string.audio_zip_m4b_requirement
                                else R.string.audio_aac_m4b_title_requirement),
                                style = MaterialTheme.typography.bodySmall)
                        }
                        if (!zipSource)
                            Text(stringResource(R.string.audio_profile_settings_hint),style=MaterialTheme.typography.bodySmall)
                    }
                    Text(stringResource(R.string.audio_confirm))
                }
            }
        },
        confirmButton={ ExportDialogActions(stringResource(bookDownloadActionLabel(book.kind)),
            confirmEnabled=!busy && failure==null && options.any { it.id==selected },
            onConfirm={ if(!busy && failure==null) selected?.takeIf { id -> options.any { it.id==id } }?.let { onConfirm(it,when (it) {
                "zip_with_mp3" -> aacOutput ?: AudioSelection()
                "mobile_version_mp4" -> m4bSelection
                else -> aacOutput ?: mp3Selection
            }) } },onDismiss=onClose,confirmTag="audio-source-confirm") })
}
