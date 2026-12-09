# Evolute Telemetry Pro 0.4.2 — requirement traceability

This is a living implementation traceability matrix. It records confirmed user-agreed requirements and distinguishes source implementation from automated and field verification. It does not invent the missing authoritative 28-contract list.

| ID | Requirement | Implementation evidence | Automated evidence | Field evidence | Status |
|---|---|---|---|---|---|
| CORE-01 | One Core pipeline from telemetry collection through normalized observations to analytics and presentation | `CoreApplicationRuntime`, `CollectionManager`, `SnapshotDb`, Core analyzers, `MainActivity` | Existing module tests; end-to-end single-path tests still required | Not run | PARTIAL |
| RANGE-01 | Range from odometer distance / SOC percentage-point changes; smooth the latest 3 valid SOC changes | `core-analytics/RangeEstimator.kt`, Android `data/RangeEstimator.kt` | Core and Android adapter tests added/updated in this change | Requires car data | IMPLEMENTED — CI PENDING |
| TRIP-01 | Active trip is ignition ON + parking OFF; parking ON ends it; READY, phone GPS and 500 m threshold are not trip-boundary requirements | `TripHistoryAnalyzer.currentDrivingState`, `TripLifecycleTracker` | Lifecycle tests cover ignition/parking gates, odometer rollback and missing parking signal | Requires car data | IMPLEMENTED — CI PENDING |
| STATE-01 | Trip and charging sessions survive process death and recover after restart | `TripChargingRepository`, SQLite `trip_records` and `charging_sessions`, Core trackers wired through `CoreApplicationRuntime` | `SnapshotDbPersistenceTest.activeTripAndChargingSessionRecoverAfterDatabaseReopen` | Not run | PARTIAL — CI PENDING (presentation and full charging evidence remain) |
| OPS-01 | Operation registry survives process death, with versioned transitions and reconciliation | `OperationRepository`, SQLite `operation_records`, `OperationRegistry` restores persisted state | `SnapshotDbPersistenceTest.operationRegistryStateAndVersionRecoverAfterDatabaseReopen`; existing version/conflict tests | Not run | PARTIAL — CI PENDING (reconciliation policy and multi-process conflict tests remain) |
| AUDIT-01 | Audit is durable and append-only; protected operations fail closed if audit is unavailable | SQLite `audit_records`, update/delete rejection triggers, SHA-256 hash chain, `verifyAuditIntegrity()` | `SnapshotDbPersistenceTest.auditTrailIsDurableAppendOnlyAndIntegrityChecked` | Not run | PARTIAL — CI PENDING (protected-operation fail-closed wiring remains) |
| CONFIG-01 | Configuration snapshots persist with schema and optimistic version checks | SQLite `configuration_snapshots`, `ConfigurationRepository.replace` compare-and-set | `SnapshotDbPersistenceTest.configurationSnapshotPersistsAndCompareAndSetSurvivesRestart`; existing repository tests | Not run | PARTIAL — CI PENDING (schema migration strategy remains) |\n| SECURITY-01 | Safety Token claims are cryptographically authenticated and verified using Android Keystore | `SafetyGate` model exists; cryptographic adapter incomplete | Key lifecycle, expiry, replay and tamper tests required | Not run | NOT IMPLEMENTED |
| UPDATE-01 | Update package signature is verified cryptographically before compatibility/apply | `UpdateCoordinator` currently receives Boolean signature flag | Tamper and wrong-signer tests required | Not run | NOT IMPLEMENTED |
| DIAG-01 | Runtime health, component readiness, restrictions and evidence aggregate into a diagnostic report/UI | Diagnostic finding model exists | Aggregation and UI tests required | Not run | NOT IMPLEMENTED |
| BACKUP-01 | Backup and restore preserve DB integrity and recover safely after interrupted restore | No complete implementation verified | Round-trip, corruption, interruption tests required | Not run | NOT IMPLEMENTED |
| TRACE-01 | Every authoritative ToR item maps to contract, producer, consumer, version and negative test | This matrix maps currently confirmed requirements; authoritative 28-item ToR still missing | Coverage validator required | Not applicable | BLOCKED BY SOURCE |
| FIELD-01 | Verify actual EvaAssist signal semantics, freshness, background operation and restart recovery on vehicle | No field report yet | Bench/CI cannot replace vehicle checks | Not run | NOT IMPLEMENTED |

## Release gates

1. No APK build unless separately requested.
2. Do not modify main or the approved 0.4.1 baseline.
3. No vehicle-control operations and no phone GPS.
4. Every row must have implementation, automated test and (where applicable) field evidence before 0.4.2 is declared complete.
