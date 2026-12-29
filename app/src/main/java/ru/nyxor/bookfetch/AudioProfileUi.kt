package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun mp3EncodingLabel(encoding: Mp3Encoding): String =
    if (encoding.vbr < 0) stringResource(R.string.audio_cbr_value,encoding.kbps)
    else stringResource(R.string.audio_vbr_value,encoding.vbr)

@Composable
internal fun profileLabel(id: String, custom: List<AudioProfile>): String =
    when(id) {
        "source" -> stringResource(R.string.audio_profile_original)
        "m4a" -> stringResource(R.string.audio_profile_m4a)
        "m4b" -> stringResource(R.string.audio_profile_m4b)
        "mp3_compact" -> stringResource(R.string.audio_profile_mp3_compact)
        "mp3_book" -> stringResource(R.string.audio_profile_mp3_book)
        else -> custom.firstOrNull { it.id == id }?.name ?: stringResource(R.string.audio_profile_original)
    }

@Composable
internal fun <T> AudioChoice(label: String, items: List<T>, labelFor: @Composable (T) -> String,
    enabled: Boolean = true,selected: T?=null,onChoose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick={open=true},enabled=enabled,modifier=Modifier.fillMaxWidth()) {
            Text(label,modifier=Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown,contentDescription=null)
        }
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            items.forEach { item ->
                DropdownMenuItem(text={Text(labelFor(item))},onClick={open=false;onChoose(item)},
                    trailingIcon={if(item==selected) Icon(Icons.Default.Check,contentDescription=stringResource(R.string.audio_profile_selected))})
            }
        }
    }
}

@Composable
internal fun AudioProfilePicker(custom: List<AudioProfile>, label: String, enabled: Boolean,
    selectedId: String?=null, allowedIds: Set<String>?=null,
    labels: Map<String,String> = emptyMap(), onSelect: (String,AudioSelection) -> Unit) {
    val ids = AudioProfiles.builtIn.keys.toList()+custom.map { it.id }
    val available = ids.filter { id -> (allowedIds == null || id in allowedIds) &&
        AudioProfiles.find(id,custom)?.available(BuildConfig.MP3_NATIVE) == true }
    AudioChoice(label,available,{ id -> labels[id] ?: profileLabel(id,custom) },enabled,selectedId) {
        AudioProfiles.find(it,custom)?.let { selection -> onSelect(it,selection) }
    }
}

@Composable
internal fun AudioSourceQualityPicker(value: AudioQuality, onChange: (AudioQuality)->Unit) {
    Text(stringResource(R.string.audio_quality),style=MaterialTheme.typography.titleSmall)
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        for (quality in AudioQuality.entries) {
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                .selectable(selected=value==quality,role=Role.RadioButton,onClick={onChange(quality)}),
                verticalAlignment=Alignment.CenterVertically) {
                RadioButton(selected=value==quality,onClick=null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(audioQualityLabel(quality)))
            }
        }
    }
    Text(stringResource(R.string.audio_quality_note),style=MaterialTheme.typography.bodySmall)
}

@Composable
internal fun audioTargetLabel(target: AudioTarget): String {
    val selection = AudioSelection(target)
    val rate = selection.m4aChapterBitrate
    return if (rate != null) stringResource(R.string.audio_m4a_chapters_bitrate, rate / 1000)
    else stringResource(audioSaveModeLabel(selection.mode))
}

@Composable
internal fun AudioProfileFields(value: AudioSelection, onChange: (AudioSelection)->Unit) {
    Text(stringResource(R.string.audio_output_mode),style=MaterialTheme.typography.titleSmall)
    val targets = AudioSaveMode.available(BuildConfig.MP3_NATIVE).map { it.target } + AudioProfiles.m4aChapterTargets
    AudioChoice(audioTargetLabel(value.target), targets, { audioTargetLabel(it) }, selected=value.target) {
        onChange(value.copy(target=it))
    }
    if (value.m4aChapterBitrate != null) {
        Text(stringResource(R.string.audio_m4a_chapters_note),style=MaterialTheme.typography.bodySmall)
    } else if (value.mode.transcodes) {
        Text(stringResource(R.string.audio_encoding),style=MaterialTheme.typography.titleSmall)
        AudioChoice(mp3EncodingLabel(value.encoding),Mp3Encoding.entries.toList(),{mp3EncodingLabel(it)},selected=value.encoding) {
            onChange(value.copy(encoding=it))
        }
        Text(stringResource(R.string.audio_mp3_note),style=MaterialTheme.typography.bodySmall)
        if(value.encoding.vbr>=0) Text(stringResource(R.string.audio_vbr_note),style=MaterialTheme.typography.bodySmall)
    } else {
        if(value.mode.merge) Text(stringResource(R.string.audio_merge_note),style=MaterialTheme.typography.bodySmall)
        if(value.mode==AudioSaveMode.M4B) Text(stringResource(R.string.audio_m4b_note),style=MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun AudioProfilesSection(settings: AppSettings, enabled: Boolean,
    onSave: (AudioProfile)->Unit,onDelete: (String)->Unit,onDefault: (String)->Unit) {
    var editing by remember { mutableStateOf<AudioProfile?>(null) }
    var removing by remember { mutableStateOf<AudioProfile?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    if(!BuildConfig.MP3_NATIVE) Text(stringResource(R.string.audio_profile_native_unavailable),style=MaterialTheme.typography.bodySmall)
    val default = AudioProfiles.resolveDefault(settings.defaultAudioProfile,settings.audioProfiles,BuildConfig.MP3_NATIVE)
    val defaultLabel = profileLabel(default.id,settings.audioProfiles)
    CompactSettingMenu(stringResource(R.string.audio_profile_default),defaultLabel,enabled,
        modifier=Modifier.testTag("settings-default-profile")) { close ->
        val ids=AudioProfiles.builtIn.keys.toList()+settings.audioProfiles.map { it.id }
        ids.filter { id -> AudioProfiles.find(id,settings.audioProfiles)?.available(BuildConfig.MP3_NATIVE)==true }.forEach { id ->
            DropdownMenuItem(text={Text(profileLabel(id,settings.audioProfiles))},
                trailingIcon={if(id==default.id) Icon(Icons.Default.Check,contentDescription=stringResource(R.string.audio_profile_selected))},
                onClick={close();onDefault(id)})
        }
    }
    CompactSettingDisclosure(stringResource(R.string.settings_manage_profiles),
        stringResource(R.string.settings_custom_profiles_count,settings.audioProfiles.size),
        expanded=expanded,onToggle={expanded=!expanded},modifier=Modifier.testTag("settings-manage-profiles"))
    if(expanded) {
    Text(stringResource(R.string.audio_profiles_snapshot_note),style=MaterialTheme.typography.bodySmall)
    for(profile in settings.audioProfiles.filter { it.selection.supportedMode != null || it.selection.target in AudioProfiles.m4aChapterTargets }) {
        key(profile.id) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(profile.name,style=MaterialTheme.typography.titleSmall)
                    Text(audioTargetLabel(profile.selection.target))
                    if(profile.selection.supportedMode?.transcodes == true) Text(mp3EncodingLabel(profile.selection.encoding),style=MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                        TextButton(enabled=enabled && (BuildConfig.MP3_NATIVE || profile.selection.supportedMode?.transcodes != true),onClick={editing=profile}) {
                            Text(stringResource(R.string.audio_profile_edit))
                        }
                        TextButton(enabled=enabled,onClick={removing=profile}) { Text(stringResource(R.string.audio_profile_delete)) }
                    }
                }
            }
        }
    }
    Button(enabled=enabled && settings.audioProfiles.size<AudioProfiles.MAX_CUSTOM,modifier=Modifier.fillMaxWidth(),
        onClick={editing=AudioProfile(java.util.UUID.randomUUID().toString(),"",AudioSelection())}) {
        Text(stringResource(R.string.audio_profile_add))
    }
    Text(stringResource(R.string.audio_profile_limit),style=MaterialTheme.typography.bodySmall)
    }
    editing?.let { profile ->
        key(profile.id) {
            var name by remember { mutableStateOf(profile.name) }
            var selection by remember { mutableStateOf(profile.selection) }
            val valid = AudioProfiles.validName(name.trim()) && settings.audioProfiles.none {
                it.id!=profile.id && it.name.equals(name.trim(),true)
            }
            AlertDialog(onDismissRequest={editing=null},
                title={Text(stringResource(if(settings.audioProfiles.any { it.id==profile.id }) R.string.audio_profile_edit else R.string.audio_profile_add))},
                text={
                    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value=name,onValueChange={name=it.take(64)},
                            label={Text(stringResource(R.string.audio_profile_name))},
                            singleLine=true,isError=name.isNotBlank() && !valid,modifier=Modifier.fillMaxWidth(),
                            supportingText={if(!valid) Text(stringResource(R.string.audio_profile_invalid_name))})
                        AudioProfileFields(selection){selection=it}
                    }
                },
                confirmButton={TextButton(enabled=valid,onClick={editing=null;onSave(profile.copy(name=name.trim(),selection=selection))}) {
                    Text(stringResource(R.string.audio_profile_save))
                }},
                dismissButton={TextButton(onClick={editing=null}){Text(stringResource(R.string.search_cancel_action))}})
        }
    }
    removing?.let { profile ->
        AlertDialog(onDismissRequest={removing=null},title={Text(stringResource(R.string.audio_profile_delete))},
            text={Text(stringResource(R.string.audio_profile_delete_note,profile.name))},
            confirmButton={TextButton(onClick={removing=null;onDelete(profile.id)}){Text(stringResource(R.string.audio_profile_delete))}},
            dismissButton={TextButton(onClick={removing=null}){Text(stringResource(R.string.search_cancel_action))}})
    }
}

@Composable
internal fun AudioProfileSummary(selection: AudioSelection) {
    Text(stringResource(R.string.audio_profile_output_summary,stringResource(audioSaveModeLabel(selection.mode))),
        style=MaterialTheme.typography.bodySmall)
    if(selection.mode.transcodes) Text(mp3EncodingLabel(selection.encoding),style=MaterialTheme.typography.bodySmall)
}
