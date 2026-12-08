# LitRes website QA (alpha.7)

The official website sign-in worked on the physical phone. The separate
Foundation API probe returned an HTTP refusal or rate limit. Do not retry
that probe or attempt to reproduce first-party application credentials.

This candidate removes the separate probe from the active UI and exposes
fixed website links for home, genres and My Books. The website itself is
responsible for sign-in and access. Native catalog search, library sync
and downloads remain unavailable. No session tokens are extracted.

QA:
1. Install alpha.7 over alpha.6; do not uninstall or clear app data.
2. Open the website and inspect the profile to check session continuity.
3. Open Catalog and My Books via provider shortcuts.
4. Force stop and reopen; inspect profile and My Books again.
5. Check back navigation and local cleanup only after completing the
   session persistence checks. Cleanup is destructive for QA web data.

Stable package and signing key are unchanged. QA signing is pinned by CI.
