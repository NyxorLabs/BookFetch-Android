package ru.nyxor.bookfetch

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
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
    var sharing by remember(job.id,job.outputUri) { mutableStateOf(false) }
    suspend fun dispatch(member: SavedBookMember,share: Boolean) {
        if(!SavedBookAccess.verify(context,member)) {
            error=R.string.saved_unavailable
            return
        }
        try {
            context.startActivity(if(share) SavedBookAccess.shareIntent(member) else SavedBookAccess.viewIntent(member))
        } catch(_: ActivityNotFoundException) {
            error=if(share) R.string.saved_no_share_app else R.string.saved_no_app
        } catch(_: Exception) { error=R.string.saved_unavailable }
    }
    fun select(share: Boolean) {
        if(busy) return
        busy=true
        error=null
        sharing=share
        scope.launch {
            try {
                val result=SavedBookAccess.inspect(context,job)
                when {
                    result.files.isEmpty() -> error=R.string.saved_unavailable
                    result.files.size==1 && !result.missing -> dispatch(result.files.single(),share)
                    else -> members=result
                }
            } catch(e: CancellationException) { throw e }
            catch(_: Exception) { error=R.string.saved_unavailable }
            finally { busy=false }
        }
    }
    if(!job.outputUri.isNullOrBlank()) {
        SavedActionButtons(
            openLabel=stringResource(if(busy && !sharing) R.string.saved_loading else R.string.saved_open),
            shareLabel=stringResource(if(busy && sharing) R.string.saved_loading else R.string.saved_share),
            enabled=!busy,onOpen={select(false)},onShare={select(true)})
    } else Text(stringResource(R.string.queue_delete_no_file),style=MaterialTheme.typography.bodySmall)
    if(members==null) error?.let { Text(stringResource(it),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall) }
    members?.let { result ->
        AlertDialog(onDismissRequest={if(!busy){members=null;error=null}},
            title={Text(job.title)},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if(sharing) R.string.saved_share_note else R.string.saved_audio_note))
                    if(result.missing) Text(stringResource(R.string.saved_some_missing),color=MaterialTheme.colorScheme.error)
                    error?.let { Text(stringResource(it),color=MaterialTheme.colorScheme.error) }
                    LazyColumn(Modifier.heightIn(max=320.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        items(result.files,key={it.uri.toString()}) { member ->
                            OutlinedButton(enabled=!busy,modifier=Modifier.fillMaxWidth(),onClick={
                                if(!busy) {
                                    busy=true;error=null
                                    scope.launch {
                                        try { dispatch(member,sharing) }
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

/** Compact visual actions with full touch targets. At accessibility sizes
 * keep complete visible labels instead of relying on an icon or shrinking text. */
@Composable
internal fun SavedActionButtons(openLabel: String,shareLabel: String,enabled: Boolean,
    onOpen: ()->Unit,onShare: ()->Unit) {
    val density=LocalDensity.current
    val style=MaterialTheme.typography.labelLarge
    val measurer=rememberTextMeasurer()
    val openWidth=with(density) { measurer.measure(openLabel,style=style,softWrap=false,density=density).size.width.toDp() }+24.dp
    // While checking a file keep the progress label visible, even for Share.
    val shareWidth=if(enabled) 48.dp else maxOf(48.dp,with(density) {
        measurer.measure(shareLabel,style=style,softWrap=false,density=density).size.width.toDp()
    }+24.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("saved-actions")) {
        val stacked=density.fontScale>=1.8f || maxWidth<maxOf(58.dp,openWidth)+maxOf(if(enabled) 48.dp else 58.dp,shareWidth)+4.dp
        if(stacked) {
            // Reserve real paragraph height at the current width and font scale.
            // A 48 dp touch target alone does not guarantee room for large text.
            val textWidth=with(density) { (maxWidth-24.dp).coerceAtLeast(1.dp).roundToPx() }
            val minHeight=with(density) {
                val height=listOf(openLabel,shareLabel).maxOf {
                    measurer.measure(it,style=style,density=density,
                        constraints=Constraints(maxWidth=textWidth)).size.height
                }
                maxOf(48.dp,height.toDp()+24.dp)
            }
            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                SavedActionButton(openLabel,enabled,onOpen,Modifier.fillMaxWidth().heightIn(min=minHeight),
                    "saved-action-open",fullWidthLabel=true)
                SavedActionButton(shareLabel,enabled,onShare,Modifier.fillMaxWidth().heightIn(min=minHeight),
                    "saved-action-share",fullWidthLabel=true)
            }
        } else {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp,androidx.compose.ui.Alignment.End),
                verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                SavedActionButton(openLabel,enabled,onOpen,Modifier,"saved-action-open")
                if(enabled) IconButton(onClick=onShare,modifier=Modifier.size(48.dp).testTag("saved-action-share")) {
                    Icon(Icons.Default.Share,contentDescription=shareLabel,modifier=Modifier.size(20.dp),
                        tint=MaterialTheme.colorScheme.primary)
                } else SavedActionButton(shareLabel,false,onShare,Modifier,"saved-action-share")
            }
        }
    }
}

@Composable
private fun SavedActionButton(label: String,enabled: Boolean,onClick: ()->Unit,
    modifier: Modifier,tag: String,fullWidthLabel: Boolean=false) {
    TextButton(enabled=enabled,onClick=onClick,
        modifier=modifier.heightIn(min=48.dp).widthIn(min=48.dp).testTag(tag),
        contentPadding=PaddingValues(horizontal=12.dp,vertical=6.dp)) {
        Text(label,modifier=if(fullWidthLabel) Modifier.fillMaxWidth() else Modifier,
            style=MaterialTheme.typography.labelLarge,textAlign=TextAlign.Center)
    }
}
