"""Android bridge: run the vendored evaconnect client and return redacted telemetry."""
from __future__ import annotations
import json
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
    return {"ok": False, "error": (message or type(exc).__name__)[:180]}


def request_otp(phone: str, phone_country: str) -> str:
    try:
        with EvoluteClient(token_store=TokenStore(path=None)) as client:
            info = client.get_info()
            if getattr(info, "capcha", False):
                raise ValueError("EVA Assist требует CAPTCHA; автоматический обход не выполняется")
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
        result["access_token"] = store.access_token or ""
        result["refresh_token"] = store.refresh_token or ""
        return json.dumps(result, ensure_ascii=False, separators=(",", ":"))


def fetch_telemetry(access_token: str, refresh_token: str) -> str:
    store = TokenStore(path=None)
    store.access_token = access_token or None
    store.refresh_token = refresh_token or None
    try:
        with EvoluteClient(token_store=store) as client:
            car_id = client.default_car_id()
            telemetry = client.get_telemetry(car_id=car_id)
            sensors = dict(getattr(telemetry, "sensors", None) or {})
            soc = sensors.get("batteryPercentage")
            odometer = sensors.get("odometer")
            stock_range = sensors.get("remainsBatteryMileage")
            if soc is None or odometer is None:
                raise ValueError("evaconnect вернул телеметрию без SOC или одометра")
            ready_value = getattr(telemetry, "is_car_state_ready", None)
            ready = ready_value if isinstance(ready_value, bool) else None
            payload = {
                "ok": True,
                "soc": float(soc),
                "odometer": float(odometer),
                "stock_range": None if stock_range in (None, "") else float(stock_range),
                "online": bool(getattr(telemetry, "is_online", False)),
                "ready": ready,
                "updated_at": str(getattr(telemetry, "car_state_updated_at", "") or ""),
                # Preserve the complete decoded telemetry response, including
                # top-level fields and every sensor. Redact account/vehicle identifiers.
                "sensors_json": json.dumps(
                    _redact_api_value(
                        getattr(telemetry, "api_raw", None)
                        or {"sensors": getattr(telemetry, "sensors_raw", None) or sensors}
                    ),
                    ensure_ascii=False,
                    separators=(",", ":"),
                    default=str,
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
        payload = {"ok": False, "error": error}
    payload["access_token"] = store.access_token or ""
    payload["refresh_token"] = store.refresh_token or ""
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":"))

def _first_last_pair(value):
    """Return only the confirmed first/last values from a server trip summary."""
    if isinstance(value, dict):
        return {"first": value.get("first"), "last": value.get("last")}
    if value is None:
        return {"first": None, "last": None}
    return {
        "first": getattr(value, "first", None),
        "last": getattr(value, "last", None),
    }


def _safe_server_trip(trip):
    """Allowlist trip summary fields; never return description, addresses or GPS points."""
    return {
        "travel_id": getattr(trip, "id", None),
        "segment_start_time": getattr(trip, "segment_start_time", None),
        "segment_end_time": getattr(trip, "segment_end_time", None),
        "start_date": getattr(trip, "start_date", None),
        "end_date": getattr(trip, "end_date", None),
        "title": getattr(trip, "title", None),
        "server_distance_raw": getattr(trip, "distance", None),
        "server_battery_consumption_raw": getattr(trip, "battery_consumption", None),
        "odometer": _first_last_pair(getattr(trip, "odometer", None)),
        "battery": _first_last_pair(getattr(trip, "battery", None)),
    }


def _safe_server_trip_details(trip):
    """Allowlist detail fields. Route coordinates and start/end addresses are never returned."""
    points = getattr(trip, "points", None) or []
    points_total = getattr(trip, "points_total", None)
    if points_total is None and points:
        points_total = len(points)
    return {
        "travel_id": getattr(trip, "id", None),
        "segment_start_time": getattr(trip, "segment_start_time", None),
        "segment_end_time": getattr(trip, "segment_end_time", None),
        "server_distance_raw": getattr(trip, "distance", None),
        "server_battery_consumption_raw": getattr(trip, "battery_consumption", None),
        "odometer": _first_last_pair(getattr(trip, "odometer", None)),
        "battery": _first_last_pair(getattr(trip, "battery", None)),
        "points_total": points_total,
    }


def fetch_server_trip_details(access_token: str, refresh_token: str, travel_id: int, start_time: int) -> str:
    """Fetch one EVA Assist trip's safe summary only; never expose addresses or GPS coordinates."""
    store = TokenStore(path=None)
    store.access_token = access_token or None
    store.refresh_token = refresh_token or None
    try:
        with EvoluteClient(token_store=store) as client:
            car_id = client.default_car_id()
            trip = client.get_trip(car_id, int(travel_id), int(start_time))
            payload = {"ok": True, "trip": _safe_server_trip_details(trip)}
    except Exception as exc:
        payload = _error_payload(exc)
    payload["access_token"] = store.access_token or ""
    payload["refresh_token"] = store.refresh_token or ""
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":"), default=str)


def fetch_server_trips(access_token: str, refresh_token: str, limit: int = 20, offset: int = 0) -> str:
    """Fetch read-only trip summaries from EVA Assist; omit addresses and route coordinates."""
    store = TokenStore(path=None)
    store.access_token = access_token or None
    store.refresh_token = refresh_token or None
    try:
        safe_limit = max(1, min(int(limit), 20))
        safe_offset = max(0, min(int(offset), 10000))
        with EvoluteClient(token_store=store) as client:
            car_id = client.default_car_id()
            page = client.list_trips(car_id, limit=safe_limit, offset=safe_offset)
            payload = {
                "ok": True,
                "rows": [_safe_server_trip(trip) for trip in (page.rows or [])],
                "total": getattr(page, "total", None),
                "offset": getattr(page, "offset", safe_offset),
                "limit": getattr(page, "limit", safe_limit),
            }
    except Exception as exc:
        payload = _error_payload(exc)
    payload["access_token"] = store.access_token or ""
    payload["refresh_token"] = store.refresh_token or ""
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":"), default=str)

