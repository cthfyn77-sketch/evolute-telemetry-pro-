"""Robust field mapping for decoded EvaAssist telemetry responses.

Kept stdlib-only so the mapping can be unit-tested independently of the
Android/Chaquopy client and the live EvaAssist service.
"""
from __future__ import annotations


def _normal_key(value):
    return "".join(ch.lower() for ch in str(value) if ch.isalnum())


def _find_value(value, names):
    wanted = {_normal_key(name) for name in names}
    if isinstance(value, dict):
        for key, item in value.items():
            if _normal_key(key) in wanted:
                return item
        for item in value.values():
            found = _find_value(item, names)
            if found is not None:
                return found
    elif isinstance(value, (list, tuple)):
        for item in value:
            found = _find_value(item, names)
            if found is not None:
                return found
    return None


def _as_number(value):
    if isinstance(value, bool) or value is None:
        return None
    if isinstance(value, (int, float)):
        number = float(value)
        return number if number == number and abs(number) != float("inf") else None
    if isinstance(value, str):
        text = value.strip().replace(" ", "")
        if text.count(",") == 1 and "." not in text:
            text = text.replace(",", ".")
        try:
            number = float(text)
            return number if number == number and abs(number) != float("inf") else None
        except ValueError:
            return None
    if isinstance(value, dict):
        for key in ("value", "currentValue", "sensorValue", "val"):
            if key in value:
                return _as_number(value[key])
    for key in ("value", "current_value", "sensor_value"):
        nested = getattr(value, key, None)
        if nested is not None:
            return _as_number(nested)
    return None


def _as_bool(value):
    if isinstance(value, bool):
        return value
    if isinstance(value, (int, float)) and value in (0, 1):
        return bool(value)
    if isinstance(value, str):
        normalized = value.strip().lower()
        if normalized in ("true", "1", "yes", "да", "online", "ready"):
            return True
        if normalized in ("false", "0", "no", "нет", "offline", "not_ready"):
            return False
    return None


def _first_value(roots, names):
    for root in roots:
        found = _find_value(root, names)
        if found is not None:
            return found
    return None


def extract_telemetry_fields(telemetry):
    """Normalize required telemetry from sensors, api_raw, or SDK attributes."""
    sensors = getattr(telemetry, "sensors", None)
    if not isinstance(sensors, dict):
        sensors = {}
    sensors_raw = getattr(telemetry, "sensors_raw", None)
    api_raw = getattr(telemetry, "api_raw", None)
    model_values = vars(telemetry) if hasattr(telemetry, "__dict__") else {}
    roots = [sensors, sensors_raw, api_raw, model_values]

    soc = _as_number(_first_value(roots, (
        "batteryPercentage", "batteryPercent", "soc", "batterySoc", "socPercent"
    )))
    odometer = _as_number(_first_value(roots, (
        "odometer", "totalOdometer", "totalMileage", "mileage"
    )))
    if soc is None or odometer is None:
        raise ValueError(
            "EVA Assist telemetry is missing SOC or odometer "
            "(checked sensors, api_raw and SDK model fields)"
        )

    stock_range = _as_number(_first_value(roots, (
        "remainsBatteryMileage", "remainsMileage",
        "remainingMileage", "remainingRange", "stockRange"
    )))
    online_value = _first_value(roots, (
        "isOnline", "online", "is_online", "onlineState"
    ))
    if online_value is None:
        online_value = getattr(telemetry, "is_online", None)
    online = _as_bool(online_value)
    ready_value = _first_value(roots, (
        "isCarStateReady", "ready", "isReady", "is_car_state_ready"
    ))
    updated_at = _first_value(roots, (
        "carStateUpdatedAt", "updatedAt", "positionAt",
        "timestamp", "car_state_updated_at"
    ))
    return {
        "soc": soc,
        "odometer": odometer,
        "stock_range": stock_range,
        "online": online if online is not None else False,
        "ready": _as_bool(ready_value),
        "updated_at": str(updated_at or ""),
    }
