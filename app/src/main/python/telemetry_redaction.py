"""Privacy filtering for decoded EVA Assist telemetry payloads.

This module intentionally depends only on the Python standard library so its
redaction behavior can be unit-tested outside the Android/Chaquopy runtime.
"""
from __future__ import annotations

import re
from typing import Any


def _is_sensitive_api_key(key: Any) -> bool:
    """Recognize sensitive names in snake_case, kebab-case and camelCase payloads."""
    original = str(key)
    normalized = re.sub(r"[^a-z0-9]", "", original.lower())
    if normalized == "id" or any(
        marker in normalized
        for marker in (
            "accesstoken", "refreshtoken", "usertoken", "authorization",
            "password", "secret", "apikey", "imei", "vin", "phone",
            "userid", "carid", "vehicleid", "accountid", "tripid", "travelid",
        )
    ):
        return True
    if any(
        marker in normalized
        for marker in (
            "address", "addr", "location", "latitude", "longitude",
            "gps", "coordinate", "destination", "origin", "place",
            "route", "polyline", "waypoint", "geohash", "geofence",
            "street", "postalcode", "postcode",
        )
    ):
        return True
    if normalized.endswith(("position", "points", "track", "course")):
        return True
    return bool(
        normalized in {"lat", "lon", "lng"}
        or re.search(r"(?:^|[_-])(lat|lon|lng)$", original, re.IGNORECASE)
        or (
            len(original) > 3
            and original[-3].isupper()
            and normalized.endswith(("lat", "lon", "lng"))
        )
    )


def redact_api_value(value: Any) -> Any:
    """Keep useful telemetry while masking account, vehicle and route identifiers."""
    if isinstance(value, dict):
        result = {}
        for key, item in value.items():
            if _is_sensitive_api_key(key):
                result[str(key)] = "[REDACTED]"
            else:
                result[str(key)] = redact_api_value(item)
        return result
    if isinstance(value, (list, tuple)):
        return [redact_api_value(item) for item in value]
    if value is None or isinstance(value, (str, int, float, bool)):
        return value
    return str(value)


def redact_error_message(message: Any) -> str:
    """Remove credentials and account, vehicle and route identifiers from errors."""
    safe = str(message) or "Unknown error"
    safe = re.sub(
        r"/client-bff-service/telemetry/[^\\s?]+",
        "/client-bff-service/telemetry/{vehicle}",
        safe,
        flags=re.IGNORECASE,
    )
    safe = re.sub(
        r"/car-service/travels/(?:search|details)/[^\\s?]+",
        "/car-service/travels/{redacted}",
        safe,
        flags=re.IGNORECASE,
    )
    safe = re.sub(r"(?<=/)[0-9a-fA-F]{24}(?=/|[?&#\\s]|$)", "{id}", safe)
    credential = (
        r"(?i)([\"']?(?:access[-_]?token|refresh[-_]?token|user[-_]?token|"
        r"authorization|api[-_]?key|password|secret|imei|vin|phone)[\"']?"
        r"\\s*[:=]\\s*)(?:(?:Bearer)\\s+)?"
        r"(\"[^\"]*\"|'[^']*'|[^,;\\s&}]+)"
    )
    safe = re.sub(credential, r"\\1[REDACTED]", safe)
    return re.sub(r"[\\r\\n\\t]+", " ", safe).strip()
