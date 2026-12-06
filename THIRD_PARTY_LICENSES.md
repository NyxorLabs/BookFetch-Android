# Third-party components — distribution review

Third-party components retain their applicable original licenses. PolyForm Noncommercial does not replace those licenses.

| Component | Evidence / terms |
| --- | --- |
| stepan163s/yandex-book-api | MIT; exact retained notice at app/src/main/assets/licenses/yandex-book-api.txt |
| LAME 3.100 | Applicable upstream LGPL and file-level notices; unmodified exact source archive, COPYING, LICENSE, SOURCE.txt and build/replacement recipes supplied with native candidates |
| AndroidX, Compose, Material3, Room, DataStore | Review exact resolved artifacts and their notices before stable release |
| Kotlin and related runtime | Review exact resolved artifacts and their notices before stable release |
| OkHttp 4.12.0, Coil 2.7.0 | Review exact resolved artifacts and their notices before stable release |
| Yandex ID authsdk 3.1.3 | Review exact artifact and applicable SDK distribution terms before stable release |
| Other transitive runtime dependencies | Review complete resolved releaseRuntimeClasspath, including nested notices and obligations, before stable release |

This is a review register, not a complete license inventory or certification. Build tools and test-only dependencies are not assumed to be bundled in the release APK. CI records the resolved release dependency graph for follow-up review. Obtain exact notices from the applicable versions; preserve required notices in distributed binaries and accompanying material. No provider authorization or third-party rights are inferred from this file.
