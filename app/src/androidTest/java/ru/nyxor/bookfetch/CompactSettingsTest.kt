package ru.nyxor.bookfetch

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.text.TextLayoutResult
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
import ru.nyxor.bookfetch.provider.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompactSettingsTest {
    @get:Rule val compose=createComposeRule()

    private fun assertFullLabel(label: String, singleLine: Boolean = true) {
        val node = compose.onNodeWithText(label, useUnmergedTree = true)
        node.assertIsDisplayed()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(action(layouts))
            assertTrue(layouts.isNotEmpty())
            layouts.forEach {
                val details = "$label; layout=${it.size}; constraints=${it.layoutInput.constraints}; " +
                    "font=${it.layoutInput.style.fontSize}; scale=${it.layoutInput.density.fontScale}; " +
                    "lines=${it.lineCount}; overflowWidth=${it.didOverflowWidth}; overflowHeight=${it.didOverflowHeight}"
                assertFalse("Label overflows: " + details, it.hasVisualOverflow)
                if (singleLine) assertEquals("Label splits: " + details, 1, it.lineCount)
                assertTrue("Label is vertically clipped: " + label,
                    bounds.height >= it.size.height - 1f)
            }
        }
    }

    @Test fun sourceAdvancedStartsCollapsedAndLargeActionsRemainReachable() {
        var switched=0
        var disconnected=0
        var library=0
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                    Column(Modifier.width(300.dp).height(600.dp).verticalScroll(rememberScrollState())) {
                        SourceAccountLibrary(true){library++}
                        SourceAccountActions(true,{switched++},{disconnected++})
                        SourceAccountAdvanced { Text("Fixture diagnostics",Modifier.testTag("fixture-diagnostics")) }
                    }
                }
            }
        }
        compose.onNodeWithTag("fixture-diagnostics").assertDoesNotExist()
        for(tag in listOf("source-account-library","source-account-switch","source-account-disconnect","source-account-advanced")) {
            val node=compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            val bounds=node.getUnclippedBoundsInRoot()
            assertTrue("Target height: "+tag,(bounds.bottom-bounds.top).value>=47.5f)
            assertTrue("Target width: "+tag,(bounds.right-bounds.left).value>=47.5f)
            node.performClick()
        }
        compose.onNodeWithTag("fixture-diagnostics").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("source-account-advanced").performScrollTo().performClick()
        compose.onNodeWithTag("fixture-diagnostics").assertDoesNotExist()
        compose.runOnIdle { assertEquals(1,library);assertEquals(1,switched);assertEquals(1,disconnected) }
    }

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
            assertFullLabel(context.getString(label))
            node.performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
    }

    @Test fun shortWindowPreservesContentAndTabSemanticsAtDoubleFont() {
        val app=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        var dark by mutableStateOf(false)
        var widthDp by mutableStateOf(520)
        var pixelsPerDp=1f
        compose.setContent {
            MaterialTheme(colorScheme=if(dark) darkColorScheme() else lightColorScheme()) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    // A fixed 1 px/dp would silently clamp a 520 dp fixture on smaller AVDs.
                    val scale=minOf(1f,constraints.maxWidth.toFloat()/widthDp,constraints.maxHeight/280f)
                    SideEffect { pixelsPerDp=scale }
                    CompositionLocalProvider(LocalDensity provides Density(scale,2f)) {
                        Box(Modifier.width(widthDp.dp).height(280.dp).testTag("fixture-window")) {
                            BookFetchApp(app,AppSettings(),false,{},app.downloadQueue,{})
                        }
                    }
                }
            }
        }
        for(width in listOf(520,320)) for(mode in listOf(false,true)) {
            compose.runOnIdle { dark=mode; widthDp=width }
            val frame=compose.onNodeWithTag("fixture-window").fetchSemanticsNode().boundsInRoot
            val scale=pixelsPerDp
            assertEquals(width.toFloat(),frame.width/scale,1.5f)
            assertEquals(280f,frame.height/scale,1.5f)
            for(route in listOf("SEARCH","CATALOGS","DOWNLOADS","LIBRARY","SETTINGS")) {
                val node=compose.onNodeWithTag("nav-"+route).performScrollTo().assertIsDisplayed()
                node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role,Role.Tab))
                    .assertHasClickAction()
                val bounds=node.fetchSemanticsNode().boundsInRoot
                assertTrue("Small tab $route at $width dp: $bounds",bounds.height>=48f*scale-1f && bounds.width>=48f*scale-1f)
                assertTrue("Missing label "+route,node.fetchSemanticsNode().config[SemanticsProperties.Text]
                    .single().text.isNotBlank())
            }
            compose.onNodeWithTag("nav-SETTINGS").performScrollTo().performClick().assertIsSelected()
            val content=compose.onNodeWithTag("route-SETTINGS").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val tab=compose.onNodeWithTag("nav-SETTINGS").fetchSemanticsNode().boundsInRoot
            val detail="width=$width frame=$frame scale=$scale settings=$content tab=$tab"
            assertTrue(detail,content.width>=260f*scale-1f && content.height>=120f*scale-1f)
            if(width==520) assertTrue(detail,tab.right<=content.left || tab.left>=content.right)
            else assertTrue(detail,tab.top>=content.bottom)
        }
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
            assertFullLabel(context.getString(label))
            compose.onNodeWithTag("nav-" + route).assertIsDisplayed().performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
        for ((_, label) in destinations) {
            assertFullLabel(context.getString(label))
        }
    }

    @Test fun extremeFontNavigationKeepsFullLabelsAndReachableDestinations() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destinations = listOf(
            "SEARCH" to R.string.search, "CATALOGS" to R.string.catalogs,
            "DOWNLOADS" to R.string.downloads, "LIBRARY" to R.string.library,
            "SETTINGS" to R.string.settings
        )
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2.0f)) {
                    var selected by remember { mutableStateOf("SEARCH") }
                    Box(Modifier.width(300.dp).height(600.dp)) {
                        Scaffold(bottomBar = { CompactBottomNavigation(selected) { selected = it } }) { padding ->
                            Box(Modifier.fillMaxSize().padding(padding)) { Text("QA content") }
                        }
                    }
                }
            }
        }
        // All labels must be fully visible without first scrolling the navigation.
        for ((route, label) in destinations) {
            assertFullLabel(context.getString(label))
            compose.onNodeWithTag("nav-" + route).assertIsDisplayed().performClick().assertIsSelected()
        }
        compose.onNodeWithTag("nav-SEARCH").assertIsNotSelected()
        compose.onNodeWithText("QA content").assertIsDisplayed()
    }

    @Test fun narrowExtremeFontSettingsKeepCaptionsWhole() {
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 2.0f)) {
                    Column(Modifier.width(276.dp).verticalScroll(rememberScrollState())) {
                        SettingsSection("fixture", "Оформление", "System default", Icons.Default.Settings) {
                            CompactSettingChoice("Appearance", "system",
                                listOf("system" to R.string.system_default, "dark" to R.string.dark), true,
                                Modifier.testTag("qa-appearance")) {}
                            CompactSettingChoice("Оформление", "system",
                                listOf("system" to R.string.system_default), true,
                                Modifier.testTag("qa-russian")) {}
                        }
                    }
                }
            }
        }
        assertFullLabel("Оформление")
        compose.onNodeWithTag("settings-section-fixture").performClick()
        compose.onNodeWithTag("qa-appearance").performScrollTo().assertIsDisplayed()
        assertFullLabel("Appearance")
        compose.onNodeWithTag("qa-russian").performScrollTo().assertIsDisplayed()
        val captions = compose.onAllNodesWithText("Оформление", useUnmergedTree = true)
        captions.assertCountEquals(2)
        captions[1].performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(action(layouts))
                assertTrue(layouts.isNotEmpty())
                layouts.forEach { assertFalse(it.hasVisualOverflow); assertEquals(1, it.lineCount) }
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
        val app=InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithTag("search-types-toggle").performScrollTo()
            .assertTextContains(app.getString(R.string.search_types_all))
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

    @Test fun sharedCardKeepsEditionIdentityAndSeparateQuickActionAtLargeFont() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
        val provider = object : BookProvider {
            override val id = "fixture"
            override val downloadKinds = setOf(BookKind.AUDIO)
            override fun displayName(language: String) = "Fixture"
            override suspend fun search(query: String, cursor: String?): SearchPage =
                error("Unexpected search")
            override suspend fun acquisitions(bookId: String): List<Acquisition> =
                error("Unexpected acquisition")
        }
        val book = BookReference(provider.id, "edition-1",
            "A long title with a distinct edition", authors = listOf("Fixture author"),
            kind = BookKind.AUDIO, narrators = listOf("Fixture narrator"),
            metadata = BookMetadata(ratingAverage = 4.5))
        val person = BookReference(provider.id, "person-1", "Fixture person", kind = BookKind.PERSON,
            personRoles = setOf(PersonRole.AUTHOR))
        var opened = 0
        var quick = 0
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                    Column(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        CompactSearchBookCard(provider, book, app.coverLoader, "en",
                            duplicateEdition = true, queued = false, adding = false, message = null,
                            modifier = Modifier.testTag("qa-card"), onQuickAction = { quick++ }) { opened++ }
                        CompactSearchBookCard(provider, person, app.coverLoader, "en",
                            duplicateEdition = false, queued = false, adding = false, message = null,
                            modifier = Modifier.testTag("qa-person")) {}
                    }
                }
            }
        }
        compose.onNodeWithTag("book-artwork-" + unifiedBookKey(book), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(book.title, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Fixture · " + app.getString(R.string.kind_audio), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.edition_identifier, book.id), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.book_card_rating_only, 4.5), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.book_details_rating, 4.5, 0), useUnmergedTree = true)
            .assertDoesNotExist()
        val quickButton = compose.onNodeWithTag("book-quick-" + unifiedBookKey(book))
        quickButton.performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, quick); assertEquals(0, opened) }
        compose.onNodeWithTag("qa-card").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(1, quick); assertEquals(1, opened) }
        compose.onNodeWithTag("qa-person").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("book-quick-" + unifiedBookKey(person)).assertDoesNotExist()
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

    @Test fun exportSettingsShowCommonOrThreeCardsWithoutOpeningEditor() {
        var picked:ExportSlot?=null
        compose.setContent {
            MaterialTheme {
                var prefs by remember { mutableStateOf(ExportPreferences()) }
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    ExportSettingsEditor(prefs,null,"Downloads",true,
                        onSeparate={prefs=prefs.copy(separate=it)},onSave={_,_->},
                        onRootDefault={_,_->},onPickRoot={picked=it},folderLabel={it},hasAccess={true})
                }
            }
        }
        compose.onNodeWithTag("export-card-COMMON").assertExists()
        compose.onNodeWithTag("export-card-AUDIO").assertDoesNotExist()
        compose.onNodeWithTag("export-folders").assertDoesNotExist()
        compose.onNodeWithTag("export-mode").performScrollTo().performClick()
        compose.onNodeWithTag("export-card-COMMON").assertDoesNotExist()
        for(slot in listOf("BOOK","AUDIO","COMIC")) compose.onNodeWithTag("export-card-"+slot).assertExists()
        compose.onNodeWithTag("export-slot-AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("export-root-AUDIO").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("export-folders").assertDoesNotExist()
        compose.onNodeWithTag("export-edit-AUDIO").performScrollTo().performClick()
        compose.onNodeWithTag("export-naming").performScrollTo().performClick()
        compose.onNodeWithTag("export-chapter").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("export-variables").assertExists()
        compose.runOnIdle { assertNull(picked) }
    }

    @Test fun exportTagPickerAddsToCorrectFieldAndKeepsChapterTagsScoped() {
        var saved:ExportRule?=null
        compose.setContent {
            MaterialTheme {
                var prefs by remember { mutableStateOf(ExportPreferences(common=ExportRule(custom=true))) }
                Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                    ExportSettingsEditor(prefs,null,"Downloads",true,
                        onSeparate={prefs=prefs.copy(separate=it)},
                        onSave={_,rule->saved=rule;prefs=prefs.copy(common=rule)},
                        onRootDefault={_,_->},onPickRoot={},folderLabel={it},hasAccess={true})
                }
            }
        }
        compose.onNodeWithTag("export-slot-COMMON").performScrollTo().performClick()
        compose.onNodeWithTag("export-edit-COMMON").performScrollTo().performClick()
        compose.onNodeWithTag("export-add-tag-folders").performScrollTo().performClick()
        compose.onNodeWithTag("export-tag-chapter_number").assertDoesNotExist()
        compose.onNodeWithTag("export-tag-author").performScrollTo().performClick()
        compose.onNodeWithTag("export-add-tag-folders").performScrollTo().performClick()
        compose.onNodeWithTag("export-tag-series").performScrollTo().performClick()
        compose.onNodeWithTag("export-add-tag-name").performScrollTo().performClick()
        compose.onNodeWithTag("export-tag-author").performScrollTo().performClick()
        compose.onNodeWithTag("export-add-tag-chapter").performScrollTo().performClick()
        compose.onNodeWithTag("export-tag-chapter_number").assertExists()
        compose.onNodeWithTag("export-tag-episode_number").assertDoesNotExist()
        compose.onNodeWithTag("export-tag-author").performScrollTo().performClick()
        compose.onNodeWithTag("export-save").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals("{author}/{series}",saved?.folders)
            assertEquals("{title} - {author}",saved?.name)
            assertEquals("{chapter_number} - {chapter_title} - {author}",saved?.chapterName)
        }
    }

    @Test fun exportTemplateDraftValidationAndSaveAtLargeFont() {
        var saved: ExportRule?=null
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                    var prefs by remember { mutableStateOf(ExportPreferences(common=ExportRule(custom=true))) }
                    Column(Modifier.width(300.dp).height(600.dp).verticalScroll(rememberScrollState())) {
                        ExportSettingsEditor(prefs,null,"Downloads",true,
                            onSeparate={prefs=prefs.copy(separate=it)},
                            onSave={_,rule->saved=rule;prefs=prefs.copy(common=rule)},
                            onRootDefault={_,_->},onPickRoot={},folderLabel={it},hasAccess={true})
                    }
                }
            }
        }
        compose.onNodeWithTag("export-slot-COMMON").performScrollTo().performClick()
        compose.onNodeWithTag("export-edit-COMMON").performScrollTo().performClick()
        val field=compose.onNodeWithTag("export-folders")
        field.performScrollTo().performTextReplacement("../bad")
        compose.onNodeWithTag("export-invalid").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("export-save").assertIsNotEnabled()
        field.performScrollTo().performTextReplacement("{author}")
        compose.onNodeWithTag("export-preview").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("export-save").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals("{author}",saved?.folders) }
        compose.onNodeWithTag("export-reset").performScrollTo().performClick()
        compose.onNodeWithTag("export-save").performScrollTo().performClick()
        compose.runOnIdle { assertFalse(saved!!.custom) }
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
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        header.assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
                context.getString(R.string.settings_collapsed))).performClick()
        header.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            context.getString(R.string.settings_expanded)))
        compose.onNodeWithText("QA section content").assertIsDisplayed()
        header.performScrollTo().performClick()
        compose.onNodeWithText("QA section content").assertDoesNotExist()
    }

}
