# LITRES-004A: Foundation API authentication

Linux QA AUTH-017 and AUTH-018 confirmed password sign-in, positive profile ID and independent-process session restoration. LIBRARY-004B confirmed two personal library collections (17 items in the test account).

This change introduces an isolated, synchronous Kotlin adapter for the same authentication sequence with a supplied, authorized application ID. No application ID, user credential, cookie or session value is embedded in production code. Fixed HTTPS destinations, no redirects or automatic connection retries, stop on HTTP refusals or CAPTCHA/MFA. Verified session includes current SID, supersid, profile ID and scoped cookies; restore checks that the account is unchanged.

This is an implementation stage, not a release. The adapter is not yet wired to account UI, persistent storage, search or downloads. Existing CataLit and WebView prototypes remain unchanged. Next: separate encrypted Foundation session envelope and QA UI wiring. Unit tests use only synthetic responses. Live Android authentication and build results still require verification.
