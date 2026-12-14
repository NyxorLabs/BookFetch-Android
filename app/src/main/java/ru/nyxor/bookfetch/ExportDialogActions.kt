package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** One bounded footer in AlertDialog's action slot. The body scrolls
 * independently; long localized actions are not forced into half-width cells. */
@Composable
internal fun ExportDialogActions(confirmLabel: String?,onConfirm: ()->Unit,onDismiss: ()->Unit,
    confirmEnabled: Boolean=true,dismissEnabled: Boolean=true,
    confirmTag: String="export-confirm",dismissTag: String="export-dismiss") {
    val dismissLabel=stringResource(R.string.search_cancel_action)
    val density=LocalDensity.current
    val style=MaterialTheme.typography.labelLarge
    val measurer=rememberTextMeasurer()
    val required=with(density) {
        maxOf(measurer.measure(dismissLabel,style=style,softWrap=false).size.width,
            measurer.measure(confirmLabel.orEmpty(),style=style,softWrap=false).size.width).toDp()
    }+36.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack=density.fontScale>=1.8f || maxWidth<required*2+8.dp
        if(confirmLabel==null) {
            ExportActionButton(dismissLabel,dismissEnabled,onDismiss,Modifier.fillMaxWidth(),dismissTag)
        } else if(stack) {
            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                ExportActionButton(confirmLabel,confirmEnabled,onConfirm,Modifier.fillMaxWidth(),confirmTag)
                ExportActionButton(dismissLabel,dismissEnabled,onDismiss,Modifier.fillMaxWidth(),dismissTag)
            }
        } else {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                ExportActionButton(dismissLabel,dismissEnabled,onDismiss,Modifier.weight(1f),dismissTag)
                ExportActionButton(confirmLabel,confirmEnabled,onConfirm,Modifier.weight(1f),confirmTag)
            }
        }
    }
}

@Composable
private fun ExportActionButton(label: String,enabled: Boolean,onClick: ()->Unit,modifier: Modifier,tag: String) {
    TextButton(onClick=onClick,enabled=enabled,modifier=modifier.heightIn(min=48.dp).testTag(tag),
        contentPadding=PaddingValues(horizontal=12.dp,vertical=8.dp)) {
        Text(label,Modifier.fillMaxWidth(),textAlign=TextAlign.Center)
    }
}
