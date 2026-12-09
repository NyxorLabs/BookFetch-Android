# LITRES-004A: Foundation API authentication

Linux QA AUTH-017 and AUTH-018 confirmed password sign-in, positive profile ID and independent-process session restoration. LIBRARY-004B confirmed two personal library collections (17 items in the test account).

This change introduces an isolated, synchronous Kotlin adapter for the same authentication sequence with a supplied, authorized application ID. No application ID, user credential, cookie or session value is embedded in production code. Fixed HTTPS destinations, no redirects or automatic connection retries, stop on HTTP refusals or CAPTCHA/MFA. Verified session includes current SID, supersid, profile ID and scoped cookies; restore checks that the account is unchanged.

This is an implementation stage, not a release. The adapter is not yet wired to account UI, persistent storage, search or downloads. Existing CataLit and WebView prototypes remain unchanged. Next: separate encrypted Foundation session envelope and QA UI wiring. Unit tests use only synthetic responses. Live Android authentication and build results still require verification.

## LITRES-004B

Foundation sessions now have their own bounded, versioned AES-GCM envelope, Keystore alias and AtomicFile in noBackupFilesDir. Cookie domain, path, host-only, Secure, HttpOnly, expiry and persistence flags are retained; expired cookies are discarded. No passwords are saved. The account controller serializes sign-in, restoration and local logout, checks matching account and app ID, persists the refreshed session after verification, and reports storage failure instead of success if saving fails. No automatic password fallback or retry. A saved session is not proof of server validity. Local logout does not revoke the remote session.

Eight additional synthetic tests cover cipher and account controller. Android Keystore/AtomicFile behavior on a physical device, real network and UI wiring remain unverified. Next: LITRES-004C. No app ID embedded and no version bump.

## LITRES-004C — 1.2.0-alpha.8-qa

Only the isolated QA APK (ru.nyxor.bookfetch.litresqa, code 1270) uses FoundationAccountUi. The tester enters the assigned application ID locally. Password is held only in transient UI/request memory, cleared from the field before submission, and never saved. The verified session stores its application ID for password-free restoration. First presentation checks a saved session once; explicit verification and local logout are available. No automatic password fallback. Existing release configuration, provider matrix and persistent QA signing are unchanged. Search and downloads remain disabled. The previous website session is not imported. Device acceptance: sign in, close/force-stop and reopen, verify same-account restoration without password, clear local session, reopen signed out. Stop on server refusal or challenge.

## LITRES-004D — 1.2.0-alpha.9-qa

The owner confirmed live Android sign-in with alpha.8 and requested a fixed registered application ID (1). The account adapter now supplies that ID for sign-in and restore, and rejects sessions belonging to another app ID before any network call. Existing alpha.8 sessions for ID 1 remain compatible without a storage migration. The sign-in UI removes the application ID field and adds a localized show/hide password control; password remains hidden by default and is cleared and masked again upon submission. Search and downloads remain disabled. CI and device regression tests are pending.

## LITRES-005A — personal library transport

LIBRARY-004B on Linux confirmed both GET endpoints, profile verification, 17 unique works, and no next pages for the test account. Kotlin now implements the two first-page reads with caller-supplied art_groups and limit settings, verifies account identity first, normalizes into BookReference, retains collection membership, deduplicates combined results and persists the latest session on success under the account lock. No arbitrary pagination URLs are followed. Unknown art types stay unknown; a type 4 alone is not a comic classification. Public cover and source links are conservatively validated. Seven synthetic tests added. Exact query values and observed public metadata URL shapes need confirmation before enabling the UI; multi-page retrieval and live device library tests remain pending. No new APK version or enabled UI in this commit. No Yandex changes.

## LITRES-005B — 1.2.0-alpha.10-qa

The owner recovered exact query settings from successful Linux QA: in-progress art_groups=0 and limit=10; my books limit=24. Use these settings and assert them in the synthetic transport test. Add a read-only personal library dialog accessible from the verified LitRes account panel, with All, Reading/listening and My books sections, deduplicated combined view, public covers via host cover loader, titles, people, types, refresh and explicit errors. Only normalized library data and sanitized account outcome enter Compose state. Disallow dismissal while loading; no retries on refusals. Warn if more pages may exist; do not imply the complete library has been loaded. The dialog is temporary QA UI, not the final integrated library/search screen. Unknown types may include PDF/comics. Same package and signing, code 1290. No search/download or Yandex changes. Live phone data, cover formats and multi-page navigation still require QA.

## LITRES-005C — 1.2.0-alpha.11-qa

Phone screenshots confirm 17 items, collection switching, authors, audiobook types and narrator. Covers absent and the type-4 comic remains unknown. Local HAR diagnostic confirms all 17 cover_url values are root-relative /pub/c/cover/{id}.jpg. Normalize that exact shape to the previously observed public cdn.litres.ru origin, preserving HTTPS and path restrictions, and add a regression test for relative covers and rejected URLs. Wrap collection selectors into two rows to avoid horizontal clipping. The type-4 comic uses an ordinary /book/ path and the library payload lacks explicit genre fields, so do not equate all type-4 items with comics. Genre-based enrichment remains pending. Device cover rendering and selector layout require verification. No change to session storage, signing or Yandex.

## LITRES-006A — public search and edition metadata

Port the validated Linux litres-web-client-v2 public HTML client to Kotlin. Stateless HTTPS GET, fixed public website hosts, no account session or private media access, no redirects or retries, sequential detail enrichment with one-second pacing. Search deduplicates editions by ID and retains text/audio distinction. Metadata uses matching edition JSON-LD and the work's genre section; known comic genres can upgrade a text/unknown type to ComicBook. Do not classify all type-4 items as comics. No guessed pagination. Seven synthetic tests cover parsing, URL policy, genre discrimination and transport failures. jsoup 1.24.1 (MIT) and Android NIO desugaring 2.1.5 are scoped to LitRes builds; audit and retain original dependency licenses before distributing this build. References: https://jsoup.org/download, https://jsoup.org/license, https://github.com/google/desugar_jdk_libs. Existing UI remains unchanged until CI and next integration stage. No APK version bump. Live Android search and unknown-type enrichment in library not yet enabled.

## LITRES-006B — 1.2.0-alpha.12-qa

Enable the public catalog only in the isolated signed QA APK. Existing host search screen and filters handle LitRes results without source-specific host changes. Library enrichment shares the public catalog adapter, fetches only unknown-type works, deduplicates requests across collections, retains authenticated library metadata and pagination state, and stops on the first public transport failure. A failure leaves the library intact and displays a metadata warning; it does not change account verification. Two synthetic regression tests. No downloads or pagination enabled. Device acceptance: update without uninstall, check library count and comic classification, search for known text/audio and comic works, verify covers, authors, filters and public source link. No stable branch changes. Dependency license audit remains pending.
