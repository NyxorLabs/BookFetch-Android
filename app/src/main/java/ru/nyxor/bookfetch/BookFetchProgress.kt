package ru.nyxor.bookfetch

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Standard determinate progress semantics and theme colors, without a
 * detached end-of-track marker or a gap at the current progress boundary. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookFetchProgress(progress: () -> Float, modifier: Modifier = Modifier) {
    LinearProgressIndicator(progress=progress,modifier=modifier,gapSize=0.dp,drawStopIndicator={})
}
