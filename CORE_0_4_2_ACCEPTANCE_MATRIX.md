# 0.4.2 acceptance matrix — source audit

This matrix is an implementation audit, not a declaration of release readiness. Statuses are based on source inspection and the named automated tests. “Implemented” means the behavior exists in Core; it does not imply the Android runtime is wired to it.

| Area / acceptance item | Current evidence | Status | Required closure |
|---|---|---|---|
| Stable Android application ID | `com.evolute.telemetrypro` in app Gradle config | Implemented | Verify installed 0.4.1 package identity during final compatibility check |
| Monotonic version code | 0.4.2 uses versionCode 18 | Source verified | Verify 0.4.1 installed version code and final upgrade path |
| Permanent signing identity | Existing Android workflow verifies certificate fingerprint | Pending fresh run | Confirm same signing certificate as installed 0.4.1; do not build APK yet |
| EvaAssist read-only transport | Android gateway and Python transport adapter | Source present | End-to-end auth/refresh/telemetry tests and field verification |
| RAW-before-quality ordering | Core CollectionManager appends before quality assessment | Implemented in Core | Prove same instance/data path reaches normalized samples and UI |
| Duplicate RAW observations | ObservationRepository and SQLite duplicate/digest checks | Implemented | Add integration test for duplicate and digest conflict through Android adapter |
| Adaptive polling | Core AdaptivePollingPolicy and CollectionManager | Implemented in Core | Verify actual CollectorService timing, cancellation, and auth pause |
| Data-quality isolation | Invalid observations are retained in RAW and excluded from samples | Implemented in Core | Add end-to-end persistence/query test |
| Range estimator policy | Core estimator now requires eight valid actual 1-km SOC-decrease intervals; Android adapter delegates forecast to Core | Implemented + unit tests updated | Fresh CI run; verify the UI displays the Core result |
| Range exclusions | Charging, rollback, stationary SOC drop, offline/gap and >20% SOC/km excluded | Implemented in adapter/Core | Expand boundary tests and prove persisted samples preserve evidence flags |
| Energy conversion | Core uses nominal 52 kWh capacity | Implemented | Add end-to-end consistency tests for dashboard, battery and trip views |
| Weighted average consumption | Core AverageConsumptionCalculator uses last 20 valid completed trips | Core component exists | Replace/verify app-level calculation path; cross-screen consistency tests |
| Trip start | Core tracker requires READY + confirmed vehicle movement + >=500 m | Implemented in Core | Wire verified vehicle evidence adapter; no phone GPS |
| Trip stop | Core tracker requires explicit confirmed termination and nondecreasing odometer | Implemented in Core | Define and wire the authoritative vehicle-side termination event |
| Charging lifecycle | Core tracker models cable-connected / energy-active / cable-disconnected states | Implemented in Core | Durable Android repository and restart recovery |
| Trip-Charge-Trip link | Core linker enforces 15-minute start and 10-minute resume windows | Implemented in Core | Integration tests with persisted trip/charge records |
| Battery history analysis | `BatteryHistoryAnalyzer` is in `core-analytics`; app tests cover it | Core-owned | Verify all battery screens consume the same Core report; retain Android-only rendering |
| Charging analysis/timeline | `ChargingSessionAnalyzer` and `ChargingTimelineAnalyzer` are in `core-trips-charging` | Core-owned algorithms | Verify their inputs come from persisted normalized observations and are consistent with cable-session tracker |
| Driving efficiency | `DrivingEfficiencyAnalyzer` is in `core-trips-charging` and is used by `TripHistoryAnalyzer` | Core-owned algorithm | Verify current-trip and completed-trip inputs and no alternate calculations |
| Home mileage | `HomeMileageAnalyzer` is in `core-trips-charging`; its algorithm handles Moscow day boundary, charging and gaps | Core-owned algorithm | Verify production UI input includes correct cable and online state; end-to-end tests |
| Trip history/consumption | `TripHistoryAnalyzer`, `TripConsumptionAnalyzer` and `TripBatteryComparisonAnalyzer` live in Core modules and are called by MainActivity | Core-owned analytics; lifecycle mismatch | Reconcile active trip policy: current history analyzer uses ignition ON + not parked, while agreed tracker requires READY + confirmed movement + 500 m; wire one authoritative lifecycle and durable state |
| Single Core composition root | CollectorService has been changed to use application-scoped CoreApplicationRuntime and its single CollectionManager | Partially integrated; fresh CI pending | Verify the latest commit compiles; wire durable trip/charge state and shared persisted observation feed to all analytics |
| Operation registry durability | OperationRegistry is in-memory | Incomplete | Durable repository, idempotency/reconciliation and restart tests |
| Configuration durability | ConfigurationRepository is in-memory | Incomplete | Durable versioned storage, schema migration and recovery tests |
| Audit durability | AuditTrail is in-memory | Incomplete | Durable append-only audit store and fail-closed tests |
| Safety Gate / tokens | SafetyGate exists; no complete runtime/token adapter | Incomplete | Wire every protected operation; cryptographic token issuance/verification and Keystore tests |
| Update package verification | UpdateCoordinator trusts a Boolean signatureValid | Incomplete | Real cryptographic package signature verifier and tamper tests |
| Diagnostics | DiagnosticFinding model exists; runtime aggregation/UI incomplete | Incomplete | Runtime health probes, evidence-linked report, recovery and UI integration |
| Contract coverage (28 items) | Repository has five contract source files; no authoritative 28-item TЗ list found; ContractModelTest is narrow | Blocked by missing source of truth | Import exact 28 requirements, map each to schema/producer/consumer/version/negative test |
| Backup/restore | No complete implementation verified | Incomplete | Backup format, integrity, restore drills and interrupted-restore tests |
| Database migrations | SnapshotDb is versioned; only migration visible in current source is v1→v2 RAW table creation | Partial | Test upgrade from real 0.4.1 database fixture and data preservation |
| Retention / storage bounds | No complete policy verified | Incomplete | Define limits, pruning behavior, RAW retention and audit retention tests |
| RPO / RTO / numeric NFR | No authoritative numeric targets verified | Blocked | Recover exact targets from TЗ and measure them |
| Android lifecycle/background | Foreground service exists; full device matrix not tested | Incomplete | API 26–35 process death, FGS timeout, reboot and network transition tests |
| Vehicle signal semantics | READY/odometer/cable semantics not field-verified | Incomplete | Validate actual EvaAssist fields, freshness and update frequency in vehicle |
| Full CI | No-APK workflow expanded; first run failed on stale enum references, which were fixed afterward | Pending | Obtain fresh green run for all app/Core/Python checks |
| APK packaging | Explicitly excluded from current verification workflow | Intentionally deferred | Build only after explicit user request |

## Contract audit rule

Do not invent the names or acceptance criteria of the 28 contracts. The authoritative 28-item TЗ is not present in the repository branch or the retrieved project context. Until it is supplied/recovered, contract coverage remains BLOCKED and must not be reported as complete.

## Runtime integration rule

A Core class and its JVM unit tests do not prove application integration. Each migrated algorithm must have:
1. a Core-owned implementation and contract;
2. a single production call path from the normalized observation repository;
3. no parallel legacy Kotlin/Python calculation path;
4. tests for valid, invalid, missing, stale, duplicate, gap, charging, rollback and restart cases as applicable;
5. the same resulting value exposed to every relevant screen.

## Release gate

No merge, no change to main or 0.4.1, and no APK build until all blocking items are closed and the full no-APK CI is green.
