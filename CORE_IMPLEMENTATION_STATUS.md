# Evolute Telemetry Core — implementation status

Status: IN PROGRESS. Core migration wave 1 is committed; this branch is still not an approved baseline or field-verified. This branch is a development candidate, not an Approved Baseline and has not been field-verified.

## EvaAssist gateway
- The Android application now uses the explicitly named EvaAssist gateway module and telemetry source.
- The gateway's HTTP client targets `https://app.evassist.ru`; it performs SMS authentication, token refresh and read-only telemetry retrieval.
- The collector writes the complete redacted RAW response before normalized local samples are made available to the presentation layer.
- No vehicle-control commands, phone GPS, Termux bridge or EVACONNECT server integration are used.
- Legacy internal Python package naming is retained only as a vendored protocol-client implementation detail; the active Android gateway is `evaassist_android`.

## Python analytics currently wired into the application
- Range forecast: exactly eight valid real 1-km SOC intervals; until eight are available, the OEM remaining-range value is used. Interpolation and synthetic intervals are not allowed.
- Dashboard consumption: current-trip consumption uses only accepted SOC/odometer intervals from that trip and returns no value when data is insufficient. Between trips, the result is distance-weighted across the latest 20 valid completed trips.
- Nominal battery capacity is 52 kWh.
- Python analytics are pure/local and make no network calls. Unit tests cover the eight-interval rule, OEM fallback, offline/charging exclusions, current-trip missing-data behavior and weighted average.

## Existing Core collection and local history
- CollectorService delegates polling and retry policy to Core Collection Manager.
- RAW observations are persisted locally in SQLite before quality assessment.
- Duplicate observation IDs with matching payload digests are skipped; conflicting digests are rejected.
- Data Quality remains separate from RAW persistence. Invalid SOC/odometer observations remain in RAW and are excluded from normalized samples.

## Remaining migration work — not complete
- Battery-history analysis is still on the Python path and remains to be migrated. Battery consumption, trip reconstruction, charging-session reconstruction, driving-efficiency, home mileage, dashboard consumption and trip-consumption presentation algorithms have been moved into the `core-trips-charging` JVM module and the main UI now calls those Core-owned implementations. The Python analytics module is no longer used for range, dashboard consumption, charging sessions, driving efficiency or battery-consumption calculations.
- Full Presentation Model and Diagnostics integration into the UI is incomplete.
- Durable Operation Registry, Configuration Repository and Audit Trail are pending.
- Cryptographic Safety Token issuance/verification and Android Keystore adapter for those tokens are pending.
- Cryptographic package-signature verification in the abstract update module is pending.
- Durable Trip/Charging repositories and restart-safe active session state are still pending; charging history is currently reconstructed from persisted cable-state observations.
- Contract schemas and consumers for all 28 contracts are not complete.
- Backup/restore, migrations, retention policy, RPO/RTO and numeric NFR remain incomplete.
- Vehicle signal semantics, freshness and update frequency still require field verification.
- Android platform matrix and background-execution behavior require device testing.

No vehicle-control commands are implemented or permitted. The branch must not be treated as production-ready until the remaining migrations, Android verification, and in-vehicle field checks pass.
