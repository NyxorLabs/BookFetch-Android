# BookFetch Android — передача разработки между чатами
Обновлено: 2026-12-10.
## Начало каждого нового чата
1. Прочитать [актуальный план](DEVELOPMENT-1.2.0.md), [ROADMAP](ROADMAP.md), [требования экспорта](EXPORT-SETTINGS.md) и этот файл из актуальной рабочей ветки.
2. Проверить фактический head ветки feature/litres-001, последнюю версию app/build.gradle.kts и CI, не полагаться на запомненный SHA. Не менять main.
3. Проверить последнее доказательство в приватном NyxorLabs/BookFetch-QA. Различать «реализовано», «CI PASS», «физический QA PASS», «BLOCKED», «NOT TESTED».
4. Продолжить первую незакрытую задачу плана; не повторять уже сделанное и не перескакивать обязательные этапы.
5. После каждой сборки, решения владельца или QA обновлять план/статус, этот handoff (версия, SHA, CI, отчёт, открытые риски, следующий шаг). Документационные изменения не увеличивают версию сами по себе.

## Текущая точка
- Последняя кодовая версия: 1.2.0-alpha.70.4-qa, versionCode 2060, ru.nyxor.bookfetch.qa.
- Код alpha.70.4 — коммит, содержащий эту запись; фактический SHA проверить по истории ветки. Предыдущий проверенный коммит: bae2b0010c9b1b1839eb233dd6a0993c7e0bf608 ([CI #120](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48622581538) PASS).
- [CI #113](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48610282349): success (проверено 10.12.2026).
- Alpha.70: [QA GO](https://github.com/NyxorLabs/BookFetch-QA/blob/0826a8002aa156d0d85e398ea5c66d6e1ebee6a5/android/1.2.0-alpha.70/attempt-01/REPORT.md), D-01/D-05 закрыты, 58 PASS, 0 FAIL, 1 BLOCKED, 1 NOT TESTED.
- Alpha.70.1: D-02/D-03 реализованы, CI PASS, физический тест не выполнен по новому решению владельца; объединённый QA позже. Восстановление позиции ограничено вновь полученными записями; дополнительные страницы не загружаются автоматически.
- Alpha.70.2 UI-001: адаптивные фильтры, сортировки по источнику/А–Я/Я–А/первому указанному автору, видимые предупреждения. CI #115 FAIL: 22/23 instrumentation PASS, sort menu test missing TITLE_DESC. Все четыре варианта сборки PASS. Добавлен общий Column; CI #116 instrumentation PASS, signed all-provider APK FAIL из-за versionCode 2021 (base должен быть кратным 10). Alpha.70.2.1: base 2030, единые подписи скачивания по типу произведения; CI #117: instrumentation PASS, signed APK preparation FAIL (old resolver rejected three alpha components). Parser fixed, accepts numeric alpha suffixes of arbitrary depth and validates ABI base before build; CI #118 PASS, signed QA APK produced. Физический тест отложен. Alpha.70.3 UI-002: компактные общие карточки загрузок, меню удаления, сохранены подтверждения/ошибки/ETA, новые UI тесты; [CI #119](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48620703538) PASS. Alpha.70.3.1: UI-005 rotation handling, STORAGE-PRESENCE-001 presence-only check and confirmed redownload, CI #120 PASS; ограничение: метаданные URI могут быть устаревшими, недоступность не считать удалением. Alpha.70.4 UI-003: шесть раскрывающихся групп настроек, общие разрешения, прежние настройки сохранены, CI ожидается. Следующий шаг после CI: STORAGE-002, затем AUDIO-003. Alpha.71 только после реализации и CI.
- Не начинать новый полный физический прогон после каждой сборки; владелец утвердил комплексный OpenCode QA после всех исправлений и функций, включая настройки и аудио.
- M-10/M-11 и переход для ранее скачанного произведения остаются непроверенными на телефоне. Реальные загрузки отдельно согласовать.
- Независимая QA-модель: OpenCode + ADB, отчёты в BookFetch-QA. CI и разработка через GitHub. Context7 — документация; Superpowers — анализ и тестирование; Product Design при наличии подходящей среды — UI. Отсутствие прямого доступа к телефону не выдавать за физическую проверку.
- Не добавлять читалку, аудиоплеер, прогресс чтения, фильтры статусов. Остальные пожелания не забывать: ROADMAP и EXPORT-SETTINGS.

## Правило хранения
ROADMAP — долговременный перечень, DEVELOPMENT-1.2.0 — текущие обязательства релиза, HANDOFF — оперативная точка продолжения, BookFetch-QA — независимые доказательства. Стабильная main не используется для незавершённых экспериментов.

## UI-083C — 18.12.2026 (актуальное продолжение)
- UI-083A alpha.82.1: emulator PASS, 59/59 CI instrumentation, физический телефон NOT TESTED. QA commit 49c7b5631906dd0795f081c5f3fbf1c09fd0d6cd.
- UI-083B alpha.83: emulator PASS with scroll-edge clipping noted, CI 5/5, instrumentation 61/61, сохранены 38 записей/474 файла. QA [Attempt-01](https://github.com/NyxorLabs/BookFetch-QA/blob/74aabf56d4cbb458a34163e8045c55e5671d6f06/android/1.2.0-alpha.83-qa/attempt-01/REPORT.md). Реальное подтверждение загрузок, реальный комикс и физический телефон не проверены.
- Alpha.84 UI-083C: общие компактные карточки источников, раскрываемая диагностика, переход в точную вкладку библиотеки, сохранение source-owned auth. CI/QA ещё не подтверждены. Ожидается 63/63 instrumentation. Не менять main, не публиковать RC. Следующий обмен QA 10 после точного CI gate.
- RC HOLD; далее STORAGE-002, TRANSFER-002, UI-084, UI-AUDIT-003 и физическая приёмка. Не забыть UI-082 live recovery и live notification; не запускать реальные загрузки без отдельного согласования.

## STORAGE-002A — alpha.85
UI-083C emulator accepted: QA commit 0dd7630987fe410e0b28653f82831ec9b6881cb9. RC HOLD. Pure template resolver and JVM tests only; no settings, queue or publication integration yet. Missing metadata omits entire optional segment; filename falls back to supplied localized name. Collision handling and storage integration deferred to STORAGE-002C. CI pending.

## STORAGE-002B — alpha.86
Alpha.85 CI #167 PASS 5/5, instrumentation 63/63; ExportPathTemplateTest passed. Alpha.86 adds persistent common/per-type naming and separate SAF roots, preview-only UI, legacy defaults, explicit save/reset and validation. Previous grants retained; root changes independent of template draft. Real publishing and job snapshots remain unconnected until C. Expected instrumentation 64/64; CI pending. RC HOLD.

## STORAGE-002B UX correction — alpha.86.1
Owner found alpha.86 storage settings confusing despite CI 5/5, instrumentation 64/64. Pause C. Alpha.86.1 removes the extra templates disclosure and mode/type menus, presents a single separate-settings switch and common or three type cards; dedicated naming editor with sample preview, explicit save/reset and discard confirmation. Existing preference schema and publication unchanged. QA versionCode 2370; next candidate alpha.87 must use at least 2380. Expected instrumentation 65/65. Owner visual review before C; RC HOLD.

## STORAGE-002B tag assistance — alpha.86.2
Alpha.86.1 CI #169 PASS 5/5, instrumentation 65/65; owner generally accepts layout, requests clearer available tags. Alpha.86.2 adds field-specific insert-at-end dialogs with localized descriptions/examples and an all-tags reference; chapter tags insertable only into individual chapter names, episode tags reference-only pending SERIAL-002. Preserves existing preferences; publishing still disconnected. versionCode 2380; alpha.87 must use at least 2390. Expected instrumentation 66/66. RC HOLD.

## STORAGE-002C1 — alpha.87
Alpha.86.2 CI #170 PASS 5/5, instrumentation 66/66; owner accepts UI. C1 persists an immutable export snapshot with new queue entries (Room v15 nullable exportSnapshot; no backfill or destructive migration). New jobs use snapshot root, including explicit Downloads; old jobs keep legacy runtime root. Naming metadata and templates captured but not yet used by publication. C2 must implement nested single-file and audio publication with safe names, collision protection, recovery, actual chapter metadata, and tests. Do not mark STORAGE-002 complete yet. Expected instrumentation 67/67. RC HOLD.

## STORAGE-002C2a — alpha.87.1
Alpha.87 CI #171 PASS 5/5, instrumentation 67/67. C2a scopes immutable snapshots by queue ID and connects custom templates to single-file publishing (EPUB, original ebooks, CBZ/PDF, already-supported original audio archives) in SAF, MediaStore and legacy Downloads. Uses existing collision suffix, validation, journal and rollback. Empty directories may remain after failure; no recursive removal. Legacy single-file deletion accepts nested canonical Downloads paths with existing extension/size checks. Audio folder naming, chapter metadata and group directory-chain cleanup remain unchanged and require C2b. UI warns of scope. New synthetic MediaStore fixture checks paths, byte preservation, collision and scope cleanup; physical SAF/legacy not verified. QA versionCode 2400; expected instrumentation 68/68. RC HOLD.

## STORAGE-002C2b — alpha.87.2
Alpha.87.1 CI #172 PASS 5/5, instrumentation 68/68. C2b uses immutable export plans for audio groups, keeps private stage file names, preserves manifest/receipt order, allocates case-insensitive unique names, retains cover.jpg and metadata.json, and supports up to 12 directory segments. Final folder segment is a dedicated group folder; if no folders resolve use title. Yandex passes source chapter titles; LitRes has no verified chapter title field, so missing titles fall back to chapter number. Existing legacy staging validation unchanged. Fixed real v8 migration test chain to include v15. UI preview uses group layout. MediaStore synthetic group fixture and host naming tests added; expected 69/69. SAF, legacy, complete device preservation, and real provider output require independent OpenCode QA; RC HOLD.

## STORAGE-002C2b correction — alpha.87.3
Alpha.87.2 CI #173 failed ebook-integration (68/69); new audio group publication test passed. Existing exportTemplateDraftValidationAndSaveAtLargeFont failed visibility of export-invalid at font scale 2.0. Move the long audio note out of the preview and show validation errors next to the affected field with isError; preserve the strict test, save guard and all publication code. VersionCode 2420; expected 69/69. RC HOLD.

## STORAGE-002 Attempt-03 — 18.12.2026

- Candidate/source unchanged: `1.2.0-alpha.87.3-qa`, versionCode 2420, SHA `51d7170415b0e512dac1b41c7440338dc3d9a765`; original candidate CI [50238788572](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50238788572) PASS 5/5, signed artifact `17201875277`.
- Final isolated AVD run [50288442076](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50288442076) PASS: 6/6 previously open synthetic probes. Instrumentation ran only against the separate exact-source `.qa.media` disposable debug identity; the signed candidate was separately installed/launched offline and not instrumented. No real accounts, provider downloads, or user data were used.
- Published report and evidence: [Attempt-03](https://github.com/NyxorLabs/BookFetch-QA/blob/3ca9e81f89ab5d63ef6c3c2190b55fa5b8eda799/android/1.2.0-alpha.87.3-qa/attempt-03/REPORT.md). Attempt-01/02 history remains unchanged.
- Physical-device/live-provider acceptance is NOT TESTED. Attempt-01 LitRes session-file deviation needs owner assessment; its invalid DataStore snapshot remains unverified. Attempt-02 synthetic restore does not retroactively restore it. RC **HOLD**.
- Next: retain this status and defer physical/live-provider gates to the separately planned pre-release stage; do not rerun the six successful synthetic probes absent a new defect or explicit request.

## TRANSFER-002A — alpha.88 (19.12.2026)

- Work branch `qa/transfer-alpha88` is based on the exact signed alpha.87.3 source `51d7170415b0e512dac1b41c7440338dc3d9a765`. STORAGE-002 Attempt-03 findings above are carried forward as documentation only; no harness or old QA package changes.
- Found a queue/cache mismatch: Yandex ordinary EPUB and comic CBZ/CBZ-to-PDF have validator-bound single-file partials but the old retention policy required explicit original ebook formats. On transient failures it discarded useful bytes. The queue now retains only a valid partial on network/rate/storage-full failures for these known routes, and reconciles stale single-file progress on startup for paused/interrupted/queued and resumable failed jobs. Current provider access, stored export authorization and exact cache binding/strong ETag/range validation remain required by the existing downloader; no automatic retry after denial or publication uncertainty. Completed outputs, IDs, captured storage snapshots and history remain unchanged.
- Test-first commit `f5ce4c515bc8bfa96a387db07901b9a7ad8229f9`: [targeted RED run](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50428292353), **3/3 expected assertion failures** on the unmodified alpha.87.3 runtime. Tests cover transient vs denied/protected failures, actual validator-bound private partial retention and same-ID/snapshot resume, and rehydration from cache inventory including a missing partial and unchanged completed history. Synthetic handlers do not exercise live Yandex/SAF or the signed APK.
- Candidate `1.2.0-alpha.88-qa`, versionCode 2430. Targeted host regressions plus full combined host suite included in normal five-job prototype CI; CI and signed APK pending. This is the first bounded TRANSFER-002 increment, not a claim that the full reliability or release gate is accepted. Review remaining retry/recovery scenarios after CI; defer physical/live-provider QA to pre-release. RC HOLD.

### TRANSFER-002A — first CI result and host-test correction

[Run 50428722035](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50428722035) on `7e88f22a3c11d1ce642c3fef88977a9ca89cdd02`: **4/5 jobs**, Android instrumentation 69/69 PASS; combined targeted host regression PASS (including the three RED tests); full host regression **277/278 PASS**, failed `AudioDirectoryLedgerTest.rejectsDuplicateAndUnboundedDirectoryRecords`. The unmodified STORAGE-002C2b production ledger explicitly permits up to 12 directory entries, but the older test still expected 4 entries to throw. Correct the fixture to check 12 accepted with an exact round trip, 13 rejected on encoding and decoding, and keep duplicate rejection. No runtime, directory limit or publication logic change in the correction. Signing was skipped after the full host failure, so this test-only repair retains alpha.88 and versionCode 2430. Re-run the five-job CI; RC HOLD.
