"""Pure Python analytics used by the EvaAssist -> Core -> Presentation pipeline.

The module accepts normalized local observations only. It never performs network
requests and never issues vehicle commands.
"""
from __future__ import annotations

import json
import math
from datetime import datetime
from typing import Any

BATTERY_CAPACITY_KWH = 52.0
REQUIRED_RANGE_INTERVALS = 8
MAX_SOC_DROP_PER_KM = 20.0
TRIP_AVERAGE_WINDOW = 20


def _finite_number(value: Any) -> float | None:
    try:
        number = float(value)
    except (TypeError, ValueError):
        return None
    return number if math.isfinite(number) else None


def _api_timestamp(value: Any) -> datetime | None:
    if value is None or str(value).strip() == "":
        return None
    raw = str(value).strip().replace("Z", "+00:00")
    try:
        return datetime.fromisoformat(raw)
    except ValueError:
        return None


def estimate_range(current_soc_percent: float, samples_json: str,
                   oem_range_km: float | None = None) -> str:
    """Estimate range from the last eight real 1-km SOC intervals.

    No interpolation is performed. Every interval must be exactly 1 km,
    online at both ends, non-charging, chronological, and have a positive
    SOC drop no greater than 20 percentage points.
    """
    soc = _finite_number(current_soc_percent)
    oem = _finite_number(oem_range_km)
    try:
        samples = json.loads(samples_json)
        if not isinstance(samples, list):
            raise ValueError("samples must be a list")
    except (TypeError, ValueError, json.JSONDecodeError):
        samples = []

    valid_drops: list[float] = []
    for previous, current in zip(samples, samples[1:]):
        if not isinstance(previous, dict) or not isinstance(current, dict):
            continue
        p_odo = _finite_number(previous.get("odometer_km"))
        c_odo = _finite_number(current.get("odometer_km"))
        p_soc = _finite_number(previous.get("soc_percent"))
        c_soc = _finite_number(current.get("soc_percent"))
        p_time = _finite_number(previous.get("captured_at_ms"))
        c_time = _finite_number(current.get("captured_at_ms"))
        if None in (p_odo, c_odo, p_soc, c_soc, p_time, c_time):
            continue
        if c_time <= p_time or c_time - p_time > 90_000 or c_odo < p_odo:
            continue
        if abs((c_odo - p_odo) - 1.0) > 1e-4:
            continue
        previous_api = previous.get("api_updated_at")
        current_api = current.get("api_updated_at")
        if previous_api and current_api:
            if str(previous_api).strip() == str(current_api).strip():
                continue
            p_api = _api_timestamp(previous_api)
            c_api = _api_timestamp(current_api)
            if p_api is not None and c_api is not None and c_api <= p_api:
                continue
        if previous.get("online") is not True or current.get("online") is not True:
            continue
        if previous.get("charging") is True or current.get("charging") is True:
            continue
        drop = p_soc - c_soc
        if not (0.0 < drop <= MAX_SOC_DROP_PER_KM):
            continue
        valid_drops.append(drop)

    valid_drops = valid_drops[-REQUIRED_RANGE_INTERVALS:]
    if soc is None or not 0.0 <= soc <= 100.0:
        result = {"available": False, "reason": "INVALID_SOC"}
    elif len(valid_drops) < REQUIRED_RANGE_INTERVALS:
        result = {
            "available": oem is not None and oem >= 0.0,
            "range_km": oem if oem is not None and oem >= 0.0 else None,
            "soc_per_100km": None,
            "distance_window_km": 0.0,
            "source": "OEM_REMAINS_MILEAGE",
            "valid_intervals": len(valid_drops),
        }
    else:
        mean_drop = sum(valid_drops) / len(valid_drops)
        result = {
            "available": mean_drop > 0.0,
            "range_km": soc / mean_drop if mean_drop > 0.0 else None,
            "soc_per_100km": mean_drop * 100.0,
            "distance_window_km": float(len(valid_drops)),
            "source": "CORE_RANGE_ESTIMATOR_8KM",
            "valid_intervals": len(valid_drops),
        }
    return json.dumps(result, ensure_ascii=False, separators=(",", ":"))


def analyze_dashboard_consumption(trips_json: str, current_state: str = "auto") -> str:
    """Return the single dashboard consumption value.

    During a trip, only that trip's accepted SOC/odometer intervals are used;
    if insufficient, the result is null (not a stale historical average).
    Between trips, use the distance-weighted average of the last 20 valid
    completed trips.
    """
    try:
        trips = json.loads(trips_json)
        if not isinstance(trips, list):
            raise ValueError("trips must be a list")
    except (TypeError, ValueError, json.JSONDecodeError):
        trips = []

    def measured(trip: dict[str, Any]) -> tuple[float, float] | None:
        distance = _finite_number(trip.get("efficiency_distance_km"))
        soc_drop = _finite_number(trip.get("efficiency_soc_drop_percent"))
        intervals = _finite_number(trip.get("efficiency_interval_count"))
        if distance is None or soc_drop is None or intervals is None:
            return None
        if distance <= 0.0 or soc_drop <= 0.0 or intervals <= 0.0:
            return None
        return soc_drop * BATTERY_CAPACITY_KWH / 100.0, distance

    completed = [t for t in trips if isinstance(t, dict) and t.get("completed") is True]
    completed.sort(key=lambda t: _finite_number(t.get("ended_at_ms")) or 0.0)
    valid = [item for item in (measured(t) for t in completed) if item is not None][-TRIP_AVERAGE_WINDOW:]
    total_energy = sum(item[0] for item in valid)
    total_distance = sum(item[1] for item in valid)
    average = total_energy / total_distance * 100.0 if total_distance > 0.0 else None

    current = current_state.strip().lower()
    if current == "auto":
        is_current = any(isinstance(t, dict) and t.get("completed") is False for t in trips)
    else:
        is_current = current == "true"
    if is_current:
        open_trips = [t for t in trips if isinstance(t, dict) and t.get("completed") is False]
        open_trip = max(open_trips, key=lambda t: _finite_number(t.get("started_at_ms")) or 0.0) if open_trips else None
        current_values = measured(open_trip) if open_trip is not None else None
        value = (current_values[0] / current_values[1] * 100.0) if current_values else None
        label = "Текущий"
        count = 1 if current_values else 0
    else:
        value = average
        label = "Средний"
        count = len(valid)
    return json.dumps({
        "value_kwh_per_100km": value,
        "label": label,
        "measured_trip_count": count,
        "window_trip_count": len(valid),
        "total_energy_kwh": total_energy,
        "total_distance_km": total_distance,
    }, ensure_ascii=False, separators=(",", ":"))
