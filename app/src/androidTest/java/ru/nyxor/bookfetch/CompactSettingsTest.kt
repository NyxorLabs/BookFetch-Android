package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompactSettingsTest {
    @get:Rule val compose=createComposeRule()

    @Test fun shortLandscapeNavigationShowsEveryDestinationAndKeepsSelection() {
        compose.setContent {
            MaterialTheme {
                var selected by remember { mutableStateOf("SEARCH") }
                Box(Modifier.height(280.dp)) {
                    CompactLandscapeNavigation(selected) { selected=it }
                }
            }
        }
        for(route in listOf("SEARCH","CATALOGS","DOWNLOADS","LIBRARY","SETTINGS")) {
            val node=compose.onNodeWithTag("nav-"+route)
            node.assertIsDisplayed().performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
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
}
