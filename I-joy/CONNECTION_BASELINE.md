# EvaAssist connection baseline

Перенесённые исходные файлы скопированы без изменения содержимого из состояния репозитория `cthfyn77-sketch/evolute-telemetry-pro-`, commit `e65ff1a08985297043c699354b5e0c6fdc99ff91` (commit message: `Match EvaAssist API client byte-for-byte with 0.4.1`).

| File | Source blob SHA-1 |
|---|---|
| `app/src/main/java/com/evolute/telemetrypro/data/ApiClient.kt` | `2c7953eabc592677793978e8b805cf0c9d1c8ee1` |
| `app/src/main/java/com/evolute/telemetrypro/data/KeystoreTokenStore.kt` | `b529226cbcc8329e780beeb2ce7e1a8f76be97cd` |
| `app/src/main/java/com/evolute/telemetrypro/PhoneNumberNormalizer.kt` | `fba2f752ab5922f7629b1cf53a069163d81c5974` |

Destination files:

- `I-joy/app/src/main/java/com/evolute/telemetrypro/data/ApiClient.kt`
- `I-joy/app/src/main/java/com/evolute/telemetrypro/data/KeystoreTokenStore.kt`
- `I-joy/app/src/main/java/com/evolute/telemetrypro/PhoneNumberNormalizer.kt`

The Kotlin package declarations and file contents are preserved exactly. Do not refactor, rename, reformat, or otherwise edit these files as part of I-joy feature work. Add new adapters outside this source set or in separate files.

The source repository also contains Python EVACONNECT tooling. It is not the Android app's connection path: the native Android client above uses `HttpURLConnection`, Android platform TLS, and the Android Keystore.
