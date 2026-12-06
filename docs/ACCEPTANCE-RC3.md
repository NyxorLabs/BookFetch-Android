# RC.3 / RC.3.1 — targeted SERIAL-003 manifest diagnosis

Baseline RC.2 QA: a1f2f334b518aa70e203f1921dce8f66365dae71. CI #99 passed, live serial failed at episode=1 stage=manifest reason=manifest_entry.

RC.3 CI #100 failed the manifest-directory regression; use RC.3.1 instead. Require successful candidate CI including all three SerialEpubIntegrationTest cases. Verify signed versionCode 96, checksums, certificate and source SHA, upgrade with adb install -r. Use the existing failed «Луна 84» test record. Choose ordinary Continue if available to reuse validated episodes, otherwise Retry from beginning. Do not retry repeatedly.

Collect only the new fixed BookFetchSerial merge_failed fields with adb logcat -d -s BookFetchSerial:W '*:S': episode, stage, reason, item, kind, referenced, caseMatch. No source path, manifest text, IDs, book content, token, URL, raw log, root or run-as. referenced is only a direct package reference indicator, not proof of safe removal. If successful, verify all nine episodes, order, TOC and reader opening. Retain the failed record if necessary for further diagnosis.

Publish sanitized REPORT.md and results.json under private BookFetch-QA android/1.0.0-rc.3.1/. Do not repeat all 105 cases or modify source. No stable publication until the live failure is fixed and acceptance completed.
