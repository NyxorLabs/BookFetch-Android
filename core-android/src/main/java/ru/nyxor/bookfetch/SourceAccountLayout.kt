package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.core.android.R

/** Common layout only: no provider-specific credentials or account state. */
@Composable
fun SourceAccountAdvanced(content: @Composable ()->Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state=stringResource(if(expanded) R.string.source_account_expanded else R.string.source_account_collapsed)
    HorizontalDivider()
    Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
        .testTag("source-account-advanced").semantics { stateDescription=state }
        .clickable(role=Role.Button) { expanded=!expanded },
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.source_account_advanced),Modifier.weight(1f),
            style=MaterialTheme.typography.titleMedium)
        Text(if(expanded) "⌃" else "⌄",style=MaterialTheme.typography.titleLarge)
    }
    if(expanded) Column(Modifier.fillMaxWidth().testTag("source-account-advanced-content"),
        verticalArrangement=Arrangement.spacedBy(6.dp)) { content() }
}

@Composable
fun SourceAccountLibrary(enabled: Boolean,onClick: ()->Unit) {
    Button(onClick=onClick,enabled=enabled,
        modifier=Modifier.fillMaxWidth().heightIn(min=48.dp).testTag("source-account-library")) {
        Text(stringResource(R.string.source_account_library))
    }
}

@Composable
fun SourceAccountActions(enabled: Boolean,onSwitch: ()->Unit,onDisconnect: ()->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack=maxWidth<320.dp || LocalDensity.current.fontScale>=1.3f
        if(stack) Column(Modifier.fillMaxWidth()) {
            SourceAccountAction(stringResource(R.string.source_account_switch),"source-account-switch",enabled,onSwitch,Modifier.fillMaxWidth())
            SourceAccountAction(stringResource(R.string.source_account_disconnect),"source-account-disconnect",enabled,onDisconnect,Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            SourceAccountAction(stringResource(R.string.source_account_switch),"source-account-switch",enabled,onSwitch,Modifier.weight(1f))
            SourceAccountAction(stringResource(R.string.source_account_disconnect),"source-account-disconnect",enabled,onDisconnect,Modifier.weight(1f))
        }
    }
}

@Composable
fun SourceAccountAction(label: String,tag: String,enabled: Boolean,onClick: ()->Unit,
    modifier: Modifier=Modifier.fillMaxWidth()) {
    TextButton(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=48.dp).testTag(tag),
        contentPadding=PaddingValues(horizontal=8.dp,vertical=8.dp)) { Text(label) }
}
