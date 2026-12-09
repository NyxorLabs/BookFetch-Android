# SEARCH-SERIES-001 — alpha.46 QA
- Base: alpha.45 CI #74 PASS.
- Series search entities retain an explicit provider-scoped native series identity. Book cards link to their reported memberships.
- The series view initially projects only confirmed members already loaded in search. Groups: text, audio, comics; ascending source position, unknown last. Different provider or series ID is never merged.
- When a confirmed member exists, the user can load the series using the existing provider seriesForBook operation. No new endpoints, authentication changes or title-based discovery. Partial responses retain known members and remain visibly incomplete. Standalone series without any confirmed member show a limitation, not an invented list.
- Navigation uses a stack: search → series → member details → back. Series list state survives member details. Search state and scroll are untouched. Existing legacy screen and export flow unchanged.
- Four host unit tests plus entity normalization assertions. Full standalone discovery (no known member), person details and physical UI acceptance remain open.
