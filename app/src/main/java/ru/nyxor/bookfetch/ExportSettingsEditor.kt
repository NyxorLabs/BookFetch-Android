package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    var tagTarget by rememberSaveable(slot.name) { mutableStateOf<String?>(null) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val draft=rule.copy(custom=custom,folders=folders,name=name,chapterName=chapter)
    val changed=draft!=rule
    fun validTemplate(folder:String,file:String):Boolean = try {
        ExportPathTemplate.resolve(folder,file,ExportRule.exampleMetadata,"epub","Book")
        true
    } catch(_:IllegalArgumentException) { false }
    val folderValid=validTemplate(folders,"{title}")
    val nameValid=validTemplate("",name)
    val chapterValid=validTemplate("",chapter)
    val valid=try { draft.validate();true } catch(_:IllegalArgumentException) { false }
    val firstInvalid=when {
        !folderValid -> "folders"
        !nameValid -> "name"
        !chapterValid -> "chapter"
        else -> null
    }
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
        fun audioPreview(merged:Boolean):String? = try {
            val plan=AudioExportNaming.plan(ExportJobSnapshot(null,draft.copy(root=null),mainValues),
                listOf(if(merged) "m4b" else "mp3"),merged,
                if(merged) emptyList() else listOf(samples["chapter_title"]))
            (listOf(rootLabel)+plan.folders+plan.names.single()).joinToString("/")
        } catch(_:IllegalArgumentException) { null }
        val displayedMain=if(valid && slot==ExportSlot.AUDIO)audioPreview(true)else mainPreview
        val chapterPreview=if(valid && (slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON))
            audioPreview(false)else null
        Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerHigh)) {
            Column(Modifier.padding(10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.export_preview),style=MaterialTheme.typography.titleSmall)
                if(displayedMain!=null) Text(displayedMain,Modifier.testTag("export-preview"),style=MaterialTheme.typography.bodyMedium)
                else Text(stringResource(R.string.export_preview_unavailable),color=MaterialTheme.colorScheme.error)
                if(chapterPreview!=null) Text(chapterPreview,Modifier.testTag("export-chapter-preview"),style=MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick={tagTarget="help"},enabled=enabled,
            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-variables")) {
            Text(stringResource(R.string.export_variables))
        }
        Text(stringResource(R.string.export_folders),style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(folders,{folders=it.take(2048)},enabled=enabled,isError=!folderValid,
            modifier=Modifier.fillMaxWidth().testTag("export-folders"),minLines=1)
        if(!folderValid) ExportFieldError(firstInvalid=="folders")
        AddExportTagButton("folders",enabled) { tagTarget="folders" }
        Text(stringResource(R.string.export_filename),style=MaterialTheme.typography.bodyMedium)
        OutlinedTextField(name,{name=it.take(512)},enabled=enabled,isError=!nameValid,
            modifier=Modifier.fillMaxWidth().testTag("export-filename"),minLines=1)
        if(!nameValid) ExportFieldError(firstInvalid=="name")
        AddExportTagButton("name",enabled) { tagTarget="name" }
        if(slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON) {
            Text(stringResource(R.string.export_chapter),style=MaterialTheme.typography.bodyMedium)
            OutlinedTextField(chapter,{chapter=it.take(512)},enabled=enabled,isError=!chapterValid,
                modifier=Modifier.fillMaxWidth().testTag("export-chapter"),minLines=1)
            if(!chapterValid) ExportFieldError(firstInvalid=="chapter")
            AddExportTagButton("chapter",enabled) { tagTarget="chapter" }
            Text(stringResource(R.string.export_audio_group_note),style=MaterialTheme.typography.bodySmall)
        }
        // Keep a visible validation reason even for a cross-field error or an
        // invalid stored chapter template hidden in the non-audio editor.
        if(!valid && (firstInvalid==null || firstInvalid=="chapter" &&
            slot!=ExportSlot.AUDIO && slot!=ExportSlot.COMMON)) ExportFieldError(true)
        tagTarget?.let { target ->
            ExportTagDialog(target,slot,samples,enabled,onClose={tagTarget=null},onInsert={key->
                when(target) {
                    "folders" -> folders=appendExportTag(folders,key,true).take(2048)
                    "name" -> name=appendExportTag(name,key,false).take(512)
                    "chapter" -> chapter=appendExportTag(chapter,key,false).take(512)
                }
                tagTarget=null
            })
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

@Composable
private fun ExportFieldError(first:Boolean) {
    Text(stringResource(R.string.export_field_invalid),
        modifier=if(first) Modifier.testTag("export-invalid") else Modifier,
        color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
}

private fun appendExportTag(value:String,key:String,folder:Boolean):String {
    val prefix=if(value.isBlank()) "" else if(folder) {
        if(value.endsWith('/')) value else value+"/"
    } else {
        if(value.endsWith(' ') || value.endsWith('-') || value.endsWith('_')) value else value+" - "
    }
    return prefix+"{"+key+"}"
}

@Composable
private fun AddExportTagButton(field:String,enabled:Boolean,onClick:()->Unit) {
    TextButton(onClick=onClick,enabled=enabled,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-add-tag-"+field)) {
        Text(stringResource(R.string.export_add_tag))
    }
}

@Composable
private fun ExportTagDialog(target:String,slot:ExportSlot,samples:Map<String,String>,enabled:Boolean,
    onClose:()->Unit,onInsert:(String)->Unit) {
    val descriptions=listOf(
        "author" to R.string.export_var_author,"title" to R.string.export_var_title,
        "series" to R.string.export_var_series,"series_index" to R.string.export_var_index,
        "narrator" to R.string.export_var_narrator,"publisher" to R.string.export_var_publisher,
        "year" to R.string.export_var_year,"provider" to R.string.export_var_provider,
        "chapter_number" to R.string.export_var_chapter_number,"chapter_title" to R.string.export_var_chapter_title,
        "episode_number" to R.string.export_var_episode_number,"episode_title" to R.string.export_var_episode_title)
    val fieldLabel=when(target) {
        "folders" -> R.string.export_folders
        "name" -> R.string.export_filename
        "chapter" -> R.string.export_chapter
        else -> R.string.export_variables
    }
    val chapterAllowed=slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON
    AlertDialog(onDismissRequest=onClose,
        title={Text(stringResource(fieldLabel))},
        text={
            Column(Modifier.fillMaxWidth().heightIn(max=360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(stringResource(if(target=="help") R.string.export_tag_help else R.string.export_tag_insert_note),
                    style=MaterialTheme.typography.bodySmall)
                for((key,res) in descriptions) {
                    val chapter=key.startsWith("chapter_")
                    val episode=key.startsWith("episode_")
                    val canInsert=target!="help" && !episode && (!chapter || chapterAllowed && target=="chapter")
                    val label=stringResource(res)
                    val example=stringResource(R.string.export_tag_example,samples[key].orEmpty())
                    if(canInsert) {
                        TextButton(onClick={onInsert(key)},enabled=enabled,
                            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-tag-"+key),
                            contentPadding=PaddingValues(horizontal=4.dp,vertical=6.dp)) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(label+"  {"+key+"}",style=MaterialTheme.typography.bodyMedium)
                                Text(example,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth().padding(4.dp)) {
                            Text(label+"  {"+key+"}",style=MaterialTheme.typography.bodyMedium)
                            Text(example,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if(!episode && chapter && target!="help") Text(stringResource(R.string.export_tag_chapter_only),
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                }
                Text(stringResource(R.string.export_tag_missing_note),style=MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton={TextButton(onClick=onClose,modifier=Modifier.heightIn(min=48.dp)) {
            Text(stringResource(R.string.export_tag_close))
        }})
}
