# Evolute Overlay Test

Standalone Android application for validating a movable always-on-top test panel on the Evolute Yato1 / SERES E3-G head unit.

- Independent Gradle project under `overlay/`; does not modify the existing 0.5.70 application module.
- Package: `ru.evolute.overlay`
- Android 8.0+ (minSdk 26); tested target profile is Android 10.
- Requests Android's `SYSTEM_ALERT_WINDOW` permission.
- Uses a foreground service and `TYPE_APPLICATION_OVERLAY`.
- Drag the panel by its top row; position is persisted locally.
- Close with ×; reopen from the launcher app.

Important: visibility above Android Auto is device/firmware dependent. This APK is a capability test, not a guarantee that the head-unit firmware or Android Auto will allow overlays.
