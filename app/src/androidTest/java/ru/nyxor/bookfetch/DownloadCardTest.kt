package ru.nyxor.bookfetch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import android.content.res.Configuration
import java.util.Locale
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.ProviderRegistry

@RunWith(AndroidJUnit4::class)
class DownloadCardTest {
    @get:Rule val compose=createComposeRule()
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as BookFetchApplication
    private val actions=mutableListOf<String>()

    private fun show(job: DownloadJobEntity,available: Boolean=true,busy: Boolean=false,font: Float=1f,
        presence: SavedOutputPresence?=null) {
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,font)) {
                    Box(Modifier.width(320.dp)) {
                        DownloadQueueCard(job,app.coverLoader,ProviderRegistry(),"en",available,busy,null,null,
                            onPause={actions.add("pause")},onResume={actions.add("resume")},
                            onCancel={actions.add("cancel")},onRetry={actions.add("retry")},
                            onRemove={actions.add("remove-request")},presence=presence)
                    }
                }
            }
        }
    }

    private fun job(state: String,kind: String=BookKind.TEXT)=DownloadJobEntity(
        "fixture","fixture-source","fixture-book","Fixture book",state=state,createdAt=1,
        bookKind=kind,exportAuthorized=true,ebookFormat=if(kind==BookKind.TEXT) "fb2" else null)

    @Test fun downloadListSelectorKeepsSettingsCompactAndCountsEveryRecord() {
        val rows=listOf(job(QueueStates.RUNNING).copy(id="active"),
            job(QueueStates.QUEUED).copy(id="queued"),
            job(QueueStates.FAILED).copy(id="failed"),
            job(QueueStates.COMPLETED).copy(id="ready"))
        val sections=downloadSections(rows)
        assertEquals(4,sections.sumOf { it.second.size })
        var selected by mutableStateOf(DownloadSectionFilter.ALL)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(320.dp)) {
                    DownloadListControls(sections,selected,1,1,onSelect={selected=it}) {
                        androidx.compose.material3.Text("QA background settings")
                    }
                }
            }
        }
        compose.onNodeWithText("QA background settings").assertDoesNotExist()
        compose.onNodeWithTag("download-filter").performClick()
        compose.onNodeWithTag("download-filter-PROBLEMS").performClick()
        compose.runOnIdle {
            assertEquals(DownloadSectionFilter.PROBLEMS,selected)
            assertEquals(listOf("failed"),sections.filter { selected.matches(it.first) }.flatMap { it.second }.map { it.id })
        }
        compose.onNodeWithTag("download-filter").assertTextContains(app.getString(R.string.search_category_count,
            app.getString(R.string.download_section_problems),1))
        compose.onNodeWithTag("download-extra-settings").performClick()
        compose.onNodeWithText("QA background settings").assertIsDisplayed()
        compose.onNodeWithTag("download-extra-settings").performClick()
        compose.onNodeWithText("QA background settings").assertDoesNotExist()
        compose.onNodeWithTag("download-filter").performClick()
        compose.onNodeWithTag("download-filter-ACTIVE").performClick()
        compose.onNodeWithTag("download-problems-shortcut").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(DownloadSectionFilter.PROBLEMS,selected) }
        compose.onNodeWithTag("download-problems-shortcut").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    @Test fun transcodeCardUsesSameProgressTargetsAndMeasuredPercentages() {
        show(job(QueueStates.RUNNING,BookKind.AUDIO).copy(stage="audio_transcode",
            chaptersTotal=4,chaptersDone=4,currentChapter=2,chapterBytes=1500,chapterTotalBytes=4000,
            transcodeChapterPermille=500,transcodeReusedChapters=0))
        compose.onNodeWithTag("download-card-progress-chapter").assertIsDisplayed()
        compose.onNodeWithTag("download-card-progress-overall").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.audio_transcode_chapter_percent,50)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.audio_transcode_overall,37)).assertIsDisplayed()
        compose.onNodeWithTag("download-rate").assertDoesNotExist()
    }

    @Test fun transferRateUsesObservedCountersAndClearsOnIdleOrStageChange() {
        val estimator=TransferRateEstimator()
        val row=job(QueueStates.RUNNING).copy(stage="download",bytesDownloaded=1000,totalBytes=10000)
        assertNull(estimator.update(row,0))
        assertEquals(TransferTimingSample(1000,7000,false),
            estimator.update(row.copy(bytesDownloaded=3000),2000))
        assertNull(estimator.update(row.copy(bytesDownloaded=3000),4000))
        assertEquals(TransferTimingSample(1000,5000,false),
            estimator.update(row.copy(bytesDownloaded=5000),6000))
        assertNull(estimator.update(row.copy(stage="save"),7000))
        val part=row.copy(chaptersTotal=3,currentChapter=1,chapterBytes=1000,chapterTotalBytes=5000)
        assertNull(estimator.update(part,8000))
        assertEquals(TransferTimingSample(1000,2000,true),estimator.update(part.copy(chapterBytes=3000),10000))
        assertNull(estimator.update(part.copy(currentChapter=2,chapterBytes=0),11000))
        assertNull(estimator.update(part.copy(state=QueueStates.PAUSED),12000))
        val unknown=row.copy(totalBytes=null)
        assertNull(estimator.update(unknown,13000))
        assertEquals(TransferTimingSample(1000,null,false),estimator.update(unknown.copy(bytesDownloaded=3000),15000))
    }

    @Test fun activeCardShowsMeasuredChapterAndOverallAndKeepsActions() {
        show(job(QueueStates.RUNNING,BookKind.AUDIO).copy(stage="download",chaptersDone=1,
            chaptersTotal=4,currentChapter=2,chapterBytes=50,chapterTotalBytes=100,bytesDownloaded=150))
        compose.onNodeWithTag("download-card-progress-overall").assertIsDisplayed()
        compose.onNodeWithTag("download-card-progress-chapter").assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.download_notification_overall,37)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.audio_transcode_chapter_percent,50)).assertIsDisplayed()
        compose.onNodeWithTag("pause-job-fixture").performClick()
        compose.onNodeWithTag("cancel-job-fixture").performClick()
        compose.onNodeWithTag("download-more-fixture").assertDoesNotExist()
        assertEquals(listOf("pause","cancel"),actions)
    }

    @Test fun savedActionsStackFullRussianLabelsAtNarrowExtremeFont() {
        val config=Configuration(app.resources.configuration).apply { setLocale(Locale("ru")) }
        val ru=app.createConfigurationContext(config)
        val open=ru.getString(R.string.saved_open)
        val share=ru.getString(R.string.saved_share)
        assertEquals("Открыть",open)
        assertEquals("Поделиться",share)
        var font by mutableFloatStateOf(1f)
        var enabled by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                val density=LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density,font)) {
                    Box(Modifier.width(256.dp)) {
                        SavedActionButtons(open,share,enabled,
                            onOpen={actions.add("open")},onShare={actions.add("share")})
                    }
                }
            }
        }
        val compactOpen=compose.onNodeWithTag("saved-action-open").assertIsDisplayed()
        val compactShare=compose.onNodeWithTag("saved-action-share").assertIsDisplayed().assertContentDescriptionEquals(share)
        val compactA=compactOpen.getUnclippedBoundsInRoot()
        val compactB=compactShare.getUnclippedBoundsInRoot()
        assertTrue("Open must not occupy half the card",(compactA.right-compactA.left).value<128f)
        assertEquals(48f,(compactB.right-compactB.left).value,0.5f)
        assertEquals(48f,(compactB.bottom-compactB.top).value,0.5f)
        assertTrue("Compact actions must not overlap",compactA.right<=compactB.left)
        compactOpen.performClick()
        compactShare.performClick()
        assertEquals(listOf("open","share"),actions)
        compose.runOnIdle { actions.clear();font=2f }
        val openButton=compose.onNodeWithTag("saved-action-open").assertIsDisplayed().assertIsEnabled()
        val shareButton=compose.onNodeWithTag("saved-action-share").assertIsDisplayed().assertIsEnabled()
        val a=openButton.fetchSemanticsNode().boundsInRoot
        val b=shareButton.fetchSemanticsNode().boundsInRoot
        assertTrue("Targets must stack without overlap",b.top>=a.bottom-1f)
        assertEquals(a.width,b.width,1f)
        for(button in listOf(openButton,shareButton)) {
            val target=button.getUnclippedBoundsInRoot()
            assertTrue("Stacked target height",(target.bottom-target.top).value>=47.5f)
            assertTrue("Stacked target width",(target.right-target.left).value>=47.5f)
        }
        for(label in listOf(open,share)) {
            val node=compose.onNodeWithText(label,useUnmergedTree=true).assertIsDisplayed()
            val bounds=node.fetchSemanticsNode().boundsInRoot
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                val layouts=mutableListOf<TextLayoutResult>()
                assertTrue(action(layouts))
                assertTrue(layouts.isNotEmpty())
                layouts.forEach {
                    android.util.Log.i("BookFetchUI083","label=$label bounds=$bounds layout=${it.size} constraints=${it.layoutInput.constraints} lines=${it.lineCount} overflow=${it.hasVisualOverflow}")
                    assertFalse("Label overflows: "+label,it.hasVisualOverflow)
                    assertEquals("Label splits: "+label,1,it.lineCount)
                    assertTrue("Label is vertically clipped: "+label,bounds.height>=it.size.height-1f)
                }
            }
        }
        openButton.performClick()
        shareButton.performClick()
        compose.runOnIdle { enabled=false }
        openButton.assertIsNotEnabled()
        shareButton.assertIsNotEnabled()
        assertEquals(listOf("open","share"),actions)
    }

    @Test fun completedCardKeepsOpenShareAndRemovalInMenu() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"))
        compose.onNodeWithText(app.getString(R.string.saved_open)).assertIsDisplayed()
        compose.onNodeWithTag("saved-action-share").assertIsDisplayed()
            .assertContentDescriptionEquals(app.getString(R.string.saved_share))
        compose.onNodeWithTag("delete-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("download-more-fixture").performClick()
        compose.onNodeWithTag("delete-job-fixture").assertIsDisplayed().performClick()
        assertEquals(listOf("remove-request"),actions)
    }

    @Test fun completedNativeM4bUsesCompactSummaryAndNoDuplicateFormat() {
        show(job(QueueStates.COMPLETED,BookKind.AUDIO).copy(providerId="litres",
            bytesDownloaded=177230000,outputUri="content://fixture/book",audioQuality="mobile_version_mp4",
            mergeAudio=true,audioContainer="m4b",chaptersDone=1,chaptersTotal=1))
        val summary=compose.onNodeWithTag("saved-output-summary").assertIsDisplayed()
        summary.assertTextContains(app.getString(R.string.audio_source_m4b),substring=true)
        compose.onNodeWithText(app.getString(R.string.audio_merge_m4b)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.audio_files_downloaded,1,1)).assertDoesNotExist()
        compose.onNodeWithTag("saved-action-open").assertIsEnabled()
        compose.onNodeWithTag("saved-action-share").assertIsEnabled()
    }

    @Test fun unavailableSourceKeepsErrorAndAllowsOnlyRemoval() {
        show(job(QueueStates.FAILED).copy(stage="download",errorCode="network"),available=false)
        compose.onNodeWithText(app.getString(R.string.queue_source_missing)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.queue_network_failure)).assertIsDisplayed()
        compose.onNodeWithTag("retry-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("resume-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("download-more-fixture").performClick()
        compose.onNodeWithTag("delete-job-fixture").performClick()
        assertEquals(listOf("remove-request"),actions)
    }

    @Test fun missingCompletedOutputOffersExplicitRedownload() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"),
            presence=SavedOutputPresence.MISSING)
        compose.onNodeWithText(app.getString(R.string.queue_output_missing)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.saved_open)).assertDoesNotExist()
        compose.onNodeWithTag("retry-job-fixture").performClick()
        assertEquals(listOf("retry"),actions)
    }

    @Test fun unknownCompletedOutputDoesNotOfferRedownload() {
        show(job(QueueStates.COMPLETED).copy(bytesDownloaded=1000,outputUri="content://fixture/book"),
            presence=SavedOutputPresence.UNKNOWN)
        compose.onNodeWithText(app.getString(R.string.queue_output_unknown)).assertIsDisplayed()
        compose.onNodeWithTag("retry-job-fixture").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    @Test fun savingCardDoesNotPretendToHaveKnownProgressOrCancelableWork() {
        show(job(QueueStates.RUNNING).copy(stage="save",bytesDownloaded=1000,totalBytes=1000),font=1.5f)
        compose.onNodeWithTag("download-card-progress-overall").assertDoesNotExist()
        compose.onNodeWithTag("download-card-progress-chapter").assertDoesNotExist()
        compose.onNodeWithTag("cancel-job-fixture").assertDoesNotExist()
        compose.onNodeWithTag("pause-job-fixture").assertDoesNotExist()
        assertTrue(actions.isEmpty())
    }

    /** Fixed viewport and job identity; the same actual card recomposes with
     * known counter snapshots, no provider, queue or device storage writes. */
    @Test fun activeCardHeightAndActionsStayStableAcrossPauseAndResume() {
        val baseline=job(QueueStates.RUNNING,BookKind.AUDIO).copy(stage="download",
            chaptersTotal=100,chaptersDone=9,currentChapter=10,chapterBytes=990000,chapterTotalBytes=1000000,
            bytesDownloaded=9990000,totalBytes=null)
        var row by mutableStateOf(baseline)
        var sample by mutableStateOf<TransferTimingSample?>(null)
        var font by mutableFloatStateOf(1f)
        var width by mutableIntStateOf(360)
        var language by mutableStateOf("en")
        var dark by mutableStateOf(false)
        compose.setContent {
            val config=remember(language) { Configuration(app.resources.configuration).apply { setLocale(Locale(language)) } }
            val localized=remember(config) { app.createConfigurationContext(config) }
            val density=LocalDensity.current
            CompositionLocalProvider(LocalContext provides localized,LocalConfiguration provides config,
                LocalDensity provides Density(density.density,font)) {
                MaterialTheme(colorScheme=if(dark) androidx.compose.material3.darkColorScheme()
                    else androidx.compose.material3.lightColorScheme()) {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState())) {
                        DownloadQueueCard(row,app.coverLoader,ProviderRegistry(),language,true,false,null,null,
                            onPause={actions.add("pause")},onResume={actions.add("resume")},onCancel={actions.add("cancel")},
                            onRetry={error("Unexpected retry")},onRemove={error("Unexpected remove")},
                            transferTiming={sample})
                        Box(Modifier.width(10.dp).height(10.dp).testTag("next-card-marker"))
                    }
                }
            }
        }
        data class Geometry(val height: Float,val actionTop: Float,val actionHeight: Float,val nextTop: Float,
            val primaryX: Float?,val primaryY: Float?,val cancelX: Float?,val cancelY: Float?)
        fun measure(label: String,primary: String?,cancelExpected: Boolean=primary!=null): Geometry {
            val card=compose.onNodeWithTag("download-card-fixture").getUnclippedBoundsInRoot()
            val region=compose.onNodeWithTag("download-actions-fixture").getUnclippedBoundsInRoot()
            val next=compose.onNodeWithTag("next-card-marker").getUnclippedBoundsInRoot()
            val first=primary?.let { compose.onNodeWithTag(it+"-job-fixture").getUnclippedBoundsInRoot() }
            val second=if(cancelExpected) compose.onNodeWithTag("cancel-job-fixture").getUnclippedBoundsInRoot() else null
            for(target in listOfNotNull(first,second)) {
                assertTrue("Target height", (target.bottom-target.top).value>=47.5f)
                assertTrue("Target width", (target.right-target.left).value>=47.5f)
            }
            if(first!=null && second!=null) {
                assertTrue(first.right<=second.left || first.bottom<=second.top)
            }
            val g=Geometry((card.bottom-card.top).value,(region.top-card.top).value,
                (region.bottom-region.top).value,(next.top-card.top).value,
                first?.let { ((it.left+it.right)/2-card.left).value },
                first?.let { ((it.top+it.bottom)/2-card.top).value },
                second?.let { ((it.left+it.right)/2-card.left).value },
                second?.let { ((it.top+it.bottom)/2-card.top).value })
            android.util.Log.i("BookFetchUI081","width=$width font=$font language=$language dark=$dark state=$label geometry=$g")
            val slots=listOf("status","count","detail","part-percent","overall","bytes","rate","eta").mapNotNull { name ->
                val node=compose.onAllNodesWithTag("download-slot-"+name).fetchSemanticsNodes()
                if(node.isEmpty()) null else {
                    val b=compose.onNodeWithTag("download-slot-"+name).getUnclippedBoundsInRoot()
                    name+":"+((b.bottom-b.top).value)
                }
            }
            android.util.Log.i("BookFetchUI081","width=$width font=$font language=$language dark=$dark state=$label slots=$slots primarySize="+
                first?.let { ((it.right-it.left).value).toString()+"x"+((it.bottom-it.top).value) }+
                " cancelSize="+second?.let { ((it.right-it.left).value).toString()+"x"+((it.bottom-it.top).value) })
            return g
        }
        fun same(before: Geometry,after: Geometry) {
            assertEquals("Card height",before.height,after.height,2f)
            assertEquals("Action top",before.actionTop,after.actionTop,2f)
            assertEquals("Action height",before.actionHeight,after.actionHeight,2f)
            assertEquals("Following row",before.nextTop,after.nextTop,2f)
            listOf(before.primaryX to after.primaryX,before.primaryY to after.primaryY,
                before.cancelX to after.cancelX,before.cancelY to after.cancelY).forEach { (a,b) ->
                if(a!=null && b!=null) assertEquals("Action center",a,b,2f)
            }
        }
        fun change(value: DownloadJobEntity,timing: TransferTimingSample?=null) {
            compose.runOnIdle { row=value;sample=timing }
        }
        for(lang in listOf("en","ru")) for(scale in listOf(1f,1.3f,2f)) for(isDark in listOf(false,true)) {
            compose.runOnIdle { language=lang;font=scale;width=if(scale==1f) 360 else 300;dark=isDark;row=baseline;sample=null }
            val initial=measure("running-no-timing","pause")
            // Compare to the published alpha.80.1 fixture at the exact
            // configuration; require a shorter standard card at font 2.
            if(scale==2f) assertTrue("Extreme font standard card must be shorter",
                initial.height < if(lang=="ru") 900f else 830f)
            // Isolate rate/ETA and chapter/byte updates before their combined
            // transition. The prior candidate changed all three together.
            change(baseline,TransferTimingSample(9999999,10000,true))
            same(initial,measure("timing-only","pause"))
            compose.onNodeWithTag("download-rate").assertExists()
            compose.onNodeWithTag("download-eta").assertExists()
            change(baseline.copy(chaptersDone=10,currentChapter=11,chapterBytes=1000000,bytesDownloaded=10000000))
            same(initial,measure("counters-only","pause"))
            compose.onNodeWithTag("download-rate").assertDoesNotExist()
            compose.onNodeWithTag("download-eta").assertDoesNotExist()
            change(baseline.copy(chaptersDone=10,currentChapter=11,chapterBytes=1000000,bytesDownloaded=10000000),
                TransferTimingSample(9999999,10000,true))
            same(initial,measure("running-rate-eta","pause"))
            compose.onNodeWithTag("download-rate").assertExists()
            compose.onNodeWithTag("download-eta").assertExists()
            change(baseline,TransferTimingSample(999_990_000L,359999000L,true))
            same(initial,measure("long-rate-eta","pause"))
            change(baseline.copy(state=QueueStates.PAUSING))
            same(initial,measure("pausing",null))
            compose.onNodeWithTag("download-rate").assertDoesNotExist()
            compose.onNodeWithTag("download-eta").assertDoesNotExist()
            val paused=baseline.copy(state=QueueStates.PAUSED,stage=null,currentChapter=null,chapterBytes=null,chapterTotalBytes=null,
                bytesDownloaded=9000000)
            change(paused)
            same(initial,measure("paused","resume"))
            compose.onNodeWithTag("download-more-fixture").assertExists()
            compose.onNodeWithTag("download-card-progress-chapter").assertDoesNotExist()
            compose.onNodeWithTag("download-card-progress-overall").assertExists()
            change(paused.copy(state=QueueStates.QUEUED))
            same(initial,measure("queued","pause"))
            change(baseline.copy(stage="metadata",chaptersTotal=null,chaptersDone=null,currentChapter=null,
                chapterBytes=null,chapterTotalBytes=null))
            same(initial,measure("preparing-unknown","pause"))
            compose.onNodeWithTag("download-card-progress-overall").assertDoesNotExist()
            change(baseline.copy(chapterBytes=1000000,bytesDownloaded=10000000),
                TransferTimingSample(9999999,null,true))
            same(initial,measure("resumed-rate-no-eta","pause"))
            compose.onNodeWithTag("download-eta").assertDoesNotExist()
            compose.onNodeWithTag("pause-job-fixture").performScrollTo().assertIsEnabled().performClick()
            change(paused)
            compose.onNodeWithTag("resume-job-fixture").performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithTag("cancel-job-fixture").performScrollTo().assertIsEnabled().performClick()

            // Compare phase transitions for the same selected output profile.
            // Terminal completed/failed cards are deliberately not fixed-height.
            if((!isDark && scale==1f) || (isDark && scale==2f)) {
                val mp3=baseline.copy(audioContainer="mp3",audioEncoding="cbr64")
                change(mp3)
                val beforeTranscode=measure("mp3-transfer","pause")
                if(scale==2f) assertTrue("Extreme font MP3 card must be shorter",
                    beforeTranscode.height < if(lang=="ru") 1128f else 1058f)
                change(mp3.copy(stage="audio_transcode",chaptersDone=100,currentChapter=38,
                    chapterBytes=375,chapterTotalBytes=1000,transcodeChapterPermille=500,
                    transcodeReusedChapters=20,transcodeAudioMs=123456,
                    transcodeStartedAtMs=android.os.SystemClock.elapsedRealtime().coerceAtLeast(10000)-10000))
                same(beforeTranscode,measure("mp3-transcode","pause"))
                compose.onNodeWithTag("download-rate").assertDoesNotExist()
                compose.onNodeWithTag("download-card-progress-chapter").assertExists()
                compose.onNodeWithTag("download-processing-details").performScrollTo().assertIsEnabled().performClick()
                val localized=app.createConfigurationContext(Configuration(app.resources.configuration).apply { setLocale(Locale(lang)) })
                fun checkDetail(tag: String,expected: String,scroll: Boolean=false) {
                    val node=compose.onNodeWithTag(tag)
                    // Log actual synthetic text before assertion, so a failed
                    // locale or state check can be diagnosed without guessing.
                    val actual=node.fetchSemanticsNode().config.toString()
                    android.util.Log.i("BookFetchUI081","width=$width font=$font language=$language dark=$dark dialog=$tag actual=$actual expected=$expected")
                    node.assertTextEquals(expected)
                    if(scroll) node.performScrollTo()
                    node.assertIsDisplayed()
                }
                compose.onNodeWithTag("download-processing-dialog").assertIsDisplayed()
                checkDetail("download-processing-title",localized.getString(R.string.queue_card_processing_details))
                checkDetail("download-processing-cache",localized.getString(R.string.audio_transcode_reused,20,100),true)
                checkDetail("download-processing-audio",localized.getString(R.string.audio_transcode_audio_time,
                    DownloadPresentation.processingTime(123456)),true)
                // While the window stays open, updated counters must be reflected.
                compose.runOnIdle { row=row.copy(transcodeReusedChapters=21,transcodeAudioMs=124456) }
                checkDetail("download-processing-cache",localized.getString(R.string.audio_transcode_reused,21,100),true)
                checkDetail("download-processing-audio",localized.getString(R.string.audio_transcode_audio_time,
                    DownloadPresentation.processingTime(124456)),true)
                checkDetail("download-processing-close",localized.getString(R.string.queue_card_close))
                compose.onNodeWithTag("download-processing-close").assertIsEnabled().performClick()
                compose.onNodeWithTag("download-processing-dialog").assertDoesNotExist()
                same(beforeTranscode,measure("mp3-details-closed","pause"))
                change(paused.copy(audioContainer="mp3",audioEncoding="cbr64",chaptersDone=100,
                    transcodeReusedChapters=null,transcodeAudioMs=null))
                same(beforeTranscode,measure("mp3-paused","resume"))
                compose.onNodeWithTag("download-processing-details").performScrollTo().assertIsEnabled().performClick()
                checkDetail("download-processing-cache",localized.getString(R.string.queue_card_cache_count_unknown),true)
                checkDetail("download-processing-audio",localized.getString(R.string.queue_card_processed_unknown),true)
                compose.onNodeWithTag("download-processing-close").assertIsEnabled().performClick()
                compose.onNodeWithTag("download-processing-dialog").assertDoesNotExist()
                same(beforeTranscode,measure("mp3-paused-details-closed","resume"))

                val m4b=baseline.copy(mergeAudio=true,audioContainer="m4b")
                change(m4b)
                val beforeMerge=measure("m4b-transfer","pause")
                change(m4b.copy(stage="audio_merge",chaptersDone=100,chapterBytes=37,chapterTotalBytes=100))
                same(beforeMerge,measure("m4b-merge",null,true))
                compose.onNodeWithTag("pause-job-fixture").assertDoesNotExist()
                change(m4b.copy(stage="save",chaptersDone=100))
                same(beforeMerge,measure("m4b-save",null))
                compose.onNodeWithTag("cancel-job-fixture").assertDoesNotExist()
                compose.onNodeWithTag("download-card-progress-overall").assertDoesNotExist()

                val ebook=job(QueueStates.RUNNING).copy(stage="download",bytesDownloaded=999000,totalBytes=2000000)
                change(ebook)
                val beforeEbook=measure("ebook-transfer","pause")
                change(ebook.copy(bytesDownloaded=1000000),TransferTimingSample(9999999,10000,false))
                same(beforeEbook,measure("ebook-rate-eta","pause"))
                change(ebook.copy(state=QueueStates.PAUSED,stage=null))
                same(beforeEbook,measure("ebook-paused","resume"))
                compose.onNodeWithTag("download-card-progress-chapter").assertDoesNotExist()
                compose.onNodeWithTag("download-rate").assertDoesNotExist()
            }
        }
        assertEquals(List(12) { listOf("pause","resume","cancel") }.flatten(),actions)
    }
}
