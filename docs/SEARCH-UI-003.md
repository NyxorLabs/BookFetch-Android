# SEARCH-UI-003 — alpha.49 QA
Base alpha.48 CI #78, 5/5 PASS; user screenshots show compact cards, 20/200 pagination, filter dialog. Physical filter application and quick action still require acceptance.
- Categories wrap in multiple rows via FlowRow, no horizontal scrolling. Short labels and server counts only for a matching single-source unfiltered request. Multi-source totals are not inferred.
- Shorter filter note, Russian label for English language filter (UI language self-name unchanged), compact search app bar and left-aligned source selector.
- Independent accessible quick download/queue action on compact cards; existing confirmation and provider eligibility checks unchanged.
- Separate debug package ru.nyxor.bookfetch.searchqa for combined public catalog search. Existing authenticated LitRes QA package and signing remain unchanged. Combined build uses existing public LitRes catalog only; no authenticated LitRes transfer path enabled. The ordinary debug signature may differ across CI runs; use only for search acceptance, not upgrading stable or authenticated QA.
- New host count-scope test and narrow viewport Compose test. CI builds combined artifact; actual phone acceptance and execution of the new layout instrumentation test remain pending.
