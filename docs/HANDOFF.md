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
- Последний кодовый коммит alpha.70.4: 3a178b40e40992a174920d8881d9954d0c636d91; последующие изменения плана не повышают версию. Предыдущий проверенный коммит: bae2b0010c9b1b1839eb233dd6a0993c7e0bf608 ([CI #120](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48622581538) PASS).
- [CI #113](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48610282349): success (проверено 10.12.2026).
- Alpha.70: [QA GO](https://github.com/NyxorLabs/BookFetch-QA/blob/0826a8002aa156d0d85e398ea5c66d6e1ebee6a5/android/1.2.0-alpha.70/attempt-01/REPORT.md), D-01/D-05 закрыты, 58 PASS, 0 FAIL, 1 BLOCKED, 1 NOT TESTED.
- Alpha.70.1: D-02/D-03 реализованы, CI PASS, физический тест не выполнен по новому решению владельца; объединённый QA позже. Восстановление позиции ограничено вновь полученными записями; дополнительные страницы не загружаются автоматически.
- Alpha.70.2 UI-001: адаптивные фильтры, сортировки по источнику/А–Я/Я–А/первому указанному автору, видимые предупреждения. CI #115 FAIL: 22/23 instrumentation PASS, sort menu test missing TITLE_DESC. Все четыре варианта сборки PASS. Добавлен общий Column; CI #116 instrumentation PASS, signed all-provider APK FAIL из-за versionCode 2021 (base должен быть кратным 10). Alpha.70.2.1: base 2030, единые подписи скачивания по типу произведения; CI #117: instrumentation PASS, signed APK preparation FAIL (old resolver rejected three alpha components). Parser fixed, accepts numeric alpha suffixes of arbitrary depth and validates ABI base before build; CI #118 PASS, signed QA APK produced. Физический тест отложен. Alpha.70.3 UI-002: компактные общие карточки загрузок, меню удаления, сохранены подтверждения/ошибки/ETA, новые UI тесты; [CI #119](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48620703538) PASS. Alpha.70.3.1: UI-005 rotation handling, STORAGE-PRESENCE-001 presence-only check and confirmed redownload, CI #120 PASS; ограничение: метаданные URI могут быть устаревшими, недоступность не считать удалением. Alpha.70.4 UI-003: шесть раскрывающихся групп настроек, общие разрешения, прежние настройки сохранены, CI ожидается. Следующий шаг: проверить [CI #121](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/48624550550), затем UI-006 (alpha.70.4.1 — стабильная высота карточек и компактное меню удаления), STORAGE-002, AUDIO-003 и AUDIO-004 (точечное восстановление недостающих аудиофайлов). Все три новых замечания владельца OPEN и обязательны до alpha.71; подробности в DEVELOPMENT-1.2.0. Alpha.71 только после реализации и CI.
- Не начинать новый полный физический прогон после каждой сборки; владелец утвердил комплексный OpenCode QA после всех исправлений и функций, включая настройки и аудио.
- M-10/M-11 и переход для ранее скачанного произведения остаются непроверенными на телефоне. Реальные загрузки отдельно согласовать.
- Независимая QA-модель: OpenCode + ADB, отчёты в BookFetch-QA. CI и разработка через GitHub. Context7 — документация; Superpowers — анализ и тестирование; Product Design при наличии подходящей среды — UI. Отсутствие прямого доступа к телефону не выдавать за физическую проверку.
- Не добавлять читалку, аудиоплеер, прогресс чтения, фильтры статусов. Остальные пожелания не забывать: ROADMAP и EXPORT-SETTINGS.

## Правило хранения
ROADMAP — долговременный перечень, DEVELOPMENT-1.2.0 — текущие обязательства релиза, HANDOFF — оперативная точка продолжения, BookFetch-QA — независимые доказательства. Стабильная main не используется для незавершённых экспериментов.
