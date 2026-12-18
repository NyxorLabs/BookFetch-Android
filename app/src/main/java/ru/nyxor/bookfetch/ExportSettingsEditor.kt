package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ExportSettingsEditor(prefs: ExportPreferences,generalRoot: String?,generalLabel: String,
    enabled: Boolean,onSeparate:(Boolean)->Unit,onSave:(ExportSlot,ExportRule)->Unit,
    onRootDefault:(ExportSlot,Boolean)->Unit,onPickRoot:(ExportSlot)->Unit,
    folderLabel:suspend (String)->String,hasAccess:(String)->Boolean) {
    var selected by rememberSaveable { mutableStateOf(ExportSlot.BOOK.name) }
    val slot=if(prefs.separate) ExportSlot.entries.firstOrNull { it.name==selected } ?: ExportSlot.BOOK
        else ExportSlot.COMMON
    val rule=prefs.rule(slot)
    Text(stringResource(R.string.export_pending_note),style=MaterialTheme.typography.bodySmall)
    CompactSettingChoice(stringResource(R.string.export_mode),prefs.separate,
        listOf(false to R.string.export_common,true to R.string.export_separate),enabled,
        Modifier.testTag("export-mode"),onSeparate)
    if(prefs.separate) CompactSettingChoice(stringResource(R.string.export_type),slot,
        listOf(ExportSlot.BOOK to R.string.export_book,ExportSlot.AUDIO to R.string.export_audio,
            ExportSlot.COMIC to R.string.export_comic),enabled,Modifier.testTag("export-type")) { selected=it.name }

    val effectiveRoot=prefs.rootFor(slot,generalRoot)
    val defaultLabel=stringResource(R.string.storage_default)
    var resolvedLabel by remember(effectiveRoot,generalRoot,generalLabel,defaultLabel) {
        mutableStateOf(if(effectiveRoot==generalRoot) generalLabel else effectiveRoot ?: defaultLabel)
    }
    LaunchedEffect(effectiveRoot,generalRoot) {
        if(effectiveRoot!=null && effectiveRoot!=generalRoot) resolvedLabel=folderLabel(effectiveRoot)
    }
    Text(stringResource(R.string.export_root),style=MaterialTheme.typography.titleSmall)
    Text(resolvedLabel,Modifier.testTag("export-root"),style=MaterialTheme.typography.bodyMedium)
    if(effectiveRoot!=null && !hasAccess(effectiveRoot)) {
        Text(stringResource(R.string.folder_lost),color=MaterialTheme.colorScheme.error)
    }
    if(slot!=ExportSlot.COMMON) {
        Text(stringResource(when(rule.root) {
            null -> R.string.export_inherit
            "" -> R.string.storage_default
            else -> R.string.export_own_root
        }),style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={onPickRoot(slot)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-pick-root")) {
            Text(stringResource(R.string.export_pick_root))
        }
        if(rule.root!=null) TextButton(onClick={onRootDefault(slot,true)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-inherit")) {
            Text(stringResource(R.string.export_inherit))
        }
        if(rule.root!="") TextButton(onClick={onRootDefault(slot,false)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-downloads")) {
            Text(stringResource(R.string.storage_reset))
        }
    }

    // Only persisted rules survive slot switches; explicit Save prevents incomplete drafts
    // from becoming future download preferences.
    var custom by rememberSaveable(slot.name,rule.custom) { mutableStateOf(rule.custom) }
    var folders by rememberSaveable(slot.name,rule.folders) { mutableStateOf(rule.folders) }
    var name by rememberSaveable(slot.name,rule.name) { mutableStateOf(rule.name) }
    var chapter by rememberSaveable(slot.name,rule.chapterName) { mutableStateOf(rule.chapterName) }
    var variablesOpen by rememberSaveable(slot.name) { mutableStateOf(false) }
    val draft=rule.copy(custom=custom,folders=folders,name=name,chapterName=chapter)
    val valid=try { draft.validate();true } catch(_: IllegalArgumentException) { false }
    CompactSettingChoice(stringResource(R.string.export_naming),custom,
        listOf(false to R.string.export_legacy,true to R.string.export_custom),enabled,
        Modifier.testTag("export-naming")) { custom=it }
    if(custom) {
        Text(stringResource(R.string.export_folders))
        OutlinedTextField(folders,{folders=it.take(2048)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().testTag("export-folders"),minLines=1)
        Text(stringResource(R.string.export_filename))
        OutlinedTextField(name,{name=it.take(512)},enabled=enabled,
            modifier=Modifier.fillMaxWidth().testTag("export-filename"),minLines=1)
        if(slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON) {
            Text(stringResource(R.string.export_chapter))
            OutlinedTextField(chapter,{chapter=it.take(512)},enabled=enabled,
                modifier=Modifier.fillMaxWidth().testTag("export-chapter"),minLines=1)
        }
        CompactSettingDisclosure(stringResource(R.string.export_variables),null,variablesOpen,
            {variablesOpen=!variablesOpen},Modifier.testTag("export-variables"))
        if(variablesOpen) {
            val descriptions=listOf(
                "author" to R.string.export_var_author,"title" to R.string.export_var_title,
                "series" to R.string.export_var_series,"series_index" to R.string.export_var_index,
                "narrator" to R.string.export_var_narrator,"publisher" to R.string.export_var_publisher,
                "year" to R.string.export_var_year,"provider" to R.string.export_var_provider,
                "chapter_number" to R.string.export_var_chapter_number,"chapter_title" to R.string.export_var_chapter_title,
                "episode_number" to R.string.export_var_episode_number,"episode_title" to R.string.export_var_episode_title)
            descriptions.forEach { (key,label)->
                Text("{"+key+"} — "+stringResource(label),style=MaterialTheme.typography.bodySmall)
            }
        }
        if(valid) {
            Text(stringResource(R.string.export_preview),style=MaterialTheme.typography.titleSmall)
            val samples=ExportRule.exampleMetadata
            fun preview(template:String,extension:String,values:Map<String,String>):String {
                val result=ExportPathTemplate.resolve(folders,template,values,extension,"Book")
                return (listOf(resolvedLabel)+result.folders+result.fileName).joinToString("/")
            }
            val mainValues=samples.filterKeys { !it.startsWith("chapter_") && !it.startsWith("episode_") }
            val ext=when(slot) { ExportSlot.AUDIO->"m4b";ExportSlot.COMIC->"cbz";else->"epub" }
            Text(preview(name,ext,mainValues),Modifier.testTag("export-preview"),style=MaterialTheme.typography.bodySmall)
            if(slot==ExportSlot.AUDIO || slot==ExportSlot.COMMON) {
                Text(preview(chapter,"mp3",samples),Modifier.testTag("export-chapter-preview"),
                    style=MaterialTheme.typography.bodySmall)
            }
        } else Text(stringResource(R.string.export_invalid),Modifier.testTag("export-invalid"),color=MaterialTheme.colorScheme.error)
    } else Text(stringResource(R.string.export_legacy_note),style=MaterialTheme.typography.bodySmall)
    if(draft!=rule) Text(stringResource(R.string.export_unsaved),style=MaterialTheme.typography.bodySmall)
    Button(enabled=enabled && valid && draft!=rule,onClick={onSave(slot,draft)},
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-save")) {
        Text(stringResource(R.string.export_save))
    }
    TextButton(enabled=enabled,onClick={
        val defaults=ExportRule(root=rule.root)
        custom=defaults.custom;folders=defaults.folders;name=defaults.name;chapter=defaults.chapterName
        onSave(slot,defaults)
    },modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("export-reset")) {
        Text(stringResource(R.string.export_reset))
    }
}
