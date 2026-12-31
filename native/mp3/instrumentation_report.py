#!/usr/bin/env python3
"""Fail closed on AndroidJUnitRunner's raw am instrument protocol."""
import json
import re
import sys
from pathlib import Path

CLASS = "ru.nyxor.bookfetch.AudioIntegrationTest"
EXPECTED = {
    (CLASS, name) for name in (
        "androidCbrVbrAndTaggedOutput",
        "conversionFailureNeverPublishesPartialFile",
        "profilesPersistAndDefaultResetsOnDelete",
        "actualRoomVersion8DatabaseMigratesWithoutLosingJobs",
        "exactUpstreamNoticesArePresentInNativeApk",
    )
}
EXPECTED |= {("ru.nyxor.bookfetch.SerialEpubIntegrationTest", name) for name in (
    "nineEpisodesMergeAndPrepareOnAndroid",
    "unsupportedAndProtectedEpisodesReportPositionWithoutOutput",
    "manifestRejectionsIdentifyExactConditionWithoutPublishingOutput",
    "staleUnusedRasterInNineStaticEpisodesIsOmittedWithoutChangingText",
    "referencedOrAmbiguousMissingRasterStillRejectsEntireSerial",
)}
EXPECTED |= {("ru.nyxor.bookfetch.PublicationRecoveryTest", name) for name in (
    "receiptRecoversRoomAfterRestartAndBlocksAmbiguousSave",
    "hostCancellationAfterPublicationCommitsExactReceipt",
    "transientRoomFailureDoesNotPoisonInitialization",
    "failedRollbackPreventsDuplicatePublication",
    "recoveryCannotResurrectConcurrentRemoval",
)}

EXPECTED |= {("ru.nyxor.bookfetch.CbzIntegrationTest", name) for name in (
    "preservesPagesAndAddsComicInfo",
    "removesOnlyMatchedSmallerPreviewsAndPreservesOriginalBytes",
    "invalidMatchedPreviewStillFailsValidation",
    "rejectsUnsafeProtectedAndInvalidPages",
)}

EXPECTED |= {("ru.nyxor.bookfetch.ComicPdfIntegrationTest", name) for name in (
    "jpegAndPngPreserveOrderAndJpegStream",
    "rejectionAndCancellationNeverLeavePdf",
)}

EXPECTED.add(("ru.nyxor.bookfetch.SingleFileStorageTest", "duplicateMediaStoreBooksKeepExtensionAndOriginalContents"))
EXPECTED.add(("ru.nyxor.bookfetch.SingleFileStorageTest", "customSingleFilePathsPreserveBytesAndCollisionSuffix"))
EXPECTED.add(("ru.nyxor.bookfetch.SingleFileStorageTest", "customAudioGroupsPreserveOrderedBytesAndUniqueNames"))


SAVED_ACCESS_TESTS = {("ru.nyxor.bookfetch.SavedBookAccessTest", name) for name in (
    "viewerReceivesOnlyRecordedContentUriAndReadPermission",
    "originalZipUsesReadOnlyContentIntent",
    "pdfUsesReadOnlyContentIntent",
    "shareChooserGrantsOnlyOneRecordedContentUriForSupportedTypes",
    "shareRejectsRawUrisAndUnsupportedTypes",
    "rawFileUriCannotBePassedToViewer",
)}
EXPECTED |= SAVED_ACCESS_TESTS

EBOOK_TESTS = {("ru.nyxor.bookfetch.OriginalEbookIntegrationTest", name) for name in (
    "allOriginalFormatsCompleteQueueAndOpenExactPublishedBytes",
    "zippedFb2CanBePublishedAsExactRawFb2",
    "interruptedOriginalResumesWithFreshGrantAndRetainsSelectedFormat",
    "refusedOrInvalidBookNeverPublishesAndCannotResume",
    "savedAccessRequiresExactSelectedFormatAndRejectsGenericZip",
)}
EBOOK_TESTS.add(("ru.nyxor.bookfetch.AudioIntegrationTest", "actualRoomVersion8DatabaseMigratesWithoutLosingJobs"))
EBOOK_TESTS |= {("ru.nyxor.bookfetch.EbookExportDialogTest", name) for name in (
    "exportActionsStackAtExtremeFontAndRespectDisabledConfirm",
    "determinateProgressKeepsExactAccessibleRangeAtEndpoints",
    "preferredEpubCanBeChangedToAnotherOfferedFormat",
    "singleFb2OfferNeedsNoRadioChoice",
    "emptyOffersDisableDownload",
)}
EBOOK_TESTS.add(("ru.nyxor.bookfetch.AudioSourceExportDialogTest",
                 "chapteredM4bRequiresExplicitChoiceAndResetsWhenSourceChanges"))
EBOOK_TESTS.add(("ru.nyxor.bookfetch.EbookFormatMigrationTest", "addingNullableFormatPreservesLegacyRowsAndAllowsSelectedFormat"))
EBOOK_TESTS.add(("ru.nyxor.bookfetch.EbookFormatMigrationTest", "addingExportSnapshotPreservesLegacyRowsAndSupportsNullRoot"))
EXPECTED.add(("ru.nyxor.bookfetch.EbookFormatMigrationTest", "addingExportSnapshotPreservesLegacyRowsAndSupportsNullRoot"))
EBOOK_TESTS |= SAVED_ACCESS_TESTS
EBOOK_TESTS.add(("ru.nyxor.bookfetch.SingleFileStorageTest", "customSingleFilePathsPreserveBytesAndCollisionSuffix"))
EBOOK_TESTS.add(("ru.nyxor.bookfetch.SingleFileStorageTest", "customAudioGroupsPreserveOrderedBytesAndUniqueNames"))
LIBRARY_ACTION_TESTS = {("ru.nyxor.bookfetch.LibraryDownloadActionsTest", name) for name in (
    "pagedLibraryQuickOpensConfirmationWithoutDetails",
    "snapshotLibraryQuickOpensOriginalFormatWithoutDetails",
    "snapshotEbookUsesSameDownloadLabelAsPagedEbook",
    "queuedLibraryQuickStillOpensDownloads",
    "sourceSwitchRestoresIndependentFilterSortQueryAndScrollAfterReload",
    "leavingLibraryRestoresSelectedSourceAndScroll",
    "followedSeriesViewAndScrollSurviveSourceSwitch",
    "localLibraryFiltersCompletedRecordsAndRestoresSelectionAcrossSources",
    "localLibraryAlternateUsesExactSavedEditionAndExcludesExistingFormats",
    "localLibraryAlternateNoOtherFormatDisablesConfirm",
    "requestedSourceLibraryOpensExactProviderAndKeepsSelection",
    "libraryFiltersUseTwoAlignedRowsOnNormalPhone",
    "libraryFiltersStackAtLargeFontAndRemainSelectable",
    "pagedLibraryRefreshFailureRetainsListAndAuthClearsIt",
    "snapshotLibraryRefreshFailureRetainsListAndAuthClearsIt",
)}
EBOOK_TESTS |= LIBRARY_ACTION_TESTS
EXPECTED |= LIBRARY_ACTION_TESTS
DOWNLOAD_CARD_TESTS = {("ru.nyxor.bookfetch.DownloadCardTest", name) for name in (
    "downloadListSelectorKeepsSettingsCompactAndCountsEveryRecord",
    "transcodeCardUsesSameProgressTargetsAndMeasuredPercentages",
    "transferRateUsesObservedCountersAndClearsOnIdleOrStageChange",
    "activeCardShowsMeasuredChapterAndOverallAndKeepsActions",
    "activeCardHeightAndActionsStayStableAcrossPauseAndResume",
    "savedActionsStackFullRussianLabelsAtNarrowExtremeFont",
    "completedCardKeepsOpenShareAndRemovalInMenu",
    "completedNativeM4bUsesCompactSummaryAndNoDuplicateFormat",
    "unavailableSourceKeepsErrorAndAllowsOnlyRemoval",
    "savingCardDoesNotPretendToHaveKnownProgressOrCancelableWork",
    "missingCompletedOutputOffersExplicitRedownload",
    "unknownCompletedOutputDoesNotOfferRedownload",
)}
EBOOK_TESTS |= DOWNLOAD_CARD_TESTS
EXPECTED |= DOWNLOAD_CARD_TESTS
PRESENCE_TESTS = {("ru.nyxor.bookfetch.SavedOutputPresenceTest", name) for name in (
    "metadataPresenceIgnoresRecordedSizeAndDetectsMissingGroupMembers",
    "completedRetryRechecksPresenceAndNeverDeletesPublishedOutput",
    "mainActivityHandlesSizeConfigurationChanges",
)}
EBOOK_TESTS |= PRESENCE_TESTS
EXPECTED |= PRESENCE_TESTS
SETTINGS_TESTS = {("ru.nyxor.bookfetch.CompactSettingsTest", name) for name in (
    "shortLandscapeNavigationShowsEveryDestinationAndKeepsSelection",
    "shortWindowPreservesContentAndTabSemanticsAtDoubleFont",
    "compactBottomNavigationKeepsAllLabelsAtLargeFont",
    "extremeFontNavigationKeepsFullLabelsAndReachableDestinations",
    "narrowExtremeFontSettingsKeepCaptionsWhole",
    "compactSearchTypesExposeAllChoicesAndKeepSelectionVisible",
    "sharedCardKeepsEditionIdentityAndSeparateQuickActionAtLargeFont",
    "choicesShowOnlyCurrentValueUntilOpenedAndDisclosureKeepsActionsReachable",
    "groupedSettingsExposeExistingControlsAndSourceShortcuts",
    "sourceAdvancedStartsCollapsedAndLargeActionsRemainReachable",
    "exportTemplateDraftValidationAndSaveAtLargeFont",
    "exportSettingsShowCommonOrThreeCardsWithoutOpeningEditor",
    "exportTagPickerAddsToCorrectFieldAndKeepsChapterTagsScoped",
    "settingsSectionExpandsAndFitsLargeFont",
)}
EBOOK_TESTS |= SETTINGS_TESTS
EXPECTED |= SETTINGS_TESTS

D07_TEST = {("ru.nyxor.bookfetch.UnifiedSearchD07Test", name) for name in (
    "delayedSearchCancellationRetryAndPagingKeepFrozenCyrillicQuery",
    "paginationFooterCancelsRetriesAndRejectsDuplicateAtLargeFont",
    "paginationProgressStaysVisibleWhenFastSourcePushesFooterOffscreen",
    "repeatedTapAtOriginalLoadMorePointKeepsSearchOpen",
)}
AAC_TEST = {("ru.nyxor.bookfetch.AacM4aTest", "singleMp3UsesSnapshotBitrateAndRejectsUnsupportedOutput")}
EBOOK_TESTS |= AAC_TEST
M4B_TEST = {("ru.nyxor.bookfetch.AacM4bTest", "chapteredBookPreservesOrderAndRejectsIncompatibleInputs")}
EBOOK_TESTS |= M4B_TEST
M4A_SPLIT_TEST = {("ru.nyxor.bookfetch.M4bM4aSplitTest", "splitAacChaptersFromSnapshotAndDiscardIncompleteSets")}
M4A_SPLIT_TEST.add(("ru.nyxor.bookfetch.Id3M4aSplitTest", "splitMp3IntoAacChaptersAndDiscardIncompleteSets"))
M4A_SPLIT_TEST |= {("ru.nyxor.bookfetch.LitresM4bSplitQueueTest", name) for name in (
    "m4aChaptersKeepSnapshotAcrossProfileEditAndRetry",
    "untrustedM4aChaptersLeaveOriginalAvailable",
)}
M4A_SPLIT_TEST |= {("ru.nyxor.bookfetch.LitresId3QueueTest", name) for name in (
    "id3M4aRetainsBitrateAcrossCancelEditAndRetry",
    "untrustedId3M4aRejectsBeforePublication",
)}
M4A_SPLIT_TEST.add(("ru.nyxor.bookfetch.NeroM4aSplitTest", "splitAacFromNeroM4a"))
EBOOK_TESTS |= M4A_SPLIT_TEST
EXPECTED |= M4B_TEST
M4B_QUEUE_TESTS = {("ru.nyxor.bookfetch.LitresAacQueueTest", name) for name in (
    "savesChapteredM4bAndRejectsUnnamedOrIncompatibleSources",
    "cancelChapteredM4bAfterEncodingDoesNotPublish",
)}
EBOOK_TESTS |= {("ru.nyxor.bookfetch.LitresZipProcessingTest", name) for name in (
    "explicitZipM4bChoiceCanBeCanceledAndRetriedWithoutDuplicate",
    "originalZipIsDefaultAndSavedByteForByte",
    "ambiguousZipOrderAndMissingTitlesFailWithoutPublishing",
    "extractsVerifiedBytesWithOptionalTitlesAndProcessesChapteredM4b",
    "invalidMediaAndCancellationDoNotExposeTemporaryFiles",
)}
EBOOK_TESTS |= M4B_QUEUE_TESTS
EBOOK_TESTS |= {("ru.nyxor.bookfetch.LitresAacQueueTest", name) for name in (
    "savesAacThroughQueueAndKeepsOriginalAvailable",
    "rejectsUnsupportedEncoderOrChangedManifestAndDiscardsCanceledOutput",
)}
EXPECTED |= AAC_TEST
EBOOK_TESTS |= D07_TEST
EXPECTED |= D07_TEST

UI082_TESTS = {("ru.nyxor.bookfetch.DownloadFailureTest", name) for name in (
    "persistedFailureDoesNotAbortQueueWhenNotificationThrows",
    "failureNotificationHasSeparateIdentityAndExplicitDestination",
    "failureRouteOpensExactRecordFromAnotherTab",
    "localLibraryExposesPartialOutputAndOpensItsRecord",
)}
EBOOK_TESTS |= UI082_TESTS
EXPECTED |= UI082_TESTS

SWITCH_TEST = {("ru.nyxor.bookfetch.ProviderSwitchIntegrationTest", "providerSwitch")}
EXPECTED |= SWITCH_TEST
EXPECTED |= {("ru.nyxor.bookfetch.SearchCategoryIntegrationTest", name) for name in (
    "filterAndPaginationPreserveIndependentProviderSessions",
    "shortNarrowViewportKeepsFilterReachable",
)}


def parse(raw, expected=EXPECTED, exact=False):
    status = {}
    started = set()
    passed = set()
    failures = []
    final = []
    declared_counts = set()
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line.removeprefix("INSTRUMENTATION_STATUS: ").partition("=")
            if sep:
                status[key] = value
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.rsplit(": ", 1)[1])
            ident = (status.get("class", ""), status.get("test", ""))
            if "numtests" in status:
                declared_counts.add(int(status["numtests"]))
            if code == 1:
                if not all(ident) or ident in started:
                    failures.append(f"Invalid or duplicate test start: {ident}")
                started.add(ident)
            elif code == 0:
                if ident not in started or ident in passed:
                    failures.append(f"Invalid or duplicate test completion: {ident}")
                passed.add(ident)
            else:
                failures.append(f"Non-success test status {code}: {ident}")
            status.clear()
        elif line.startswith("INSTRUMENTATION_CODE: "):
            final.append(int(line.rsplit(": ", 1)[1]))
        elif line.startswith(("INSTRUMENTATION_FAILED:", "INSTRUMENTATION_ABORTED:")):
            failures.append(line)
    if final != [-1]:
        failures.append(f"Missing or invalid final instrumentation code: {final}")
    if not expected <= passed:
        failures.append(f"Missing required passes: {sorted(expected - passed)}")
    if exact and passed != expected:
        failures.append(f"Unexpected targeted tests: {sorted(passed - expected)}")
    if started != passed:
        failures.append(f"Unfinished tests: {sorted(started - passed)}")
    if declared_counts != {len(passed)}:
        failures.append(f"Declared test count {sorted(declared_counts)} != passed count {len(passed)}")
    if not re.search(r"(?m)^\s*OK \(" + str(len(passed)) + r" tests?\)\s*$", raw):
        failures.append("JUnit success summary absent or inconsistent")
    return {"ok": not failures, "started": sorted(started), "passed": sorted(passed),
            "expected": sorted(expected), "failures": failures}


YANDEX_NERO = {("ru.nyxor.bookfetch.YandexNeroQueueTest", name) for name in (
    "cbrRetry", "vbrRetry", "aac64Retry", "aac96Retry", "aac128Retry",
    "invalidInputsNeverPublish", "ordinaryFilesKeepTheirLayout")}


def main():
    raw = Path(sys.argv[1]).read_text(errors="replace")
    if len(sys.argv) == 4 and sys.argv[3] == "provider-switch":
        report = parse(raw, SWITCH_TEST, exact=True)
    elif len(sys.argv) == 4 and sys.argv[3] == "ebook-integration":
        report = parse(raw, EBOOK_TESTS, exact=True)
    elif len(sys.argv) == 4 and sys.argv[3] == "yandex-nero":
        report = parse(raw, YANDEX_NERO, exact=True)
    elif len(sys.argv) == 4 and sys.argv[3] == "m4b-queue":
        report = parse(raw, M4B_QUEUE_TESTS | M4A_SPLIT_TEST | {
            ("ru.nyxor.bookfetch.LitresM4bSplitQueueTest", "explicitSplitSurvivesCancelAndRetryWithoutDuplicates"),
            ("ru.nyxor.bookfetch.LitresM4bSplitQueueTest", "invalidChaptersExplainFailureAndAllowWholeBook"),
            ("ru.nyxor.bookfetch.LitresId3QueueTest", "explicitId3ChaptersKeepSnapshotAcrossCancelEditAndRetry"),
            ("ru.nyxor.bookfetch.LitresId3QueueTest", "invalidId3AllowsOriginalWholeAndOrdinaryChapter"),
            ("ru.nyxor.bookfetch.LitresId3QueueTest", "multipleMp3InputsKeepTheirOwnChaptersAndRejectId3Request"),
            ("ru.nyxor.bookfetch.Id3SplitTest", "splitOrderedMp3AndDiscardIncompleteSets"),
            ("ru.nyxor.bookfetch.M4bSplitTest", "splitContinuousBookAndRejectUntrustedTables"),
            ("ru.nyxor.bookfetch.NeroM4aSplitTest", "splitCbrAndVbrFromNeroM4a"),
        }, exact=True)
    elif len(sys.argv) == 4 and sys.argv[3] == "audio":
        audio = {
            (CLASS, name) for name in (
                "androidCbrVbrAndTaggedOutput",
                "conversionFailureNeverPublishesPartialFile",
                "profilesPersistAndDefaultResetsOnDelete",
                "exactUpstreamNoticesArePresentInNativeApk",
            )
        }
        audio.add(("ru.nyxor.bookfetch.AudioQaExportTest", "exportNativeOutputsForFfprobe"))
        report = parse(raw, audio, exact=True)
    elif len(sys.argv) == 4 and sys.argv[3] == "migration":
        report = parse(raw, {
            ("ru.nyxor.bookfetch.AudioIntegrationTest",
             "actualRoomVersion8DatabaseMigratesWithoutLosingJobs")
        }, exact=True)
    elif len(sys.argv) == 3:
        report = parse(raw)
    else:
        raise ValueError("Invalid instrumentation report arguments")
    Path(sys.argv[2]).write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report, indent=2))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
