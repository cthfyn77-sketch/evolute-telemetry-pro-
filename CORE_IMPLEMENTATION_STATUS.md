# Evolute Telemetry Core 0.4.2 — implementation status

Status: IN PROGRESS. This branch is a development candidate, not an approved baseline and has not been field-verified.

## Verified source-level facts

- Android package identity remains `com.evolute.telemetrypro`.
- App version is `0.4.2-core`, versionCode `18`; this is intended to supersede the 0.4.1 baseline without changing that baseline.
- EvaAssist is the active read-only telemetry gateway. Python is intended to remain transport/authentication only.
- `CollectorService` has been updated to obtain the application-scoped `CoreApplicationRuntime.collectionManager` and `snapshotDb`, rather than constructing its own parallel collection manager. Fresh CI confirmation is pending.
- RAW observations are appended to SQLite before quality evaluation. Invalid observations remain in RAW and are not added to normalized samples.
- The Android range adapter delegates forecasting to Core `RangeEstimator`. The required window is eight actual valid 1-km SOC-decrease intervals; OEM remaining range remains in use until eight exist. Charging, rollback, stationary SOC drops, offline observations, telemetry gaps, and drops above 20 percentage points per kilometre are excluded.
- Battery history, battery consumption, charging-session/timeline, driving-efficiency, home-consumption, home-mileage, trip-history, trip-consumption and trip-battery comparison algorithms are located in the JVM Core modules (`core-analytics` and `core-trips-charging`). MainActivity calls these classes for presentation; Android UI remains responsible for rendering.
- Core `AverageConsumptionCalculator`, `TripLifecycleTracker`, `ChargingSessionTracker`, and `TripChargeLinker` exist as JVM components. Trip start now requires READY, independently confirmed vehicle movement, and at least 500 m. The trip-charge-trip relationship enforces 15-minute and 10-minute windows.
- The unit-test workflow was expanded to compile the Android app, run Android lint, run app tests, run all Core module tests, and syntax-check Python. It does not invoke APK packaging.

## Confirmed integration gaps — blocking

- `CoreApplicationRuntime` constructs Core services, but `CollectorService` constructs its own `CollectionManager` and does not use the application runtime's operation registry, configuration, audit, range, or charging instances.
- Analytics domain classes are indeed in Core JVM modules, although several retain the legacy package namespace `com.evolute.telemetrypro.data`. This is a package-boundary cleanliness issue, not proof that the algorithms remain in the Android app. MainActivity calls the Core classes.
- The active trip lifecycle remains inconsistent: `TripHistoryAnalyzer` currently starts/stops trips from ignition ON + not parked, while the separate `TripLifecycleTracker` now requires READY + confirmed vehicle movement + 500 m. The latter is not yet wired into the production trip-history path; one authoritative lifecycle policy is still required.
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
