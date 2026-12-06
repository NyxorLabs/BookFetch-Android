package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
                listOf("bookfetch-notice.txt","bookfetch-license.txt","yandex-book-api.txt")
                    .joinToString("\n\n") { name ->
                        context.assets.open("licenses/"+name).bufferedReader().use { it.readText() }
                    }
            }.getOrNull()
        }
        AlertDialog(onDismissRequest={open=false},title={Text(stringResource(R.string.project_license))},
            text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(content ?: stringResource(R.string.project_license_unavailable),
                    style=MaterialTheme.typography.bodySmall)
            }},confirmButton={TextButton(onClick={open=false}){Text("OK")}})
    }
}
