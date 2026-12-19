# BookFetch Android — план развития

Базовая версия: [1.0.0 Stable](https://github.com/NyxorLabs/BookFetch-Android/releases/tag/v1.0.0).

Статусы ниже обозначают планируемые работы, а не обещание конкретной даты или состава ближайшего релиза.

| ID | Задача | Статус |
| --- | --- | --- |
| COMICS-001 | Загрузка комиксов | COMICS-001B — DIAG-005: полный временный ZIP и 306 JPEG проверены на TrueNAS; alpha.6: CI PASS, владелец подтвердил загрузку и открытие CBZ в сторонней читалке; полная приёмка перед релизом ожидается |
| COMICS-002 | Экспорт комиксов в PDF | alpha.8 — CI PASS, COMICS-002A PASS по предоставленным CBZ/PDF: 153/153 оригинальных страниц без дублирования и перекодирования; общая приёмка релиза ожидается |
| STORAGE-001 | Имя файла при повторной загрузке | alpha.9 — CI PASS; владелец подтвердил нормальное сохранение на телефоне; полная матрица форматов и хранилищ ожидается |
| STORAGE-002 | Настраиваемые шаблоны пути, папки и имени файла | Запланировано: общие правила либо отдельные для книг, комиксов и аудиокниг; после PROVIDER-001, версия не назначена; [требования](EXPORT-SETTINGS.md) |
| SERIAL-002 | Выбор режима сохранения EPUB-сериалов | Запланировано: отдельный EPUB на эпизод либо один объединённый EPUB (текущий режим); после PROVIDER-001, версия не назначена; [требования](EXPORT-SETTINGS.md) |
| RELEASE-1.1.0 | Приёмка стабильной версии с комиксами | rc.1 — CI PASS, владелец подтвердил скачивание и разрешил выпуск 1.1.0; стабильная сборка и проверка публикации ожидаются; [отчёт](RELEASE-1.1.0.md) |
| AUDIO-002A | Диагностика отсутствующих ссылок на аудиоглавы | Завершено: доступен только ознакомительный фрагмент, подтверждено API и официальным приложением |
| AUDIO-002 | Информирование об ограниченной доступности аудиокниг | Запланировано: понятные ошибки и статусы доступности, версия не назначена |
| PROVIDER-001 | Независимые модули источников и конфигурации APK | Этапы A/B1 — CI PASS (47792202718); B2 — CI PASS (47803116336); B3 — CI PASS (47805555366); B4 — CI PASS (47810948746); C1 — CI PASS (47815504667); C2 — CI PASS (47817209794); C3a — CI PASS (47819437370); C3b — CI PASS (47821804439); C3c1a — CI PASS (47825646606); C3c1b — CI PASS (47827402471); C3c2a — CI PASS (47830778878); C3c2b — CI PASS (47832809718); C4a — CI PASS (47837566935); C4b — CI PASS (47839484431); C4c — CI PASS (47841760662); D1 — CI PASS (47844148175); D2 — CI PASS (47849705093, yandex и empty); D3 — CI PASS (47852688857); F1 — CI PASS (47856292620, реальное обновление yandex → empty → yandex); физическая приёмка перед выпуском; [план](PROVIDER-MODULES.md) |
| SEARCH-001 | Фильтр поиска по типу произведения | SEARCH-001A — CI PASS (47858345872); B — CI PASS (47861001598); [требования](SEARCH-001.md) |
| ANDROID-QA-001 | Физическая регрессия до ЛитРес | [BookFetch-QA #1](https://github.com/NyxorLabs/BookFetch-QA/issues/1): attempt-08: 9 PASS / 1 FAIL / 3 BLOCKED / 2 NOT TESTED на 1.1.1-rc.1; 26/26 synthetic native media PASS. QA-13: [дефект #4](https://github.com/NyxorLabs/BookFetch-QA/issues/4), добавлена отправка одного сохранённого файла через системное меню; rc.2 требует CI и физической перепроверки. QA-01/06/10/11/12 остаются открыты |
| RELEASE-1.1.1 | Подготовка стабильного релиза | CONDITIONAL GO к сборке: rc.4 CI #163 PASS, целевые ручные проверки приняты; финальный CI, сверка артефактов и решение владельца о публикации ожидаются; [решение](RELEASE-1.1.1.md) |
| LITRES-001 | Поддержка ЛитРес | Приостановлено до завершения приёмки ANDROID-QA-001 и решения владельца |
| OPDS-001 | Поддержка каталогов OPDS | Запланировано |
| BUILD-002 | Раздельные versionCode для ABI APK | 1.1.0-alpha.1 — CI PASS; полная физическая проверка и выбор ABI в F-Droid требуют отдельного подтверждения |

## Текущая работа — 1.2.0 (10.12.2026)

**Актуальный порядок работ и критерии приёмки:** [DEVELOPMENT-1.2.0.md](DEVELOPMENT-1.2.0.md).
**Точка продолжения в новом чате:** [HANDOFF.md](HANDOFF.md).
Рабочая ветка `feature/litres-001`. Стабильная `main` не изменяется. После решения владельца от 10.12 промежуточные кандидаты проходят CI, но независимый физический QA выполняется комплексно после завершения всех обязательных работ. Историческая таблица выше сохраняется как журнал; при конфликте актуальный план 1.2.0 имеет приоритет.

| ID | Обязательная задача перед alpha.71 | Цель |
| --- | --- | --- |
| UI-001 | Компактные библиотеки, единые фильтры (D-04) | alpha.70.2.1 — CI #118 PASS, физический QA ожидается |
| UI-002 | Карточки загрузок, прогресс и действия | alpha.70.3 — CI #119 PASS; .70.3.1 — CI #120 PASS, физический QA ожидается |
| UI-003 | Настройки, единый компактный стиль | alpha.70.4 — код внесён, CI ожидается |
| STORAGE-002 | Независимые папки и шаблоны для трёх типов | alpha.87.3-qa: CI PASS 5/5; Attempt-03 — 6/6 synthetic API 29 AVD probes PASS. Физическая/live-provider приёмка и открытые вопросы Attempt-01/02 остаются; RC HOLD; [отчёт](https://github.com/NyxorLabs/BookFetch-QA/blob/3ca9e81f89ab5d63ef6c3c2190b55fa5b8eda799/android/1.2.0-alpha.87.3-qa/attempt-03/REPORT.md) |
| TRANSFER-002 | Надёжность загрузок и восстановления | alpha.88: A — сохранение пригодных частичных EPUB/CBZ и сверка кэша при запуске. [RED 3/3](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50428292353); целевой и полный host PASS; [CI 5/5](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50429445532), Android 69/69, signed APK готов. Независимая приёмка ожидается; RC HOLD. |
| AUDIO-003 | Независимые от исходника профили M4A/M4B/MP3, объединение и разбиение | alpha.70.6 и последующие .70.x |
| SERIAL-002 | Раздельные EPUB эпизоды | Сохранено в плане; не включено автоматически в обязательный состав 1.2.0 |
| RELEASE-1.2.0 | Полный QA, аудит, RC и стабильный выпуск | alpha.71 → RC → Stable |

Alpha.70 D-01/D-05: независимый QA GO, 58 PASS, 0 FAIL, 1 BLOCKED, 1 NOT TESTED. Alpha.70.1 CI #113 PASS; D-02/D-03 реализованы, физическая приёмка отложена до комплексного QA. Смотри актуальный план для оставшихся проверок. Номера промежуточных версий — ориентиры, не обязательство уложить крупную задачу в один коммит.

## COMICS-001 — комиксы

Запрос пользователя 4PDA от 6 декабря 2026 года: скачивание комиксов в PDF или другом формате.

- Изучить представление комиксов в каталоге Яндекс Книг и наличие разрешённого экспорта.
- Определить доступные исходные форматы. По возможности сохранять исходный формат без ненужного преобразования.
- Рассмотреть PDF и CBZ для поддерживаемого материала, если исходные данные и права на экспорт позволяют такую обработку.
- Сохранить порядок страниц, качество изображений и метаданные.
- Включить поддерживаемые форматы в существующую очередь загрузок и раздел «Мои книги».
- Проверить открытие файлов в сторонних читалках.

Результат COMICS-001A/B: [отчёт исследования](COMICS-001.md). По уточнению владельца переносим уже существующую серверную реализацию CBZ в Android. Только готовый архив от источника и подтверждённое право экспорта, без восстановления страниц из читалки. DIAG-005 подтвердил выдачу и целостность одного обычного ZIP на TrueNAS после подтверждения владельцем права экспорта; владелец подтвердил скачивание и открытие CBZ на Android; полная регрессионная проверка и документированная схема экспорта остаются открытыми. PDF и OPDS — отдельные задачи.

Критерий реализации: поддерживаемый комикс успешно сохраняется и открывается офлайн, все страницы доступны в правильном порядке. Не обходить DRM или ограничения доступа.

## COMICS-002 — PDF

Кандидат alpha.7: отдельный формат в задании, выбор для одного комикса и серии, старые задания остаются CBZ. Локальная сборка PDF из проверенного разрешённого ZIP без изменения сетевого адаптера. JPEG без повторного сжатия, поддерживаемые PNG в RGB на белом фоне без сжатия с потерями (до 8 Мп), остальные форматы через CBZ. Сохраняются порядок записей ZIP, разрешение, название и автор. Прогресс по страницам, отмена, проверка PDF через PdfRenderer, штатное сохранение/открытие/удаление. Ограничения размера остаются. Перед релизом проверить реальный PDF в читалке, количество и порядок страниц, метаданные, старую базу, отмену, CBZ/EPUB/аудио, F-Droid. Серверный COMICS-001-SERVER отложен.

## STORAGE-001 — имя повторной загрузки

На телефоне после alpha.8 повторный CBZ получил имя `Павел Пако - Почти 100 привидений.cbz (1)` вместо `Павел Пако - Почти 100 привидений (1).cbz`; файловый менеджер не распознаёт расширение. PDF на скриншоте имеет корректный суффикс. Alpha.9 выбирает свободное имя в доступных записях SAF/MediaStore и проверяет фактическое расширение до записи и после публикации. Legacy использует тот же генератор. Существующие файлы и ссылки не изменяются. При некорректном имени от провайдера откат только нового файла; при неопределённом откате применяется существующая защита publication_uncertain. Проверить повторные загрузки CBZ, PDF, EPUB в пользовательской папке и системных Downloads, сохранность прежних файлов, открытие новой копии. CI alpha.9 [47746803163](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/47746803163) PASS. 7 декабря 2026 года владелец подтвердил: «Сохранение теперь нормально». Целевой дефект закрыт для проверенного сценария; другие форматы, системные Downloads и сохранность старых копий не отмечены отдельно как PASS. Допускается подготовка rc.1, стабильный релиз требует общей приёмки.

## AUDIO-002A — отсутствуют ссылки на аудиоглавы

07.12.2026: скриншот владельца показывает ошибку `audio_export_unavailable` на этапе metadata для «Самая страшная книга. Черные легенды», качество MAX, MP3 VBR V4. Другая задача (101 глава) находится на этапе загрузки/проверки главы. В 1.1.0 исходники AudioExport, YandexAudioDownloader, AudioQuality не изменены относительно v1.0.0 (проверено сравнением GitHub); CI 47752544341 PASS, релиз v1.1.0 опубликован. Версия конкретной установки по скриншоту не установлена.

AudioExport.chapters возвращает один общий код при отсутствующем/пустом/слишком большом массиве tracks/chapters, отсутствующем объекте offline, отсутствии пригодных вариантов поддерживаемого качества или неподдерживаемой прямой ссылке. Одной неподдерживаемой главы достаточно для отказа всего задания. MAX уже проверяет MIN при отсутствии подходящего MAX. Это не доказательство наличия DRM, сетевого отказа или ошибки MP3. Уточнить доступ к конкретному произведению в официальном приложении, сравнить поведение серверного приложения без изменений и, при необходимости, добавить безопасную диагностику структуры метаданных (тип списка, число глав, позиция и причина отказа, наличие разрешённых вариантов; без токенов, URL и содержимого книги). Не ослаблять проверку доступа/защиты и не пропускать главы молча. Не менять стабильный релиз без отдельного подтверждения.

### Итог AUDIO-002A и задача AUDIO-002

07.12.2026: AUDIO-DIAG-001–003 on TrueNAS for «Самая страшная книга. Черные легенды»: can_be_listened=true, 28 tracks; no offline/download variants and no book-level export. Track 1 available (3532 s), track 2 partial-available (2040 of 2830 s), tracks 3–28 unavailable. Only the first two have streaming M3U8 references. Official app screenshot shows a free excerpt, separate purchase from 498 RUB, and inclusion in subscription from 25 December. The API response and official UI agree: full access is not currently offered under the account's subscription. No download transport or transcoding defect established. Do not infer export rights from listening access.

Planned: classify explicit per-track availability and distinguish preview-only, incomplete access, and full listening access without suitable authorized offline files. Provide localized RU/EN messages before transfer; explain that complete access is required and that export must be authorized. Show availability in search/details only when supported by reliable source fields; unknown remains unknown. Do not guess subscription dates or prices, infer purchase requirement solely from missing links, reconstruct streams, silently skip chapters, or weaken access/protection checks. Add synthetic regression tests for 1 available + 1 partial + 26 unavailable, mixed availability, missing/unknown availability, fully accessible tracks without offline references, valid complete authorized exports, and explicit denial. Preserve existing queue/retry behavior and valid audio exports. No runtime or version change in this documentation commit. Target version to be agreed separately.

## LITRES-001 — ЛитРес

Поддержка нового источника, ранее заявленная в README. Запрос 4PDA подтверждает интерес к этой возможности.

- Изучить доступные интерфейсы, авторизацию и разрешённые форматы экспорта ЛитРес.
- Определить поддерживаемые сценарии для электронных книг и аудиокниг.
- Интегрировать поддерживаемые сценарии в существующий поиск, настройки источников и очередь.
- Проверить сохранение и открытие файлов на Android.

## OPDS-001 — OPDS

Добавить поддержку OPDS 1.x/2.0 с разрешёнными приобретениями и загрузками. Детали интеграции определить отдельно.

## BUILD-002 — варианты APK

Назначить отдельные versionCode пяти самостоятельным вариантам APK с сохранением общего applicationId и действующего сертификата. Все коды нового релиза должны быть выше максимального кода предыдущего; порядок кодов должен обеспечивать выбор совместимого варианта в F-Droid. Проверить обновление существующей установки 1.0.0. Первый кандидат 1.1.0-alpha.1: universal 1040, armeabi-v7a 1041, arm64-v8a 1042, x86 1043, x86_64 1044. Следующий базовый код — 1050 или выше. Стабильный релиз 1.0.0 не перевыпускать.

## Порядок работ

Приоритеты и целевые версии для новых функций утверждаются отдельно. Поддержку комиксов и ЛитРес сначала исследовать на предмет технической осуществимости и разрешённых способов экспорта. Серверный BookFetch этим планом не изменяется.

## DOWNLOAD-SIZE-001 — Remove fixed download byte quotas
Removed the previous 100 MiB archive, 512 MiB audio chapter and 4 GiB audiobook byte quotas across transfer, partial/resume caches, merge, PDF output and audio publication ledger. Known-length staging checks actual free space; counters stay Long with checked accumulation. Ordinary larger archives use a size-proportional expansion budget, not the former fixed 300 MiB aggregate ceiling. Structural/resource safeguards remain (entry counts, image dimensions/individual image size, metadata and XML bounds, chapter/episode count, media parser and classic PDF xref constraints). No provider authorization, protected-content policy, cache ownership, cancellation or rollback changes. Actual large-file/phone acceptance and CI pending; do not infer QA-11 PASS from this change.

## NETWORK-001 / NOTIFY-001 — Recovery and consistent notifications
Owner reports rc.2 network error on export metadata after reconnect (one of 80 chapters retained), and a different notification appearance for download versus conversion. rc.3 adds bounded retry to audio metadata/playlist requests, classifies transport reads separately from storage writes, preserves explicit provider denials and cancellation, and enables pause/system requeue during metadata retry. Single-job transfer notifications reuse the conversion compact/expanded layouts with actual chapter and overall progress; no invented transfer ETA. Multi-job summary unchanged. Root cause of the device failure remains unconfirmed without device logs; CI and physical retest required.

rc.4 addresses the rc.3 device report: native builder progress duplicated the overall custom bar; the collapsed view contained only overall progress. Single-job notifications now use only custom progress, with independent chapter and overall bars in both layouts when chapter progress applies. Conversion timing and multi-job summary are preserved. Owner confirmed recovery and notification fixes on rc.4; CI #163 succeeded. Targeted manual retest accepted; full independent QA-10 evidence remains incomplete. See [QA #1](https://github.com/NyxorLabs/BookFetch-QA/issues/1).

## TRANSFER-002B — alpha.89-qa (2440)

Branch `qa/transfer-alpha89` from alpha.88 handoff e71cf2f. [RED](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50430512324) reproduced HTTP 408 and local I/O misclassification. Retry explicit transient network failures after 5/15/30 seconds for original single-file exports, Yandex EPUB/comics, serial metadata and individual episode requests. Original exports resolve a fresh grant per attempt. Range reuse requires the existing matching binding, strong validator and exact range. Serial retries restart only the current incomplete episode. Pause/cancel remain available during backoff. No retries for HTTP 429, access refusal, validation, disk failures or final publication. No DB or audio policy changes. Synthetic regression includes exhaustion, manual resume and automatic recovery. [CI 50430911601](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50430911601) at `f9fbf99011c480d62659a9b9ae84ccff332dab2b` PASS 5/5, full host suite PASS, API 29 instrumentation 69/69 PASS. [Signed QA artifact](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50430911601/artifacts/17285804154), [LAME source](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50430911601/artifacts/17285988796). Android recovery fixture uses simulated HTTP and skips real backoff time. Physical and live-provider acceptance deferred. Next planned UI step is UI-084. Attempt-01 LitRes/DataStore review remains open. RC HOLD.

## UI-084 — 1.2.0-alpha.90-qa (2450)

Branch `qa/ui-alpha90` based on alpha.89 handoff 1ebb896. [Baseline](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50432330341) reproduced hidden Settings content in a short window (requested 520 × 280 dp, actual bounds unverified) with 200% font and missing accessibility headings. Short landscape windows from 400 dp use a scrollable labeled rail capped at 38% width. Smaller short windows limit compact bottom navigation height. Consume scaffold padding and respect system bars and cutouts. Avoid repeating selected rail labels and expose settings sections as headings with expanded state. Tests cover tab roles, labels, touch bounds, selection, visible content in both themes and settings semantics. CI 69/70, superseded by alpha.90.1. Physical TalkBack speech, OEM system bars, live providers and Attempt-01 review remain open. RC HOLD.

### UI-084 — alpha.90.1-qa (2460)

[Alpha.90 CI](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50433054108) instrumentation 69/70. Settings became visible and the heading test passed. The layout assertion assumed a side rail without verifying the constrained frame width. Scale fixtures to the AVD, explicitly verify their bounds, exercise 520 × 280 dp side navigation and 320 × 280 dp bottom navigation in both themes at 200% font, and assert non-overlap on the appropriate axis. Runtime layout unchanged from alpha.90. [CI 50433863874](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50433863874) on `d0b05ab3478f685b1fb4572d04451e2fef989202` passed 5/5 jobs, including 70/70 isolated API 29 tests. [Signed all-provider QA APK archive](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/50433863874/artifacts/17286614024) for `ru.nyxor.bookfetch.qa`, versionCode 2460. The signed build was not installed in this step. Next UI-AUDIT-003. Physical device acceptance including TalkBack speech and OEM bars, live providers and Attempt-01 LitRes/DataStore review remain open. RC HOLD.
