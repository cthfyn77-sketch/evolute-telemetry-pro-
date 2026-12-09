# Evolute Telemetry Core — implementation status

Status: IN PROGRESS. Core migration wave 1 is committed; this branch is still not an approved baseline or field-verified. This branch is a development candidate, not an Approved Baseline and has not been field-verified.

## EvaAssist gateway
- The Android application now uses the explicitly named EvaAssist gateway module and telemetry source.
- The gateway's HTTP client targets `https://app.evassist.ru`; it performs SMS authentication, token refresh and read-only telemetry retrieval.
- The collector writes the complete redacted RAW response before normalized local samples are made available to the presentation layer.
- No vehicle-control commands, GPS (phone or vehicle), Termux bridge or EVACONNECT server integration are used.
- Legacy internal Python package naming is retained only as a vendored protocol-client implementation detail; the active Android gateway is `evaassist_android`.

## Analytics architecture
- Range forecast and dashboard consumption are owned by Kotlin Core analytics. Range uses the latest three valid real 1-km SOC-decrease intervals; until three are available, the OEM remaining-range value is used. Dashboard consumption uses accepted current-trip SOC/odometer intervals or a distance-weighted average across the latest 20 valid completed trips. Nominal battery capacity is 52 kWh.
- Python remains a transport/authentication implementation detail only; application analytics do not execute in Python.

## Existing Core collection and local history
- CollectorService delegates polling and retry policy to Core Collection Manager.
- RAW observations are persisted locally in SQLite before quality assessment.
- Duplicate observation IDs with matching payload digests are skipped; conflicting digests are rejected.
- Data Quality remains separate from RAW persistence. Invalid SOC/odometer observations remain in RAW and are excluded from normalized samples.

## Remaining migration work — not complete
- Battery-history analysis has now moved into the `core-analytics` JVM module. Battery consumption, trip reconstruction, charging-session reconstruction, driving-efficiency, home mileage, dashboard consumption and trip-consumption presentation algorithms are owned by Core modules. The Android UI no longer calls the Python analytics module; Python remains only as the EvaAssist authentication/transport adapter.
- Full Presentation Model and Diagnostics integration into the UI is incomplete.
- Durable Operation Registry, Configuration Repository and Audit Trail are pending.
- Cryptographic Safety Token issuance/verification and Android Keystore adapter for those tokens are pending.
- Cryptographic package-signature verification in the abstract update module is pending.
- Durable Trip/Charging repositories and restart-safe active session state are still pending; charging history is currently reconstructed from persisted cable-state observations.
- Contract schemas and consumers for all 28 contracts are not complete.
- Backup/restore, migrations, retention policy, RPO/RTO and numeric NFR remain incomplete.
- Trip start is based only on ignition ON plus parking OFF; trip stop is based on ignition OFF or parking ON. READY, a 500 m threshold and GPS are not used for trip boundaries. Vehicle signal semantics, freshness and update frequency still require field verification.
- Android platform matrix and background-execution behavior require device testing.

No vehicle-control commands are implemented or permitted. The branch must not be treated as production-ready until the remaining migrations, Android verification, and in-vehicle field checks pass.
