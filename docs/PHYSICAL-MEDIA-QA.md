# Physical native media QA (synthetic only)
This is a distinct, disposable debug installation ru.nyxor.bookfetch.qa.media on the same phone. Source and existing tests come from the exact clean CI checkout recorded in source-commit.txt and packaging-commit.txt; only temporary debug package/label and OAuth callback removal differ. All generated audio is original sine-wave material; serial EPUB, comics, storage and queue fixtures are synthetic test data. LAME native encoder is included for all four ABIs with corresponding source, licenses and notices. This artifact does not authorize or test real Yandex export, login, background network transfer or the signed candidate's actual user data.

Download only after full CI success. Verify SHA256SUMS (including corresponding-source), APK cert digests, app/test package, target and manifest proofs; run prepare_physical_qa.py verify with BOOKFETCH_PHYSICAL_QA_MODE=media. Use only a fresh .qa.media pair with same ephemeral signature; never replace the main package or existing .qa. If package exists with a different signature, stop. Confirm owner permission before install; no uninstall, clear, login or real content. Record main APK and original 235 exports before/after. Verify no active main jobs before starting.

Install yandex.apk and yandex-test.apk; verify both installed APK bytes and actual instrumentation target. Run only these classes in one targeted instrumentation run:
AudioIntegrationTest, SerialEpubIntegrationTest, CbzIntegrationTest, ComicPdfIntegrationTest, SingleFileStorageTest, PublicationRecoveryTest, CacheCancellationTest, SavedBookAccessTest (all prefixed ru.nyxor.bookfetch).
Command: adb shell am instrument -w -r -e class <comma-separated fully qualified classes> ru.nyxor.bookfetch.qa.media.test/androidx.test.runner.AndroidJUnitRunner
Save raw output locally; use strict parser:
```python
from instrumentation_report import EXPECTED, parse
from pathlib import Path
classes = {"AudioIntegrationTest","SerialEpubIntegrationTest","CbzIntegrationTest","ComicPdfIntegrationTest","SingleFileStorageTest","PublicationRecoveryTest","CacheCancellationTest","SavedBookAccessTest"}
expected = {x for x in EXPECTED if x[0].rsplit(".",1)[-1] in classes}
expected |= {("ru.nyxor.bookfetch.CacheCancellationTest","activeCancellationRemovesOnlySelectedPrivateCache")}
expected |= {("ru.nyxor.bookfetch.SavedBookAccessTest", name) for name in ("viewerReceivesOnlyRecordedContentUriAndReadPermission","pdfUsesReadOnlyContentIntent","rawFileUriCannotBePassedToViewer")}
assert len(expected)==28
report = parse(Path("media-instrumentation.txt").read_text(errors="replace"), expected, exact=True)
assert report["ok"], report
```
Report all actual results (including incomplete/failures); no retries to hide defects. Distinguish native media integrity, profiles, synthetic DB migration, publication recovery, cache cancellation and read-only viewer intent from real UI/export acceptance. Do not mark QA-01/06–13 PASS solely from this suite. Tests may write unique synthetic files to Downloads and clean only their own files. Do not delete user files. Record sanitized reports and exact APK hashes in QA repository. Keep source bundle available with test binaries.
