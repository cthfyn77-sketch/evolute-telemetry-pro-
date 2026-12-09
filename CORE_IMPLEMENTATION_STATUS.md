# Evolute Telemetry Core — implementation status

Status: DEVELOPMENT CANDIDATE. This is not an Approved Baseline and has not been field-verified.

## Integrated in this candidate
- Core modules are included as separate Gradle modules in the Android application.
- Android application startup constructs Core runtime and validates the declared dependency graph.
- CollectorService delegates telemetry polling and retry timing to Core Collection Manager.
- RAW observations are persisted in the local SQLite database in a separate append-only table before quality assessment.
- Duplicate observation IDs with matching payload digests are skipped; conflicting digests are rejected.
- Data Quality is separate from RAW persistence. Invalid SOC/odometer observations remain in RAW and are excluded from normalized samples.
- Range forecasting is delegated to Core: OEM remains the displayed source until eight valid actual 1-km intervals exist; no interpolation or synthetic interval creation is used.
- Trip lifecycle and Trip-Charge-Trip rules have unit-level implementation in the Core module.
- Average consumption is weighted by total energy / total distance over the last 20 valid completed trips.

## Provisional policy values
- Normal collection interval: 15 seconds.
- Transient connection/server/offline backoff: 30, 60, 120, 240, then 300 seconds; success resets to 15 seconds.
- Authentication failure pauses polling until re-authentication.
- Range estimator excludes a 1-km interval with SOC drop above 20 percentage points. This is a conservative provisional threshold and requires field validation before Baseline approval.

## Known incomplete items
- Durable persistence for Operation Registry, Configuration Repository and Audit Trail.
- Cryptographic Safety Token issuance/verification and Android Keystore adapter for those tokens.
- Cryptographic package-signature verification in the abstract update module.
- Full persistent Trip/Charging repository and integration of Core trip models into the UI.
- Full Presentation Model and Diagnostics integration into the UI.
- Contract schemas and consumers for all 28 contracts are not yet complete.
- Backup/restore, migrations, retention policy, RPO/RTO and numeric NFR remain incomplete.
- Vehicle signal semantics, freshness and update frequency still require field verification.
- Android platform matrix and background-execution behavior require device testing.

No vehicle-control commands, phone GPS, automatic cloud history or mandatory Python/Kotlin Bridge are introduced by this candidate.
