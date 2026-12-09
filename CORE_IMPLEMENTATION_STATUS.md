# Evolute Telemetry Core 0.4.2 — implementation status

Status: IN PROGRESS. This branch is a development candidate, not an approved baseline and has not been field-verified.

## Current implementation notes

- Work is isolated to `work/0.4.2-evaassist-single-core`; `main` and the approved 0.4.1 baseline are unchanged.
- EvaAssist remains the read-only telemetry gateway. Python is transport/authentication only.
- RAW observations are appended to SQLite before quality evaluation. Invalid observations remain in RAW and are excluded from normalized analytics.
- The Core range estimator and Android adapter now use the latest **three valid SOC-change observations**. Each observation pairs odometer distance with SOC percentage-point drop and contributes `distanceKm / socDropPercent`; the arithmetic mean of the three latest km-per-1%-SOC values is multiplied by current SOC. Charging, odometer rollback, stationary SOC drops, offline data, telemetry gaps, and implausible SOC/km are excluded. OEM range is used until three valid observations exist. This is the current agreed range rule.
- The Core trip lifecycle tracker now follows ignition ON + parking OFF to start and parking ON to end; READY, movement thresholds and phone GPS are not lifecycle gates. Its active record is persisted through the SQLite `TripChargingRepository` and loaded on process recreation.
- Charging sessions now persist cable connection, first/last energy timestamps and cable-disconnect completion in the same SQLite repository; an active connected session is restored after process recreation. Battery-temperature-before/after fields and full presentation integration remain open.
- Battery, trip, charging, and consumption analyzers are located in JVM Core modules and are called by Android presentation code, but the complete normalized-observation-to-presentation pipeline is not yet unified.
- Trip and charging lifecycle records now have durable SQLite storage and restart recovery tests. Operation registry, configuration and audit state are still in-memory; full trip/charging presentation integration and richer charging evidence remain open.
- Safety Token cryptography, Android Keystore verification, package signature verification, backup/restore, diagnostics aggregation/UI, full requirement traceability, and real-vehicle verification remain open.

## Release constraints

- No vehicle-control commands and no phone GPS.
- No Termux/HTTP/MCP bridge for Pro telemetry.
- Do not modify `main` or the 0.4.1 baseline.
- Do not build APKs until explicitly requested.
- Do not mark 0.4.2 ready until every requirement is traced to implementation and tests, no-APK CI is green, and required real-car checks pass.
