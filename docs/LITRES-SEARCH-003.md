# LITRES-SEARCH-003 — alpha.43 QA
- Base: 0d2fa445164d795910ad91b7921727e9d34bbc74, CI #69 / 48374724553 success.
- New common search entry: ALL explicitly requests text_book, audiobook, person, series. TEXT_AND_COMICS is a combined category; PERSON does not assert an author role. Legacy search stays text/audio until SEARCH-UI-001.
- Confirmed source filters: single text/audio format, single ru/en language, high-rated and exclusive. No subscription/purchased/abonement, unverified sorting, multi-language, or page-size override. Filter state and counts are reported from facets; a mismatch fails closed. Combinations beyond the recorded QA probes are not live-verified.
- Counters come from extra.counters; all is scoped to requested types; no exact text-only or comic-only count. Cursor comes only from increasing next_offset.
- Person and series references have namespaced IDs; details/navigation, their public image/link mapping, and UI integration are deferred. They cannot be downloaded.
- Evidence: [002A](https://github.com/NyxorLabs/BookFetch-QA/blob/main/litres/search-002a/20261209T183832Z.json), [002B](https://github.com/NyxorLabs/BookFetch-QA/blob/main/litres/search-002b/20261209T184037Z.json), [002C](https://github.com/NyxorLabs/BookFetch-QA/blob/main/litres/search-002c/20261209T184252Z.json), [002D](https://github.com/NyxorLabs/BookFetch-QA/blob/main/litres/search-002d/20261209T184722Z.json).
- CI and physical acceptance pending; no stable release or changes to Yandex/downloads.
