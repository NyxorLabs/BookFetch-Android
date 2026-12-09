# YANDEX-SEARCH-001 — alpha.47 QA
- Base: alpha.46 CI #75 PASS.
- Existing Yandex GraphQL Search request and result normalization unchanged. Only empty types is established; no unverified server categories or filters are advertised.
- Source-neutral localCategories capability lets unified search plan an unfiltered provider request before transport, only for declared categories. All other options must remain supported unchanged; never retry a rejected filtered request as unfiltered.
- Raw loaded pages, cursor and limits remain separate per provider. UI projects only matching results and explicitly labels the source as local filtering. No server count is inferred, and the next page remains accessible after zero matching items.
- Yandex-only builds keep the previous UI for now; mixed-source unified UI uses the adapter. Existing series, serial and download actions are not modified.
- Tests: adapter with synthetic intercepted GraphQL response, mixed local/server paging, rejection of unsupported filters. CI adds the Yandex test step. Live combined QA and server type capability investigation remain open.
