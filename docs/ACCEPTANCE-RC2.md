# RC.2 — SERIAL-003 targeted diagnosis

Baseline: RC.1 attempt-03, private BookFetch-QA commit 0f001e1603956e3532a2bcbfac65215bf59dadbe. RC05 failed three times after 9/9 episodes. RC.2 does not yet claim the defect fixed.

1. Require successful candidate CI including both SerialEpubIntegrationTest cases. Install signed versionCode 94 over the current installation via adb install -r, verify checksums, certificate, version and data preservation.
2. On the existing authorized failing «Луна 84» serial (not the differently titled «Луна 84. Цена свободы»), try the ordinary export/retry once. Preserve all existing library records/files except explicitly disposable QA data.
3. If it fails, collect only the fixed diagnostic output: adb logcat -d -s BookFetchSerial:W '*:S'. Select the new merge_failed line with episode, stage and reason. Do not publish raw logcat, timestamps tied to personal activity, source files, content, URLs, credentials, IDs or paths. No root/run-as/credential access. If no diagnostic appears, report exact visible error and stage, not a guessed cause.
4. If it succeeds, verify all episodes in order, nested TOC, opening in reader, and no incomplete or duplicate output. Repeat once only if needed. Record observed result; do not infer coverage from successful synthetic CI.
5. Publish sanitized targeted report and results in private BookFetch-QA under android/1.0.0-rc.2/; preserve prior attempts. Mark earlier RC.1 results as historical evidence, not RC.2 physical PASS. Do not resume all 105 cases until SERIAL-003 is resolved. No stable publication.
