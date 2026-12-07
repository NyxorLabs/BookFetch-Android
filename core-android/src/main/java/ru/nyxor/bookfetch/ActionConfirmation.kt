package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ru.nyxor.bookfetch.core.android.R

/** Explicit confirmation only; back/outside/dismiss cannot invoke the action. */
@Composable
fun DestructiveConfirmation(title: String,message: String,confirmLabel: String,
    enabled: Boolean,onDismiss: ()->Unit,onConfirm: ()->Unit,
    detail: @Composable ()->Unit={}) {
    AlertDialog(
        onDismissRequest=onDismiss,
        title={Text(title)},
        text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(message)
                detail()
            }
        },
        confirmButton={
            TextButton(enabled=enabled,onClick=onConfirm,modifier=Modifier.testTag("destructive-confirm")) {
                Text(confirmLabel,color=if(enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton={
            TextButton(onClick=onDismiss,modifier=Modifier.testTag("destructive-dismiss")) {
                Text(stringResource(R.string.action_keep))
            }
        }
    )
}

@Composable
fun DownloadConfirmationIdentity(title: String,kind: Int,format: String?,authors: List<String> = emptyList()) {
    Text(title,style=MaterialTheme.typography.titleMedium)
    if(authors.isNotEmpty()) Text(authors.joinToString(", "),style=MaterialTheme.typography.bodySmall)
    Text(listOfNotNull(stringResource(kind),format).joinToString(" · "),style=MaterialTheme.typography.bodySmall)
}
