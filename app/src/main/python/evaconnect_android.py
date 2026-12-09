"""Android bridge for the read-only EVA Assist API integration.

Only curated telemetry and trip fields cross into the Android app. Credentials
are held in an in-memory TokenStore here and are persisted only by Android
Keystore. Vehicle commands and charging-session endpoints are intentionally
not exposed.
"""
from __future__ import annotations

import json
from typing import Any

from evaconnect.auth import TokenStore
from evaconnect.client import EvoluteClient
from evaconnect.models import AuthTokens
from telemetry_redaction import (
    redact_api_value as _redact_api_value,
    redact_error_message as _redact_error_message,
)


def _token_store(access: str | None = None, refresh: str | None = None) -> TokenStore:
    store = TokenStore(path=None)
    store.access_token = access or None
    store.refresh_token = refresh or None
    return store


def _token_fields(client: EvoluteClient | None) -> dict[str, Any]:
    if client is None:
        return {}
    tokens = client.tokens
    result: dict[str, Any] = {}
    for output, attribute in (
        ("access_token", "access_token"),
        ("refresh_token", "refresh_token"),
        ("user_id", "user_id"),
        ("user_token", "user_token"),
        ("widget_id", "widget_id"),
    ):
        value = getattr(tokens, attribute, None)
        if value:
            result[output] = value
    return result


def _encode(ok: bool, client: EvoluteClient | None = None, **values: Any) -> str:
    payload: dict[str, Any] = {"ok": ok}
    payload.update(_token_fields(client))
    payload.update(values)
    return json.dumps(payload, ensure_ascii=False, separators=(",", ":"), default=str)


def _execute(
    access: str | None,
    refresh: str | None,
    operation: Any,
) -> str:
    client: EvoluteClient | None = None
    try:
        client = EvoluteClient(token_store=_token_store(access, refresh))
        values = operation(client)
        return _encode(True, client, **(values or {}))
    except Exception as exc:
        # Include any rotated tokens even if the subsequent API operation failed.
        return _encode(
            False,
            client,
            error=_redact_error_message(exc),
        )
    finally:
        if client is not None:
            try:
                client.close()
            except Exception:
                pass


def _normal_key(value: Any) -> str:
    return "".join(ch.lower() for ch in str(value) if ch.isalnum())


def _find_value(value: Any, names: tuple[str, ...]) -> Any:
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


def _as_number(value: Any) -> float | None:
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
    return None


def _as_bool(value: Any) -> bool | None:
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


def _field(value: Any, *names: str) -> Any:
    if isinstance(value, dict):
        for name in names:
            if name in value:
                return value[name]
        normalized = {_normal_key(key): item for key, item in value.items()}
    else:
        normalized = {_normal_key(key): item for key, item in vars(value).items()} if hasattr(value, "__dict__") else {}
    for name in names:
        key = _normal_key(name)
        if key in normalized:
            return normalized[key]
    return None


def _int_or_none(value: Any) -> int | None:
    number = _as_number(value)
    return int(number) if number is not None and number.is_integer() else None


def request_otp(phone: str, phone_country: str = "RU") -> str:
    """Request one SMS code. No account credentials are required."""
    return _execute(
        None,
        None,
        lambda client: (
            client.request_otp(str(phone).strip(), str(phone_country).strip() or "RU") or {}
        ),
    )


def sign_in(phone: str, code: str) -> str:
    """Exchange the SMS code and return the rotated pair for Android Keystore."""
    def operation(client: EvoluteClient) -> dict[str, Any]:
        tokens = client.sign_in(str(phone).strip(), str(code).strip())
        if not tokens.access_token or not tokens.refresh_token:
            raise RuntimeError("EVA Assist не вернул пару токенов")
        return {}
    return _execute(None, None, operation)


def fetch_telemetry(access: str, refresh: str) -> str:
    """Fetch one read-only vehicle snapshot; telemetry endpoint is addressed by IMEI."""
    def operation(client: EvoluteClient) -> dict[str, Any]:
        car_id = client.default_car_id()
        telemetry = client.get_telemetry(car_id=car_id)
        raw = getattr(telemetry, "api_raw", None)
        if not isinstance(raw, dict):
            raw = dict(vars(telemetry))
        soc = _as_number(_find_value(raw, (
            "batteryPercentage", "batteryPercent", "soc", "batterySoc", "socPercent"
        )))
        odometer = _as_number(_find_value(raw, (
            "odometer", "totalOdometer", "totalMileage", "mileage"
        )))
        if soc is None or odometer is None:
            raise RuntimeError("В ответе EVA Assist отсутствует SOC или одометр")
        stock_range = _as_number(_find_value(raw, (
            "remainsMileage", "remainingMileage", "remainingRange", "stockRange"
        )))
        online = _as_bool(_find_value(raw, (
            "isOnline", "online", "onlineState"
        )))
        ready = _as_bool(_find_value(raw, (
            "isCarStateReady", "ready", "isReady"
        )))
        updated_at = _find_value(raw, (
            "carStateUpdatedAt", "updatedAt", "positionAt", "timestamp"
        ))
        safe_raw = _redact_api_value(raw)
        return {
            "soc": soc,
            "odometer": odometer,
            "stock_range": stock_range,
            "online": online if online is not None else False,
            "ready": ready,
            "updated_at": updated_at,
            "sensors_json": json.dumps(safe_raw, ensure_ascii=False, separators=(",", ":"), default=str),
        }
    return _execute(access, refresh, operation)


def fetch_server_trips(
    access: str,
    refresh: str,
    limit: int = 20,
    offset: int = 0,
) -> str:
    """Fetch the server trip page, returning only non-location summary fields."""
    def operation(client: EvoluteClient) -> dict[str, Any]:
        car_id = client.default_car_id()
        page = client.list_trips(
            car_id,
            limit=max(1, min(int(limit), 100)),
            offset=max(0, int(offset)),
        )
        rows = []
        for trip in page.rows:
            trip_ref = _int_or_none(_field(
                trip, "travel_id", "travelId", "id", "_id"
            ))
            battery = _redact_api_value(_field(trip, "battery") or {})
            odometer = _redact_api_value(_field(trip, "odometer") or {})
            rows.append({
                # This transient reference is used only to request trip details;
                # it is not written to SQLite or included in telemetry exports.
                "detail_ref": trip_ref,
                "segment_start_time": _field(trip, "segment_start_time", "segmentStartTime"),
                "segment_end_time": _field(trip, "segment_end_time", "segmentEndTime"),
                "start_date": _field(trip, "start_date", "startDate"),
                "end_date": _field(trip, "end_date", "endDate"),
                "battery": battery,
                "odometer": odometer,
            })
        return {
            "total": _field(page, "total"),
            "offset": _field(page, "offset"),
            "limit": _field(page, "limit"),
            "rows": rows,
        }
    return _execute(access, refresh, operation)


def fetch_server_trip_details(
    access: str,
    refresh: str,
    travel_id: int,
    start_time_seconds: int,
) -> str:
    """Fetch safe trip aggregates; addresses, GPS points and route data are omitted."""
    def operation(client: EvoluteClient) -> dict[str, Any]:
        car_id = client.default_car_id()
        trip = client.get_trip(car_id, int(travel_id), int(start_time_seconds))
        battery = _redact_api_value(_field(trip, "battery") or {})
        odometer = _redact_api_value(_field(trip, "odometer") or {})
        distance = _field(trip, "distance", "server_distance_raw")
        consumption = _field(
            trip, "battery_consumption", "batteryConsumption",
            "server_battery_consumption_raw"
        )
        points_total = _field(trip, "points_total", "pointsTotal")
        return {
            "trip": {
                "server_distance_raw": distance,
                "server_battery_consumption_raw": consumption,
                "points_total": points_total,
                "battery": battery,
                "odometer": odometer,
            }
        }
    return _execute(access, refresh, operation)
