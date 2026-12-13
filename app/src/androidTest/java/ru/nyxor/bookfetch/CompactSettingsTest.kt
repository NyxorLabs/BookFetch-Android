package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import org.junit.Assert.*
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ru.nyxor.bookfetch.provider.SearchType
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompactSettingsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun shortLandscapeNavigationShowsEveryDestinationAndKeepsSelection() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destinations = listOf(
            "SEARCH" to R.string.search, "CATALOGS" to R.string.catalogs,
            "DOWNLOADS" to R.string.downloads, "LIBRARY" to R.string.library,
            "SETTINGS" to R.string.settings
        )
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    var selected by remember { mutableStateOf("SEARCH") }
                    Box(Modifier.height(280.dp)) {
                        CompactLandscapeNavigation(selected) { selected=it }
                    }
                }
            }
        }
        for ((route, label) in destinations) {
            val node=compose.onNodeWithTag("nav-"+route)
            node.performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(context.getString(label), useUnmergedTree = true).assertIsDisplayed()
            node.performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
    }

    @Test fun compactBottomNavigationKeepsAllLabelsAtLargeFont() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destinations = listOf(
            "SEARCH" to R.string.search, "CATALOGS" to R.string.catalogs,
            "DOWNLOADS" to R.string.downloads, "LIBRARY" to R.string.library,
            "SETTINGS" to R.string.settings
        )
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    var selected by remember { mutableStateOf("SEARCH") }
                    Box(Modifier.width(320.dp)) {
                        CompactBottomNavigation(selected) { selected = it }
                    }
                }
            }
        }
        for ((route, label) in destinations) {
            compose.onNodeWithText(context.getString(label), useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("nav-" + route).assertIsDisplayed().performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
        for ((_, label) in destinations) {
            compose.onNodeWithText(context.getString(label), useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test fun compactSearchTypesExposeAllChoicesAndKeepSelectionVisible() {
        val categories = setOf(SearchType.ALL, SearchType.TEXT, SearchType.AUDIO, SearchType.COMIC,
            SearchType.SERIAL, SearchType.SERIES, SearchType.AUTHOR, SearchType.NARRATOR,
            SearchType.PERSON, SearchType.TEXT_ALL)
        var selected by mutableStateOf(SearchType.ALL)
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    Column(Modifier.width(300.dp).verticalScroll(rememberScrollState())) {
                        CompactSearchCategoryChips(categories, selected, emptyMap(), true) { selected = it }
                    }
                }
            }
        }
        compose.onNodeWithTag("multi-category-ALL").assertIsSelected()
        compose.onNodeWithTag("multi-category-AUDIO").assertIsDisplayed()
        compose.onNodeWithTag("multi-category-SERIES").assertDoesNotExist()
        compose.onNodeWithTag("search-types-toggle").performScrollTo().performClick()
        for (type in categories) {
            compose.onNodeWithTag("multi-category-" + type.name).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithTag("multi-category-SERIES").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("search-types-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("multi-category-SERIES").performScrollTo().assertIsDisplayed().assertIsSelected()
        compose.onNodeWithTag("multi-category-NARRATOR").assertDoesNotExist()
        compose.onNodeWithTag("multi-category-ALL").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("multi-category-SERIES").assertDoesNotExist()
    }

    @Test fun choicesShowOnlyCurrentValueUntilOpenedAndDisclosureKeepsActionsReachable() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val dark=context.getString(R.string.dark)
        val light=context.getString(R.string.light)
        val system=context.getString(R.string.system_default)
        compose.setContent {
            MaterialTheme {
                var choice by remember { mutableStateOf(AppTheme.SYSTEM) }
                var expanded by remember { mutableStateOf(false) }
                Column {
                    CompactSettingChoice("QA theme",choice,listOf(AppTheme.SYSTEM to R.string.system_default,
                        AppTheme.LIGHT to R.string.light,AppTheme.DARK to R.string.dark),true,
                        Modifier.testTag("qa-theme")) { choice=it }
                    CompactSettingDisclosure("QA folder","Downloads",expanded,{expanded=!expanded},
                        Modifier.testTag("qa-folder"))
                    if(expanded) Text("QA folder actions")
                }
            }
        }
        compose.onNodeWithText(system,substring=true).assertIsDisplayed()
        compose.onNodeWithText(dark).assertDoesNotExist()
        compose.onNodeWithText(light).assertDoesNotExist()
        compose.onNodeWithTag("qa-theme").performClick()
        compose.onNodeWithText(dark).performClick()
        compose.onNodeWithText(dark,substring=true).assertIsDisplayed()
        compose.onNodeWithText(light).assertDoesNotExist()
        compose.onNodeWithText("QA folder actions").assertDoesNotExist()
        compose.onNodeWithTag("qa-folder").performClick()
        compose.onNodeWithText("QA folder actions").assertIsDisplayed()
        compose.onNodeWithTag("qa-folder").performClick()
        compose.onNodeWithText("QA folder actions").assertDoesNotExist()
    }

    @Test fun groupedSettingsExposeExistingControlsAndSourceShortcuts() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        val actions=mutableListOf<String>()
        compose.setContent {
            MaterialTheme {
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    SettingsScreen(app.settings,app.downloadStorage,AppSettings(),
                        onOpenAccounts={actions.add("accounts")},onOpenSearch={actions.add("search")})
                }
            }
        }
        val sections=listOf("appearance","downloads","storage","audio","sources","about")
        for(section in sections) compose.onNodeWithTag("settings-section-"+section).assertExists()
        compose.onNodeWithTag("settings-theme").assertDoesNotExist()
        compose.onNodeWithTag("settings-folder").assertDoesNotExist()
        compose.onNodeWithTag("settings-default-profile").assertDoesNotExist()
        compose.onNodeWithTag("settings-section-appearance").performScrollTo().performClick()
        compose.onNodeWithTag("settings-theme").assertIsDisplayed()
        compose.onNodeWithTag("settings-language").assertIsDisplayed()
        compose.onNodeWithTag("settings-section-appearance").performClick()
        compose.onNodeWithTag("settings-theme").assertDoesNotExist()
        compose.onNodeWithTag("settings-section-downloads").performScrollTo().performClick()
        compose.onNodeWithTag("settings-parallel").assertExists()
        compose.onNodeWithTag("settings-section-downloads").performScrollTo().performClick()
        compose.onNodeWithTag("settings-section-storage").performScrollTo().performClick()
        compose.onNodeWithTag("settings-folder").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-folder").performClick()
        compose.onNodeWithText(app.getString(R.string.choose_folder)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.storage_probe)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-section-storage").performScrollTo().performClick()
        compose.onNodeWithTag("settings-section-audio").performScrollTo().performClick()
        compose.onNodeWithTag("settings-default-profile").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-manage-profiles").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings-section-audio").performScrollTo().performClick()
        compose.onNodeWithTag("settings-section-sources").performScrollTo().performClick()
        compose.onNodeWithTag("settings-open-accounts").performScrollTo().performClick()
        compose.onNodeWithTag("settings-open-search").performScrollTo().performClick()
        assertEquals(listOf("accounts","search"),actions)
        compose.onNodeWithTag("settings-section-sources").performScrollTo().performClick()
        compose.onNodeWithTag("settings-section-about").performScrollTo().performClick()
        compose.onNodeWithTag("settings-version").performScrollTo().assertIsDisplayed()
    }

    @Test fun settingsSectionExpandsAndFitsLargeFont() {
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,1.5f)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        SettingsSection("fixture","A long localized settings category","A long summary of its current setting",
                            Icons.Default.Settings) {
                            Text("QA section content")
                        }
                    }
                }
            }
        }
        val header=compose.onNodeWithTag("settings-section-fixture")
        header.assertIsDisplayed().performClick()
        compose.onNodeWithText("QA section content").assertIsDisplayed()
        header.performScrollTo().performClick()
        compose.onNodeWithText("QA section content").assertDoesNotExist()
    }

}
