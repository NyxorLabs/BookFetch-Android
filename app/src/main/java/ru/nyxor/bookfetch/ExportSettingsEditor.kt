package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private fun slotTitle(slot: ExportSlot):Int=when(slot) {
    ExportSlot.COMMON->R.string.export_names
    ExportSlot.BOOK->R.string.export_book
    ExportSlot.AUDIO->R.string.export_audio
    ExportSlot.COMIC->R.string.export_comic
}

@Composable
private fun NamingSwitch(label:String,checked:Boolean,enabled:Boolean,tag:String,onChange:(Boolean)->Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp).testTag(tag)
        .toggleable(value=checked,enabled=enabled,role=Role.Switch,onValueChange=onChange)
        .padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(label,Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
        Switch(checked=checked,onCheckedChange=null,enabled=enabled)
    }
}

@Composable
internal fun ExportSettingsEditor(prefs: ExportPreferences,generalRoot:String?,generalLabel:String,
    enabled:Boolean,onSeparate:(Boolean)->Unit,onSave:(ExportSlot,ExportRule)->Unit,
    onRootDefault:(ExportSlot,Boolean)->Unit,onPickRoot:(ExportSlot)->Unit,
    folderLabel:suspend (String)->String,hasAccess:(String)->Boolean) {
    var opened by rememberSaveable(prefs.separate) { mutableStateOf<String?>(null) }
    var editing by rememberSaveable(prefs.separate) { mutableStateOf<String?>(null) }
    val slots=if(prefs.separate) listOf(ExportSlot.BOOK,ExportSlot.AUDIO,ExportSlot.COMIC) else listOf(ExportSlot.COMMON)
    val editingSlot=slots.firstOrNull { it.name==editing }
    if(editingSlot!=null) {
        val label=exportRootLabel(prefs.rootFor(editingSlot,generalRoot),generalRoot,generalLabel,folderLabel)
        NamingEditor(editingSlot,prefs.rule(editingSlot),label,enabled,
            onSave={onSave(editingSlot,it)},onClose={editing=null})
        return
    }
    NamingSwitch(stringResource(R.string.export_separate_toggle),prefs.separate,enabled,
        "export-mode",onSeparate)
    Text(stringResource(R.string.export_pending_note),style=MaterialTheme.typography.bodySmall,
        color=MaterialTheme.colorScheme.onSurfaceVariant)
    for(slot in slots) key(slot) {
        val rule=prefs.rule(slot)
        val effectiveRoot=prefs.rootFor(slot,generalRoot)
        val label=exportRootLabel(effectiveRoot,generalRoot,generalLabel,folderLabel)
        val namingLabel=stringResource(if(rule.custom) R.string.export_custom else R.string.export_legacy)
        val expanded=opened==slot.name
        val folderMissing=effectiveRoot!=null && !hasAccess(effectiveRoot)
        OutlinedCard(Modifier.fillMaxWidth().testTag("export-card-"+slot.name)) {
            Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                CompactSettingDisclosure(stringResource(slotTitle(slot)),namingLabel,expanded,
                    {opened=if(expanded)null else slot.name},Modifier.testTag("export-slot-"+slot.name))
                if(slot!=ExportSlot.COMMON) {
                    Text(if(rule.root==null) stringResource(R.string.export_general_short) else label,
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(folderMissing && slot!=ExportSlot.COMMON) Text(stringResource(R.string.folder_lost),
                    color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                if(expanded) {
                    HorizontalDivider()
                    if(slot!=ExportSlot.COMMON) {
                        CompactSettingMenu(stringResource(R.string.export_root),label,enabled,
                            Modifier.testTag("export-root-"+slot.name)) { close->
                            DropdownMenuItem(text={Text(stringResource(R.string.export_inherit))},
                                trailingIcon={if(rule.root==null) Icon(Icons.Default.Check,contentDescription=null)},
                                onClick={close();onRootDefault(slot,true)})
                            DropdownMenuItem(text={Text(stringResource(R.string.storage_reset))},
                                trailingIcon={if(rule.root=="") Icon(Icons.Default.Check,contentDescription=null)},
                                onClick={close();onRootDefault(slot,false)})
                            DropdownMenuItem(text={Text(stringResource(R.string.export_pick_root))},
                                trailingIcon={if(!rule.root.isNullOrEmpty()) Icon(Icons.Default.Check,contentDescription=null)},
                                onClick={close();onPickRoot(slot)})
                        }
                    }
                    TextButton(onClick={editing=slot.name},enabled=enabled,
                        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-edit-"+slot.name)) {
                        Text(stringResource(R.string.export_edit_names))
                    }
                }
            }
        }
    }
}

@Composable
private fun exportRootLabel(root:String?,generalRoot:String?,generalLabel:String,
    folderLabel:suspend (String)->String):String {
    val defaultLabel=stringResource(R.string.storage_default)
    var label by remember(root,generalRoot,generalLabel,defaultLabel) {
        mutableStateOf(if(root==generalRoot)generalLabel else root ?: defaultLabel)
    }
    LaunchedEffect(root,generalRoot) {
        if(root!=null && root!=generalRoot) label=folderLabel(root)
    }
    return label
}

@Composable
private fun NamingEditor(slot:ExportSlot,rule:ExportRule,rootLabel:String,enabled:Boolean,
    onSave:(ExportRule)->Unit,onClose:()->Unit) {
    var custom by rememberSaveable(slot.name,rule.custom) { mutableStateOf(rule.custom) }
    var folders by rememberSaveable(slot.name,rule.folders) { mutableStateOf(rule.folders) }
    var name by rememberSaveable(slot.name,rule.name) { mutableStateOf(rule.name) }
    var chapter by rememberSaveable(slot.name,rule.chapterName) { mutableStateOf(rule.chapterName) }
    var advanced by rememberSaveable(slot.name) { mutableStateOf(false) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val draft=rule.copy(custom=custom,folders=folders,name=name,chapterName=chapter)
    val changed=draft!=rule
    val valid=try { draft.validate();true } catch(_:IllegalArgumentException) { false }
    if(confirmDiscard) AlertDialog(onDismissRequest={confirmDiscard=false},
        title={Text(stringResource(R.string.export_discard_title))},
        text={Text(stringResource(R.string.export_discard_note))},
        confirmButton={TextButton(onClick={confirmDiscard=false;onClose()}) { Text(stringResource(R.string.export_discard)) }},
        dismissButton={TextButton(onClick={confirmDiscard=false}) { Text(stringResource(R.string.export_keep_editing)) }})
    TextButton(onClick={if(changed)confirmDiscard=true else onClose()},enabled=enabled,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-back")) {
        Text(stringResource(R.string.export_back))
    }
    Text(stringResource(slotTitle(slot)),style=MaterialTheme.typography.titleMedium)
    NamingSwitch(stringResource(R.string.export_custom),custom,enabled,"export-naming"){custom=it}
    if(custom) {
        val samples=mapOf("author" to stringResource(R.string.export_sample_author),
            "title" to stringResource(R.string.export_sample_title),
            "series" to stringResource(R.string.export_sample_series),
            "series_index" to "01","narrator" to stringResource(R.string.export_sample_narrator),
            "publisher" to stringResource(R.string.export_sample_publisher),"year" to "2026",
            "provider" to stringResource(R.string.export_sample_source),"chapter_number" to "01",
            "chapter_title" to stringResource(R.string.export_sample_chapter),
            "episode_number" to "01","episode_title" to stringResource(R.string.export_sample_episode))
        fun preview(template:String,extension:String,values:Map<String,String>):String? =
            try {
                val result=ExportPathTemplate.resolve(folders,template,values,extension,samples.getValue("title"))
                (listOf(rootLabel)+result.folders+result.fileName).joinToString("/")
            } catch(_:IllegalArgumentException) { null }
        val mainValues=samples.filterKeys { !it.startsWith("chapter_") && !it.startsWith("episode_") }
        val ext=when(slot){ExportSlot.AUDIO->"m4b";ExportSlot.COMIC->"cbz";else->"epub"}
        val mainPreview=if(valid)preview(name,ext,mainValues)else null
        val chapterPreview=if(valid && (slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON))
            preview(chapter,"mp3",samples)else null
        Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.export_preview),style=MaterialTheme.typography.titleSmall)
                if(mainPreview!=null) Text(mainPreview,Modifier.testTag("export-preview"),style=MaterialTheme.typography.bodyMedium)
                else Text(stringResource(R.string.export_invalid),Modifier.testTag("export-invalid"),color=MaterialTheme.colorScheme.error)
                if(chapterPreview!=null) Text(chapterPreview,Modifier.testTag("export-chapter-preview"),style=MaterialTheme.typography.bodySmall)
            }
        }
        Text(stringResource(R.string.export_folders),style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(folders,{folders=it.take(2048)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().testTag("export-folders"),minLines=1)
        Text(stringResource(R.string.export_filename),style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(name,{name=it.take(512)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().testTag("export-filename"),minLines=1)
        if(slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON) {
            Text(stringResource(R.string.export_chapter),style=MaterialTheme.typography.bodyMedium)
            OutlinedTextField(chapter,{chapter=it.take(512)},enabled=enabled,
                modifier=Modifier.fillMaxWidth().testTag("export-chapter"),minLines=1)
        }
        CompactSettingDisclosure(stringResource(R.string.export_variables),null,advanced,
            {advanced=!advanced},Modifier.testTag("export-variables"))
        if(advanced) {
            val descriptions=listOf(
                "author" to R.string.export_var_author,"title" to R.string.export_var_title,
                "series" to R.string.export_var_series,"series_index" to R.string.export_var_index,
                "narrator" to R.string.export_var_narrator,"publisher" to R.string.export_var_publisher,
                "year" to R.string.export_var_year,"provider" to R.string.export_var_provider,
                "chapter_number" to R.string.export_var_chapter_number,"chapter_title" to R.string.export_var_chapter_title,
                "episode_number" to R.string.export_var_episode_number,"episode_title" to R.string.export_var_episode_title)
            descriptions.forEach{(key,res)->Text("{"+key+"} — "+stringResource(res),style=MaterialTheme.typography.bodySmall)}
        }
    } else Text(stringResource(R.string.export_legacy_note),style=MaterialTheme.typography.bodySmall)
    Button(enabled=enabled && valid && changed,onClick={onSave(draft)},
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-save")) {
        Text(stringResource(R.string.export_save))
    }
    TextButton(enabled=enabled,onClick={
        val defaults=ExportRule(root=rule.root)
        custom=defaults.custom;folders=defaults.folders;name=defaults.name;chapter=defaults.chapterName
    },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-reset")) {
        Text(stringResource(R.string.export_reset))
    }
}
