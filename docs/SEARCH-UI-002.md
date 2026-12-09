# SEARCH-UI-002 — alpha.48 QA
Base: alpha.47 CI #77 PASS. Physical screenshots: "дозор", LitRes 10/200 and audio 10/68; card opens; pagination, downloads and filters not yet verified.
- Search header: compact source selector, query and horizontally scrollable category chips; category is submitted to the provider.
- Filters are available after successful search, scoped to the submitted request. Apply issues new first pages for the same query/category/selected sources, with independent cursors and explicit unsupported-source status. New searches reset filters; editing draft inputs never changes the active result request. No unsupported filter is dropped.
- Compact clickable result cards; full metadata, original source, existing download confirmation, queue status, serial and legacy series actions in detail dialog. Legacy-only provider screen unchanged.
- Compact per-source summary; unknown totals remain unknown. Server category counters are still held in the response state, no longer repeated in the result header.
- Existing search/queue navigation and source ownership retained. Unit test for refine/reset and cursor scope added. Physical compact layout and real filtered requests remain pending. No new endpoints or export changes.
