# SEARCH-UI-001 — alpha.44 QA
- Base: alpha.43 QA, CI #72 / 48381545429 PASS.
- Existing screen hosts the unified state when at least one source advertises migrated server categories; Yandex-only legacy builds retain existing search and local category behavior until Yandex migration.
- Select one or multiple installed sources; persist IDs via DataStore. Missing/stale selections resolve to installed sources. Query, request state and results are not persisted to disk.
- Common request, union of available categories/filters, source-reported counts and facet states. Unsupported sources report an independent error, with no broadened fallback. Changing draft settings does not relabel old results or enable pagination for a different request.
- Results retain source IDs; shared existing dialogs/actions resolve the provider of the actual result. UI keys include provider identity. Per-source retry and pagination preserve existing results. No new export behavior or entitlement logic.
- Detailed person/series pages and their public metadata mapping are deferred; Yandex adapter is deferred. Legacy Yandex tests remain. Physical UI and live multi-source acceptance pending.
