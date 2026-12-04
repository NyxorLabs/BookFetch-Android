package ru.nyxor.bookfetch

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme())
                darkColorScheme(primary = Color(0xFFC9B5FF))
            else lightColorScheme(primary = Color(0xFF5635B5))) {
                BookFetchApp()
            }
        }
    }
}

private enum class Page(val title: Int, val icon: ImageVector, val message: Int) {
    SEARCH(R.string.search, Icons.Default.Search, R.string.search_empty),
    CATALOGS(R.string.catalogs, Icons.Default.List, R.string.catalogs_empty),
    DOWNLOADS(R.string.downloads, Icons.Default.KeyboardArrowDown, R.string.downloads_empty),
    LIBRARY(R.string.library, Icons.Default.Favorite, R.string.library_empty),
    SETTINGS(R.string.settings, Icons.Default.Settings, R.string.settings_empty)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookFetchApp() {
    var selected by rememberSaveable { mutableStateOf(Page.SEARCH.name) }
    var query by rememberSaveable { mutableStateOf("") }
    val page = Page.valueOf(selected)
    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
        bottomBar = {
            NavigationBar {
                Page.entries.forEach { item ->
                    NavigationBarItem(
                        selected = page == item,
                        onClick = { selected = item.name },
                        icon = { Icon(item.icon, contentDescription = null) },
                        label = { Text(stringResource(item.title), maxLines = 1) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(stringResource(page.title), style = MaterialTheme.typography.headlineSmall)
            if (page == Page.SEARCH) {
                OutlinedTextField(value = query, onValueChange = { query = it },
                    label = { Text(stringResource(R.string.search_hint)) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
            Text(stringResource(page.message))
            if (page == Page.SETTINGS) Text(stringResource(R.string.version, BuildConfig.VERSION_NAME))
        }
    }
}
