# COMBINED-QA-001 — alpha.54

Owner decision: future primary QA APKs contain all currently implemented sources (Yandex Books and LitRes). Keep module boundaries and the four compile configurations. This replaces the previously search-only combined artifact as the primary phone QA path.

- Build all with the existing explicit authenticated LitRes QA flag and persistent dedicated QA signer, package ru.nyxor.bookfetch.litresqa, version 1770 / 1.2.0-alpha.54-qa. Display label BookFetch QA.
- Preserve the installed LitRes QA package, certificate, account store, Room schema and cache paths. No production signing or release configuration changes. Production app remains separate and unchanged.
- Both existing provider modules use their existing authentication and authorized download paths; no export predicate, DRM, API, or transfer changes.
- Primary CI artifact BookFetch-All-1.2.0-alpha.54-qa includes staged MP3 libraries and notices; existing signer/identity verification stays mandatory. Independent provider compilation and tests continue. Search-only .searchqa stays available for public catalog diagnostics.
- Phone acceptance: update prior signed QA without uninstall; verify LitRes session, settings, files and queue; sign into Yandex separately (SDK support for QA package/certificate must be confirmed on-device); test independent logout, simultaneous catalog use, one permitted text and audio export per provider and mixed queue. Do not copy stable-app credentials.
- No author/narrator feature in this build: establishing a single full-featured QA composition takes precedence. Continue person navigation next.
- CI and physical acceptance pending. Stable main untouched.
