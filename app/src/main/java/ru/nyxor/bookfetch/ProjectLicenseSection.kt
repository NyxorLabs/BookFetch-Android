package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun ProjectLicenseSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    CompactSettingDisclosure(stringResource(R.string.project_license),null,
        expanded=open,onToggle={open=true})
    if(open) {
        val content = remember {
            runCatching {
                (listOf("bookfetch-notice.txt","bookfetch-license.txt","yandex-book-api.txt") +
                    if (BuildConfig.MP3_NATIVE) listOf("THIRD_PARTY_NOTICES.txt") else emptyList())
                    .joinToString("\n\n") { name ->
                        context.assets.open("licenses/"+name).bufferedReader().use { it.readText() }
                    }
            }.getOrNull()
        }
        val fallback = stringResource(R.string.project_license_unavailable)
        val paragraphs = remember(content,fallback) {
            (content ?: fallback).split("\n\n").flatMap { it.chunked(4000) }
        }
        AlertDialog(onDismissRequest={open=false},title={Text(stringResource(R.string.project_license))},
            text={LazyColumn(Modifier.heightIn(max=420.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                items(paragraphs) { paragraph ->
                    Text(paragraph,style=MaterialTheme.typography.bodySmall)
                }
            }},confirmButton={TextButton(onClick={open=false}){Text("OK")}})
    }
}
