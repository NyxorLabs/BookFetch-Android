# Third-party licenses

Third-party material retains its applicable original terms. PolyForm Noncommercial applies only to authorized first-party material, subject to the separate LGPL interoperability permission in [NOTICE](NOTICE.md).

[LICENSE-002 notice text](docs/licenses/THIRD_PARTY_NOTICES.txt) and [resolved dependency inventory](docs/licenses/dependencies.json) record the audit of RC.9, commit `b404afb5d397c198fefd9201b7b68c1538aff260`, CI #108: 142 coordinates, 136 exact binary artifacts and six POM-only entries. The final build retains the original license texts and adds its own version and commit to the notice header. CI rejects a changed resolved coordinate set, missing or changed audited original notices or changed OkHttp public suffix data in any signed APK. These checks are not legal certification.

| Component | Terms |
| --- | --- |
| Yandex Auth SDK 3.1.3 | Apache-2.0, YANDEX LLC attribution |
| stepan163s/yandex-book-api | MIT, original copyright and permission notice |
| AndroidX, Kotlin, coroutines, OkHttp, Okio, Coil and other applicable artifacts | Apache-2.0; additional terms for embedded material retained |
| External Protobuf, ThreeTenBP | BSD-3-Clause |
| Boost-derived Kotlin JVM math | BSL-1.0 |
| OkHttp public suffix list | MPL-2.0; pinned corresponding source URL in notices |
| LAME 3.100 | Applicable upstream LGPL and file-level terms, including LGPL 2.1 or later for gain_analysis.c; original COPYING and full LGPL 2.1 retained |

Official distributions include THIRD_PARTY_NOTICES.txt inside every APK and alongside the APKs, dependencies.json, exact LAME and BookFetch/JNI source archives, original license/notice and build/replacement instructions. See [release assets](https://github.com/NyxorLabs/BookFetch-Android/releases) and [native distribution](native/mp3/DISTRIBUTION.md). A library license does not grant rights to services or content.
