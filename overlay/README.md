# Evolute Overlay

Standalone Android overlay for the I-joy application.

- Package: `ru.evolute.overlay`
- Version: `0.1.3` (versionCode 4)
- Connects to I-joy over Bluetooth RFCOMM, with Wi-Fi as fallback.
- Reads display values only from I-joy Core; the Overlay performs no vehicle, consumption, or range calculations.
- Consumption and remaining range stay on the existing cumulative Core values.
- SOC spent and distance are supplied from the current/last trip by I-joy Core.
- Vehicle state is displayed as `В пути`, `Стоянка`, or `Зарядка`.
- The crossover icon is green when Core reports the vehicle online and red when it is offline or the Core connection is stale.
- SOC and trip-distance values are displayed at 1.5× their previous text size.
- Position, size, Bluetooth/Wi-Fi pairing, and saved token remain in the existing app data.

The new APK retains the same application ID and uses a higher version code so it can update the existing Overlay installation. The build workflow verifies its signing certificate against the previously published 0.1.2 APK before publishing it.
