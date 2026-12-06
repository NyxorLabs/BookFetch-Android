package ru.nyxor.bookfetch

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun LameNoticeSection() {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Text(stringResource(R.string.lame_notice),style=MaterialTheme.typography.bodySmall)
    CompactSettingDisclosure(stringResource(R.string.lame_license),null,
        expanded=open,onToggle={open=true})
    if(open) {
        val content = remember {
            runCatching {
                listOf("SOURCE.txt","LICENSE","COPYING").joinToString("\n\n") { name ->
                    context.assets.open("licenses/lame/"+name).bufferedReader().use { it.readText() }
                }
            }.getOrNull()
        }
        AlertDialog(onDismissRequest={open=false},title={Text(stringResource(R.string.lame_license))},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lame_notice),style=MaterialTheme.typography.bodySmall)
                Text(content ?: stringResource(R.string.lame_notice_unavailable),style=MaterialTheme.typography.bodySmall)
            }},
            confirmButton={TextButton(onClick={open=false}){Text("OK")}},
            dismissButton={TextButton(onClick={
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://lame.sourceforge.io/"))) }
            }){Text(stringResource(R.string.lame_source_link))}})
    }
}
