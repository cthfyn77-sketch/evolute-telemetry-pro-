# Evolute Telemetry Pro

Android-приложение для мониторинга Evolute i-JOY. Package ID: `com.evolute.telemetrypro`.

## Подключение к автомобилю — механизм build 152

Связь восстановлена на основе проверенной реализации из репозитория `evolute-telemetry-collector-`, commit `23c9e96248b673c655ee717eb86d2b5a7db3c92c` (build 152).

- Вход в EVACONNECT выполняется непосредственно в приложении по номеру телефона и SMS-коду.
- Регион SMS-запроса зафиксирован как `RU`; поле выбора региона отсутствует.
- Авторизация и запросы к EVACONNECT выполняются встроенным Python-клиентом `evaconnect` через Chaquopy. Termux, локальный bridge и ручной bridge-token не требуются.
- Используются те же EVACONNECT endpoints и порядок обмена, что и в build 152: `/id-service/info`, `/id-service/auth/sign-up`, `/id-service/auth/sign-in`, `/id-service/auth/refresh-token`, получение автомобиля и `/client-bff-service/telemetry/{imei}`.
- Access/refresh token хранятся зашифрованно AES-GCM в Android Keystore.
- При HTTP 401 клиент один раз обновляет токены; новая пара refresh/access сохраняется в Android Keystore.
- После входа запускается foreground-сервис, который получает телеметрию раз в 30 секунд.
- Полный декодированный ответ телеметрии сохраняется в SQLite; чувствительные токены и идентификаторы удаляются перед сохранением.
- Приложение работает только на чтение; команды управления автомобилем не реализованы.

## Сохранение и аналитика

- Снимки хранятся локально в SQLite.
- Графики, история поездок, зарядные сессии, анализ батареи и расчёт запаса хода используют локальную историю снимков.
- Время ответа EVACONNECT и время локального сохранения снимка учитываются отдельно.

## Проверки и сборка

Push в feature-ветку запускает Unit-тесты и сборку Debug APK; CI устанавливает Python 3.12 для Chaquopy. Release APK не собирается автоматически; для него требуется отдельный ручной запуск workflow.

## Telemetry time source

EVACONNECT `carStateUpdatedAt` is the canonical timestamp for trip, charging,
SOC-history, battery-history, movement-state, and range calculations. Explicit
UTC offsets are preserved; timestamps without an offset are interpreted as
floating vehicle wall-clock values without consulting the phone time zone.
Local poll time remains separate and is used only for collection freshness and
polling-gap diagnostics. If the vehicle timestamp is absent or unparseable, the
poll timestamp is used as a fallback.

The local capture clock is intentionally retained only for collector health indicators.

Trip history no longer infers a vehicle time zone from GPS; it follows the timestamp supplied by EVACONNECT.
