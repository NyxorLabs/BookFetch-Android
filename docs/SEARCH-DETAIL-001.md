# SEARCH-DETAIL-001 — alpha.45 QA, initial catalog card
- Base: alpha.44, CI #73 PASS.
- Unified search has a details dialog for each result, including persons and series. It shows already available catalog fields immediately, with no additional metadata API request.
- Optional normalized fields: subtitle, language, publication date, minimum age. Existing cover, credits, series membership and position, item count and edition identity are displayed.
- Evidence: BookFetch-QA litres/search-002b/20261209T184037Z.json and litres/series-001/20261209T174101Z.json.
- Authenticated metadata refresh, descriptions, ratings, additional person/series data and series navigation remain deferred. No changes to authentication, transfer or export.
- Unit tests cover normalization and malformed optional fields. CI and physical UI acceptance pending.
