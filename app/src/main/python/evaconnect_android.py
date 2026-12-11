"""Android bridge: run the vendored evaconnect client and return redacted telemetry."""
from __future__ import annotations
import json
import httpx
from evaconnect.auth import TokenStore
from evaconnect.client import EvoluteClient
import re


_SENSITIVE_KEY = re.compile(
    r"(access.?token|refresh.?token|authorization|password|secret|imei|vin|phone|"
    r"user.?id|car.?id|vehicle.?id|(^|_)id$)",
    re.IGNORECASE,
)


def _redact_api_value(value):
    """Keep telemetry fields, but never persist account/vehicle credentials or IDs."""
    if isinstance(value, dict):
        result = {}
        for key, item in value.items():
            if _SENSITIVE_KEY.search(str(key)):
                result[str(key)] = "[REDACTED]"
            else:
                result[str(key)] = _redact_api_value(item)
        return result
    if isinstance(value, (list, tuple)):
        return [_redact_api_value(item) for item in value]
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    return str(value)



def _error_payload(exc):
    message = str(exc) or type(exc).__name__
    message = re.sub(r"/car-service/car/v2/[0-9a-fA-F]{24}", "/car-service/car/v2/{carId}", message)
    message = re.sub(r"/client-bff-service/telemetry/[^\s]+", "/client-bff-service/telemetry/{vehicle}", message)
    message = re.sub(r"(access-token|refresh-token|authorization)\s*[:=]\s*[^,;\s]+", r"\1=[REDACTED]", message, flags=re.IGNORECASE)
    message = re.sub(r"[\r\n\t]+", " ", message).strip()
    status_code = getattr(exc, "status_code", None)
    if status_code is None:
        cause = getattr(exc, "__cause__", None)
        status_code = getattr(cause, "status_code", None) if cause is not None else None
    return {
        "ok": False,
        "error": (message or type(exc).__name__)[:180],
        "http_status": status_code if isinstance(status_code, int) else None,
        "error_type": type(exc).__name__,
    }


def request_otp(phone: str, phone_country: str) -> str:
    try:
        with EvoluteClient(token_store=TokenStore(path=None)) as client:
            info = client.get_info()
            if getattr(info, "capcha", False):
                raise ValueError("EVACONNECT требует CAPTCHA; автоматический обход не выполняется")
            client.request_otp(phone.strip(), phone_country.strip().upper())
        return json.dumps({"ok": True}, ensure_ascii=False, separators=(",", ":"))
    except Exception as exc:
        return json.dumps(_error_payload(exc), ensure_ascii=False, separators=(",", ":"))


def sign_in(phone: str, code: str) -> str:
    store = TokenStore(path=None)
    try:
        with EvoluteClient(token_store=store) as client:
            tokens = client.sign_in(phone.strip(), code.strip())
        return json.dumps({
            "ok": True,
            "access_token": store.access_token or getattr(tokens, "access_token", ""),
            "refresh_token": store.refresh_token or getattr(tokens, "refresh_token", ""),
            "user_id": store.user_id or getattr(tokens, "user_id", None),
            "user_token": store.user_token or getattr(tokens, "user_token", None),
            "widget_id": store.widget_id or getattr(tokens, "widget_id", None),
        }, ensure_ascii=False, separators=(",", ":"))
    except Exception as exc:
        result = _error_payload(exc)
        result["stage"] = "sign_in"
        result["access_token"] = store.access_token or ""
        result["refresh_token"] = store.refresh_token or ""
        return json.dumps(result, ensure_ascii=False, separators=(",", ":"))


def _normal_key(value):
    return "".join(ch.lower() for ch in str(value) if ch.isalnum())


def _find_value(value, names):
    """Find a scalar by normalized key anywhere in a decoded EvaAssist payload."""
    wanted = {_normal_key(name) for name in names}
    if isinstance(value, dict):
        for key, item in value.items():
            if _normal_key(key) in wanted and not isinstance(item, (dict, list, tuple)):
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


def _telemetry_online(telemetry, roots):
    value = _first_value(roots, ("isOnline", "online", "is_online", "onlineState"))
    if value is None:
        value = getattr(telemetry, "is_online", None)
    parsed = _as_bool(value)
    return parsed if parsed is not None else False


def fetch_telemetry(access_token: str, refresh_token: str) -> str:
    store = TokenStore(path=None)
    store.access_token = access_token or None
    store.refresh_token = refresh_token or None
    try:
        with EvoluteClient(token_store=store) as client:
            car_id = client.default_car_id()
            telemetry = client.get_telemetry(car_id=car_id)

            # SDK versions expose the same response in different places:
            # sensors, sensors_raw, api_raw, or model attributes. Search all
            # decoded sources instead of relying on one SDK representation.
            sensors = getattr(telemetry, "sensors", None)
            if not isinstance(sensors, dict):
                sensors = {}
            sensors_raw = getattr(telemetry, "sensors_raw", None)
            api_raw = getattr(telemetry, "api_raw", None)
            model_values = vars(telemetry) if hasattr(telemetry, "__dict__") else {}
            roots = [sensors, sensors_raw, api_raw, model_values]

            soc_value = _first_value(roots, (
                "batteryPercentage", "batteryPercent", "soc",
                "batterySoc", "socPercent"
            ))
            odometer_value = _first_value(roots, (
                "odometer", "totalOdometer", "totalMileage", "mileage"
            ))
            soc = _as_number(soc_value)
            odometer = _as_number(odometer_value)
            if soc is None or odometer is None:
                raise ValueError(
                    "EVA Assist telemetry is missing SOC or odometer "
                    "(checked sensors, api_raw and SDK model fields)"
                )

            stock_range_value = _first_value(roots, (
                "remainsBatteryMileage", "remainsMileage",
                "remainingMileage", "remainingRange", "stockRange"
            ))
            stock_range = _as_number(stock_range_value)

            online = _telemetry_online(telemetry, roots)
            ready_value = _first_value(roots, (
                "isCarStateReady", "ready", "isReady", "is_car_state_ready"
            ))
            ready = _as_bool(ready_value)
            updated_at = _first_value(roots, (
                "carStateUpdatedAt", "updatedAt", "positionAt",
                "timestamp", "car_state_updated_at"
            ))

            # Preserve the complete decoded API payload where available.
            # Otherwise persist all SDK sensor values, still redacted.
            raw_payload = api_raw if isinstance(api_raw, dict) and api_raw else None
            if raw_payload is None:
                raw_payload = sensors_raw if isinstance(sensors_raw, dict) and sensors_raw else None
            if raw_payload is None:
                raw_payload = {"sensors": sensors or model_values}
            safe_payload = _redact_api_value(raw_payload)

            payload = {
                "ok": True,
                "soc": soc,
                "odometer": odometer,
                "stock_range": stock_range,
                "online": online,
                "ready": ready,
                "updated_at": str(updated_at or ""),
                "sensors_json": json.dumps(
                    safe_payload, ensure_ascii=False,
                    separators=(",", ":"), default=str
                ),
            }
    except Exception as exc:
        # Keep enough context to identify which evaconnect request was rejected,
        # without ever exposing credentials or vehicle/account identifiers.
        status = getattr(exc, "status_code", None)
        cause = getattr(exc, "__cause__", None)
        if status is None and cause is not None:
            status = getattr(cause, "status_code", None)

        message = str(exc) if not isinstance(exc, ValueError) else str(exc)
        message = re.sub(r"/car-service/car/v2/[0-9a-fA-F]{24}", "/car-service/car/v2/{carId}", message)
        message = re.sub(r"/client-bff-service/telemetry/[^\s]+", "/client-bff-service/telemetry/{vehicle}", message)
        message = re.sub(r"(access-token|refresh-token|authorization)\s*[:=]\s*[^,;\s]+", r"\1=[REDACTED]", message, flags=re.IGNORECASE)
        message = re.sub(r"[\r\n\t]+", " ", message).strip()
        if not message:
            message = type(exc).__name__
        if status is not None and f"HTTP {status}" not in message:
            message = f"{message} (HTTP {status})"
        error = message[:180]
        if status in (401, 403):
            error_category = "AUTHENTICATION"
        elif status == 429:
            error_category = "RATE_LIMITED"
        elif status is not None and status >= 500:
            error_category = "SERVER"
        elif isinstance(exc, httpx.TransportError) or isinstance(cause, httpx.TransportError):
            error_category = "CONNECTION"
        elif isinstance(exc, (ValueError, TypeError)):
            error_category = "INVALID_DATA"
        else:
            error_category = "CONNECTION"
        payload = {"ok": False, "error": error, "error_category": error_category}
    payload["access_token"] = store.access_token or ""
    payload["refresh_token"] = store.refresh_token or ""
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":"))
