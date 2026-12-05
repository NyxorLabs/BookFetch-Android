package ru.nyxor.bookfetch

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun SavedBookActions(job: DownloadJobEntity) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember(job.id,job.outputUri) { mutableStateOf(false) }
    var error by remember(job.id,job.outputUri) { mutableStateOf<Int?>(null) }
    var members by remember(job.id,job.outputUri) { mutableStateOf<SavedBookMembers?>(null) }
    suspend fun open(member: SavedBookMember) {
        if(!SavedBookAccess.verify(context,member)) {
            error=R.string.saved_unavailable
            return
        }
        try { context.startActivity(SavedBookAccess.viewIntent(member)) }
        catch(_: ActivityNotFoundException) { error=R.string.saved_no_app }
        catch(_: Exception) { error=R.string.saved_unavailable }
    }
    if(!job.outputUri.isNullOrBlank()) {
        OutlinedButton(enabled=!busy,onClick={
            if(!busy) {
                busy=true
                error=null
                scope.launch {
                    try {
                        val result=SavedBookAccess.inspect(context,job)
                        when {
                            result.files.isEmpty() -> error=R.string.saved_unavailable
                            result.files.size==1 && !result.missing -> open(result.files.single())
                            else -> members=result
                        }
                    } catch(e: CancellationException) { throw e }
                    catch(_: Exception) { error=R.string.saved_unavailable }
                    finally { busy=false }
                }
            }
        },modifier=Modifier.fillMaxWidth()) { Text(stringResource(if(busy) R.string.saved_loading else R.string.saved_open)) }
    } else Text(stringResource(R.string.queue_delete_no_file),style=MaterialTheme.typography.bodySmall)
    if(members==null) error?.let { Text(stringResource(it),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
    members?.let { result ->
        AlertDialog(onDismissRequest={if(!busy){members=null;error=null}},
            title={Text(job.title)},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.saved_audio_note))
                    if(result.missing) Text(stringResource(R.string.saved_some_missing),color=MaterialTheme.colorScheme.error)
                    error?.let { Text(stringResource(it),color=MaterialTheme.colorScheme.error) }
                    LazyColumn(Modifier.heightIn(max=320.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        items(result.files,key={it.uri.toString()}) { member ->
                            OutlinedButton(enabled=!busy,modifier=Modifier.fillMaxWidth(),onClick={
                                if(!busy) {
                                    busy=true;error=null
                                    scope.launch {
                                        try { open(member) }
                                        finally { busy=false }
                                    }
                                }
                            }) { Text(member.name) }
                        }
                    }
                }
            },
            confirmButton={TextButton(enabled=!busy,onClick={members=null;error=null}) {
                Text(stringResource(R.string.serial_close))
            }})
    }
}
