package ru.nyxor.bookfetch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** One full-width target, at least 48 dp. Long labels can wrap without clipping. */
@Composable
internal fun CompactSettingMenu(title: String,value: String,enabled: Boolean,
    modifier: Modifier=Modifier,options: @Composable ColumnScope.(() -> Unit)->Unit) {
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if(!enabled) open=false }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val menuWidth=minOf(maxWidth,280.dp)
        CompactSettingRow(title,value,enabled=enabled,expanded=open,inline=true,
            onClick={open=true},modifier=modifier)
        // The entire row remains clickable, but the popup is anchored to its
        // trailing value/arrow, not to the start of the full-width row.
        Box(Modifier.align(Alignment.BottomEnd).width(menuWidth).height(1.dp)) {
            DropdownMenu(expanded=open && enabled,onDismissRequest={open=false},
                modifier=Modifier.width(menuWidth)) {
                options { open=false }
            }
        }
    }
}

@Composable
internal fun <T> CompactSettingChoice(title: String,selected: T,choices: List<Pair<T,Int>>,enabled: Boolean,
    modifier: Modifier=Modifier,onSelect: (T)->Unit) {
    val selectedLabel=choices.firstOrNull { it.first==selected }?.second
    CompactSettingMenu(title,selectedLabel?.let { stringResource(it) } ?: stringResource(R.string.system_default),enabled,modifier) { close ->
        choices.forEach { (value,label) ->
            DropdownMenuItem(text={Text(stringResource(label))},
                trailingIcon={if(value==selected) Icon(Icons.Default.Check,
                    contentDescription=stringResource(R.string.audio_profile_selected))},
                onClick={close();if(value!=selected) onSelect(value)})
        }
    }
}

@Composable
internal fun CompactSettingDisclosure(title: String,value: String?,expanded: Boolean,
    onToggle: ()->Unit,modifier: Modifier=Modifier) {
    CompactSettingRow(title,value,enabled=true,expanded=expanded,inline=false,
        onClick=onToggle,modifier=modifier)
}

@Composable
private fun CompactSettingRow(title: String,value: String?,enabled: Boolean,expanded: Boolean,
    inline: Boolean,onClick: ()->Unit,modifier: Modifier=Modifier) {
    val state=stringResource(if(expanded) R.string.settings_expanded else R.string.settings_collapsed)
    Row(modifier.fillMaxWidth().heightIn(min=48.dp)
        .semantics { stateDescription=state }
        .clickable(enabled=enabled,role=Role.Button,onClick=onClick)
        .padding(vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        val color=MaterialTheme.colorScheme.onSurface.copy(alpha=if(enabled) 1f else 0.38f)
        val secondary=MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha=if(enabled) 1f else 0.38f)
        if(inline && value!=null) {
            Text(title,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium,color=color)
            Text(value,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodySmall,
                color=secondary,textAlign=androidx.compose.ui.text.style.TextAlign.End)
        } else {
            Column(Modifier.weight(1f)) {
                Text(title,style=MaterialTheme.typography.bodyMedium,color=color)
                if(value!=null) Text(value,style=MaterialTheme.typography.bodySmall,color=secondary)
            }
        }
        Icon(Icons.Default.ArrowDropDown,contentDescription=null,
            modifier=Modifier.graphicsLayer { rotationZ=if(expanded) 180f else 0f },tint=secondary)
    }
}


/** Settings groups are independent, saveable disclosures. No setting is
 * changed by opening or closing a group. */
@Composable
internal fun SettingsSection(id: String,title: String,summary: String,icon: ImageVector,
    content: @Composable ColumnScope.()->Unit) {
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val state=stringResource(if(expanded) R.string.settings_expanded else R.string.settings_collapsed)
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min=64.dp)
                .testTag("settings-section-"+id).semantics { stateDescription=state }
                .clickable(role=Role.Button,onClick={expanded=!expanded})
                .padding(horizontal=12.dp,vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                Icon(icon,contentDescription=null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(24.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                    Text(title,style=MaterialTheme.typography.titleMedium)
                    Text(summary,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.ArrowDropDown,contentDescription=null,
                    modifier=Modifier.graphicsLayer { rotationZ=if(expanded) 180f else 0f },
                    tint=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(expanded) {
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp),content=content)
            }
        }
    }
}
