# Evolute Telemetry Core 0.4.2 — implementation status

Status: IN PROGRESS. This branch is a development candidate, not an approved baseline and has not been field-verified.

## Verified source-level facts

- Android package identity remains `com.evolute.telemetrypro`.
- App version is `0.4.2-core`, versionCode `18`; this is intended to supersede the 0.4.1 baseline without changing that baseline.
- EvaAssist is the active read-only telemetry gateway. Python is intended to remain transport/authentication only.
- `CollectorService` delegates polling/retry decisions to Core `CollectionManager`.
- RAW observations are appended to SQLite before quality evaluation. Invalid observations remain in RAW and are not added to normalized samples.
- The Android range adapter delegates forecasting to Core `RangeEstimator`. The required window is eight actual valid 1-km SOC-decrease intervals; OEM remaining range remains in use until eight exist. Charging, rollback, stationary SOC drops, offline observations, telemetry gaps, and drops above 20 percentage points per kilometre are excluded.
- Core `AverageConsumptionCalculator`, `TripLifecycleTracker`, `ChargingSessionTracker`, and `TripChargeLinker` exist as JVM components. Trip start now requires READY, independently confirmed vehicle movement, and at least 500 m. The trip-charge-trip relationship enforces 15-minute and 10-minute windows.
- The unit-test workflow was expanded to compile the Android app, run Android lint, run app tests, run all Core module tests, and syntax-check Python. It does not invoke APK packaging.

## Confirmed integration gaps — blocking

- `CoreApplicationRuntime` constructs Core services, but `CollectorService` constructs its own `CollectionManager` and does not use the application runtime's operation registry, configuration, audit, range, or charging instances.
- The MainActivity presentation path still calls application-package analytics adapters such as trip history, home consumption, home mileage, battery analysis, charging analysis, and driving efficiency. Their end-to-end delegation to Core has not been established. A single Core analytics pipeline is therefore not yet proven.
- Core trip and charging trackers are in-memory. Durable persistence, process-death recovery, and restart-safe active trip/charging state are incomplete.
- Core operation registry, configuration repository, and audit trail are currently in-memory implementations.
- `SafetyGate` exists but is not wired into the runtime operation path. Cryptographic Safety Token issuance/verification and Android Keystore integration are incomplete.
- `UpdateCoordinator` currently receives a Boolean `signatureValid`; this is not cryptographic package-signature verification. The Android update adapter and end-to-end update verification are incomplete.
- Diagnostics currently has data models but lacks complete runtime collection, report aggregation, and UI integration.
- The authoritative 28-contract TЗ/list is not present in the repository. The current contract source is split across five Kotlin files, and the current contract test covers only a small subset. No claim of 28/28 compliance is permitted until the exact authoritative list is available and mapped one-to-one.
- Backup/restore, migration validation against the installed 0.4.1 database, retention, RPO/RTO, numeric NFR, and the Android platform/background-execution matrix are incomplete.
- Vehicle signal semantics, freshness, and real update frequency still require field verification.

## Latest CI observation

The first expanded no-APK verification run reached Android compilation and failed because MainActivity referenced the old range-source enum names after the eight-interval Core adapter was introduced. The MainActivity enum references have since been aligned. A fresh green CI run has not yet been observed; do not treat the previous failed run as current verification.

## Safety and release constraints

- No vehicle-control commands.
- No phone GPS.
- No Termux/HTTP/MCP bridge for Pro telemetry.
- Do not modify `main` or the 0.4.1 baseline.
- Do not build APKs until explicitly requested.
- Do not mark 0.4.2 production-ready until the integration gaps above are closed, all contract requirements are traced to tests, CI is green, and required field checks pass.
