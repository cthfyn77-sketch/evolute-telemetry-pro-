# Evolute Telemetry Core 0.4.2 — implementation status

Status: IN PROGRESS. This branch is a development candidate, not an approved baseline and has not been field-verified.

## Current implementation notes

- Work is isolated to `work/0.4.2-evaassist-single-core`; `main` and the approved 0.4.1 baseline are unchanged.
- EvaAssist remains the read-only telemetry gateway. Python is transport/authentication only.
- RAW observations are appended to SQLite before quality evaluation. Invalid observations remain in RAW and are excluded from normalized analytics.
- The Core range estimator and Android adapter now use the latest **three valid SOC-change observations**. Each observation pairs actual odometer distance (including sub-kilometre intervals) with SOC percentage-point drop and contributes `distanceKm / socDropPercent`; the arithmetic mean of the three latest km-per-1%-SOC values is multiplied by current SOC. Charging, odometer rollback, stationary SOC drops, offline data, telemetry gaps, and implausible SOC/km are excluded. OEM range is used until three valid observations exist. No synthetic 3.5 km/% baseline is used anywhere in the SOC efficiency path. This is the current agreed range rule.
- The Core trip lifecycle tracker now follows ignition ON + parking OFF to start and parking ON to end, independently of odometer/SOC availability; parking ON ends a trip even after odometer rollback. Start/end odometer evidence is nullable and schema migration 7 preserves older records. READY, movement thresholds and phone GPS are not lifecycle gates. Its active record is persisted through the SQLite `TripChargingRepository` and loaded on process recreation.
- Charging sessions now persist cable connection, first/last measured-energy timestamps and cable-disconnect completion in SQLite. Energy is marked only after a measurable SOC increase across consecutive online samples while the cable remains inserted; unknown/offline observations break sample adjacency without closing the cable session. The active session is restored after process recreation. Battery-temperature-before/after fields and full presentation integration remain open.
- Battery, trip, charging, and consumption analyzers are located in JVM Core modules and are called by Android presentation code, but the complete normalized-observation-to-presentation pipeline is not yet unified.
- Persisted trip records are now the authoritative lifecycle boundaries in trip analytics. Snapshot-derived legacy trips are retained only for historical periods without durable lifecycle records, preventing duplicate/cross-merged current trips. Durable trip legs merge across a cable session only when cable connection occurs within 15 minutes after the first stop and the next ignition/parking trip starts within 10 minutes after unplugging.
- Trip and charging lifecycle records, operation snapshots plus append-only versioned operation transitions, configuration snapshots, and append-only hash-chained audit records persist in SQLite. Operation state and transition history are written transactionally with version continuity checks. On process restart, operations left PENDING, RUNNING or RECONCILING are moved to UNKNOWN and cannot be replayed until explicit reconciliation. The database schema is now v9; migration creates a baseline transition record for existing operation snapshots.
- Backup creation now refuses a database with an invalid audit chain, and restore validates the audit chain after the atomic database swap before discarding the rollback copy.
- Full UI/presentation integration, richer trip/charging fields (including temperature-before/after), and end-to-end single-Core consumption remain open.
- Safety Token verification now uses SHA256withECDSA over canonical, context-bound claims, with expiry/future-issue checks and single-use replay protection stored in AES-GCM encrypted preferences under an Android Keystore key. Core runtime is deliberately fail-closed until the trusted server issuer public key is provisioned; device/Keystore tests remain open.
- Update verification now uses SHA256withECDSA over a canonical manifest binding version, package digest and compatibility requirements. The old caller-supplied Boolean trust flag has been removed. Runtime loads public X.509 certificates from `res/raw/safety_token_signer_cert` and `res/raw/update_signer_cert`; both are currently absent, so the gates fail closed. Only public certificates belong in the app; private signing keys remain outside it. Exact package-byte digest adapter remains to be connected.
- Diagnostics now aggregate Core lifecycle, restrictions, component health, actual signer-certificate availability, operation recovery outcome, audit-chain integrity and collection freshness/failure states; the runtime exposes a read-only report and the Technical tab shows a compact diagnostics card. The trusted signer certificates are still absent from `res/raw`, so both crypto gates remain deliberately closed. Device-level freshness validation and diagnostic export remain open.
- Database backup/restore now writes a versioned ZIP with SHA-256 manifest, checks SQLite integrity/schema, stages restores, and swaps the database with rollback. Tests cover round-trip restore and a corrupt/interrupted archive preserving the original DB. Device-level interruption and cross-version migration tests remain open.
- Full requirement traceability and real-vehicle verification remain open.

## Release constraints

- No vehicle-control commands and no phone GPS.
- No Termux/HTTP/MCP bridge for Pro telemetry.
- Do not modify `main` or the 0.4.1 baseline.
- Do not build APKs until explicitly requested.
- Do not mark 0.4.2 ready until every requirement is traced to implementation and tests, no-APK CI is green, and required real-car checks pass.
