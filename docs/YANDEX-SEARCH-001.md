# YANDEX-SEARCH-001 — alpha.47 QA (updated after review of live research)
- Base: alpha.46 CI #75 PASS.
- Research conversation: https://chatgpt.com/c/6b19a3ef-6d8c-83eb-9673-4c8c14ef6aed (2026-12-09). Live GraphQL SearchParamsInput types confirmed: TEXTBOOK, AUDIOBOOK, SERIES, AUTHOR, NARRATOR, BOOKSHELF, USER, COMICBOOK, SERIAL. OR combinations and cursor paging (25 rows/page, 50 without duplicates) confirmed. No server totals or sorting established.
- Unified Yandex search sends server categories for the existing normalized book/series kinds. TEXT_ALL maps to TEXTBOOK + SERIAL; TEXT_AND_COMICS adds COMICBOOK. Legacy search still uses empty types. AUTHOR/NARRATOR/other non-book entities need separate response normalization before exposure.
- No unsupported filter or sort is silently dropped. Unexpected normalized type fails closed. No totals are fabricated.
- Generic explicit local projection support remains in core for future sources, but Yandex does not advertise it. Yandex-only builds now meet unified screen capability selection; legacy screen retained for legacy providers.
- Tests: intercepted fixture GraphQL requests, type mapping and pagination, unsupported options, mixed local/server engine regression. No new transport endpoints, account or export changes. Live combined QA pending.
