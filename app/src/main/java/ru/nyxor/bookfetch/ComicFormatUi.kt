package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun ComicFormatPicker(value: ComicFormat, enabled: Boolean = true, onChange: (ComicFormat)->Unit) {
    Text(stringResource(R.string.comic_format),style=MaterialTheme.typography.titleSmall)
    Row(Modifier.fillMaxWidth().selectableGroup()) {
        for(format in ComicFormat.entries) {
            Row(Modifier.weight(1f).heightIn(min=48.dp)
                .selectable(selected=value==format,enabled=enabled,role=Role.RadioButton,onClick={onChange(format)}),
                verticalAlignment=Alignment.CenterVertically) {
                RadioButton(selected=value==format,onClick=null,enabled=enabled)
                Spacer(Modifier.width(8.dp))
                Text(format.label)
            }
        }
    }
    Text(stringResource(if(value==ComicFormat.PDF) R.string.comic_pdf_note else R.string.comic_cbz_note),
        style=MaterialTheme.typography.bodySmall)
}

internal fun comicFormatLabel(job: DownloadJobEntity): String =
    if(job.comicFormat=="pdf") "PDF" else "CBZ"

internal fun comicSavedLabel(job: DownloadJobEntity): Int =
    if(job.comicFormat=="pdf") R.string.comic_pdf_saved else R.string.cbz_saved
