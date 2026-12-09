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


def _normalized_samples(samples_json: str) -> list[dict[str, Any]]:
    try:
        raw = json.loads(samples_json)
        if not isinstance(raw, list):
            return []
    except (TypeError, ValueError, json.JSONDecodeError):
        return []
    rows: dict[int, dict[str, Any]] = {}
    for item in raw:
        if not isinstance(item, dict):
            continue
        at = _finite_number(item.get("captured_at_ms"))
        odo = _finite_number(item.get("odometer_km"))
        soc = _finite_number(item.get("soc_percent"))
        if at is None or odo is None or soc is None or at <= 0 or odo < 0 or not 0 <= soc <= 100:
            continue
        timestamp = int(at)
        if timestamp not in rows:
            rows[timestamp] = {
                "captured_at_ms": timestamp, "odometer_km": odo, "soc_percent": soc,
                "online": item.get("online") is True, "charging": item.get("charging") is True,
            }
    return [rows[key] for key in sorted(rows)]


def _plausible_odometer_delta(distance_km: float, elapsed_ms: int) -> bool:
    if not math.isfinite(distance_km) or distance_km <= 0 or elapsed_ms <= 0:
        return False
    return distance_km <= elapsed_ms / 3_600_000.0 * 180.0 + 0.1 + 1e-9


def _soc_consumption_events(samples: list[dict[str, Any]], *,
                            minimum_interval_distance_km: float = 0.0,
                            ignore_elapsed_time: bool = False,
                            reset_baseline_at_ms: set[int] | None = None) -> dict[str, Any]:
    """Python implementation of the accepted SOC-event stream used by battery analytics."""
    reset_points = reset_baseline_at_ms or set()
    intervals: list[dict[str, Any]] = []
    baseline = None
    previous_telemetry = None
    invalid_since_baseline = False
    charging_since_baseline = False
    pending_gap = False
    last_charge_boundary_at_ms = None
    excluded = 0
    epsilon = 0.0001
    max_gap_ms = 180_000
    max_interval_distance_km = 300.0

    for sample in samples:
        at = sample["captured_at_ms"]
        if at in reset_points:
            baseline = sample
            previous_telemetry = sample
            invalid_since_baseline = False
            charging_since_baseline = sample["charging"]
            pending_gap = False
            continue

        if not sample["online"]:
            invalid_since_baseline = True
            pending_gap = True
            if sample["charging"]:
                charging_since_baseline = True
                last_charge_boundary_at_ms = at
            previous_telemetry = sample
            continue

        previous_poll = previous_telemetry
        if previous_poll is not None:
            elapsed = at - previous_poll["captured_at_ms"]
            poll_distance = sample["odometer_km"] - previous_poll["odometer_km"]
            if ((not ignore_elapsed_time and elapsed > max_gap_ms) or
                poll_distance < -epsilon or
                (poll_distance > epsilon and
                 ((not ignore_elapsed_time and not _plausible_odometer_delta(poll_distance, elapsed)) or
                  poll_distance > max_interval_distance_km))):
                invalid_since_baseline = True
                pending_gap = True

            if previous_poll["charging"] or sample["charging"]:
                charging_since_baseline = True
                last_charge_boundary_at_ms = at

            if previous_poll["charging"] and not sample["charging"]:
                baseline = sample
                charging_since_baseline = False
                invalid_since_baseline = False
                pending_gap = True
                previous_telemetry = sample
                continue

        if sample["charging"]:
            charging_since_baseline = True
            last_charge_boundary_at_ms = at

        previous_event = baseline
        if previous_event is None:
            baseline = sample
            previous_telemetry = sample
            continue

        if invalid_since_baseline:
            delta_soc = sample["soc_percent"] - previous_event["soc_percent"]
            delta_km = sample["odometer_km"] - previous_event["odometer_km"]
            if delta_soc > epsilon:
                excluded += 1
            elif (delta_km > epsilon and delta_km >= minimum_interval_distance_km and
                  delta_km <= max_interval_distance_km):
                intervals.append({"distance_km": delta_km, "soc_drop_percent": -delta_soc,
                                  "captured_at_ms": at, "gap_before": pending_gap})
            elif delta_km > epsilon:
                excluded += 1
            baseline = sample
            invalid_since_baseline = False
            charging_since_baseline = sample["charging"]
            pending_gap = delta_soc > epsilon
            previous_telemetry = sample
            continue

        delta_soc = sample["soc_percent"] - previous_event["soc_percent"]
        if abs(delta_soc) >= 1.0:
            distance = sample["odometer_km"] - previous_event["odometer_km"]
            elapsed_from_event = at - previous_event["captured_at_ms"]
            wait_for_minimum_distance = False
            if (distance < -epsilon or distance > max_interval_distance_km or
                (not ignore_elapsed_time and distance > epsilon and
                 not _plausible_odometer_delta(distance, elapsed_from_event))):
                excluded += 1
                pending_gap = True
            elif delta_soc > 0.0:
                if distance > epsilon:
                    excluded += 1
                    pending_gap = True
            elif distance <= epsilon:
                excluded += 1
            elif charging_since_baseline or sample["charging"]:
                excluded += 1
                pending_gap = True
            elif distance < minimum_interval_distance_km:
                wait_for_minimum_distance = True
            else:
                intervals.append({"distance_km": distance, "soc_drop_percent": -delta_soc,
                                  "captured_at_ms": at, "gap_before": pending_gap})
                pending_gap = False
            if not wait_for_minimum_distance:
                baseline = sample
                charging_since_baseline = sample["charging"]

        previous_telemetry = sample

    return {"intervals": intervals, "last_charge_boundary_at_ms": last_charge_boundary_at_ms,
            "excluded_interval_count": excluded}


def analyze_driving_efficiency(samples_json: str) -> str:
    samples = _normalized_samples(samples_json)
    history = _soc_consumption_events(samples, minimum_interval_distance_km=1.0,
                                       ignore_elapsed_time=True)
    values: list[float] = []
    distance_total = 0.0
    soc_used_total = 0.0
    for interval in history["intervals"]:
        distance = interval["distance_km"]
        drop = interval["soc_drop_percent"]
        distance_total += distance
        soc_used_total += drop
        if distance > 0.0001 and drop > 0.0001:
            values.append(distance / drop)
            values = values[-3:]
    km_per_soc = sum(values) / len(values) if values else None
    return json.dumps({
        "distance_km": distance_total,
        "soc_consumed_percent": soc_used_total,
        "interval_count": len(history["intervals"]),
        "excluded_interval_count": history["excluded_interval_count"],
        "km_per_soc_percent": km_per_soc,
    }, ensure_ascii=False, separators=(",", ":"))


def _window_add(values: list[float], distance_km: float, soc_drop_percent: float) -> float:
    if distance_km > 0.0001 and soc_drop_percent > 0.0001:
        rate = distance_km / soc_drop_percent
        if math.isfinite(rate) and rate > 0.0001:
            values.append(rate)
            del values[:-3]
    return sum(values) / len(values) if values else 3.5


def _consumption_from_km_per_soc(km_per_soc_percent: float) -> float:
    return BATTERY_CAPACITY_KWH / km_per_soc_percent


def analyze_battery_consumption(samples_json: str, trip_report_json: str,
                                now_ms: int, day_start_ms: int) -> str:
    """Calculate all SOC-derived battery-consumption series from the shared event stream."""
    samples = _normalized_samples(samples_json)
    try:
        trip_report = json.loads(trip_report_json)
        if not isinstance(trip_report, dict):
            trip_report = {}
    except (TypeError, ValueError, json.JSONDecodeError):
        trip_report = {}
    trips = trip_report.get("trips") if isinstance(trip_report.get("trips"), list) else []
    canonical = trip_report.get("odometer_intervals") if isinstance(trip_report.get("odometer_intervals"), list) else []
    canonical = [x for x in canonical if isinstance(x, dict)]
    reset_points = {int(_finite_number(t.get("started_at_ms"))) for t in trips
                    if isinstance(t, dict) and _finite_number(t.get("started_at_ms")) is not None}
    history = _soc_consumption_events(samples, minimum_interval_distance_km=1.0,
                                      ignore_elapsed_time=True, reset_baseline_at_ms=reset_points)
    last_charge = history["last_charge_boundary_at_ms"]

    day_start = int(day_start_ms)

    def canonical_distance_at(at_ms: int, since_ms: int | None = None) -> float:
        total = 0.0
        for item in canonical:
            to_at = _finite_number(item.get("to_at_ms"))
            from_at = _finite_number(item.get("from_at_ms"))
            distance = _finite_number(item.get("distance_km"))
            if to_at is not None and from_at is not None and distance is not None:
                if to_at <= at_ms and (since_ms is None or from_at >= since_ms):
                    total += distance
        return total

    all_window: list[float] = []
    today_window: list[float] = []
    since_charge_window: list[float] = []
    trip_window: list[float] = []
    history_window: list[float] = []
    current_trip_window: list[float] = []
    trip_points: list[dict[str, Any]] = []
    since_charge_points: list[dict[str, Any]] = []
    history_points: list[dict[str, Any]] = []
    current_trip_points: list[dict[str, Any]] = []
    history_trip_start = None
    history_trip_initialized = False
    current_trip = next((t for t in trips if isinstance(t, dict) and t.get("completed") is False), None)
    if current_trip is None:
        current_trip = next((t for t in trips if isinstance(t, dict)), None)
    current_trip_start = _finite_number(current_trip.get("started_at_ms")) if current_trip else None
    if current_trip is not None and current_trip_start is not None:
        current_trip_points.append({
            "distance_km": 0.0,
            "consumption_kwh_per_100km": _consumption_from_km_per_soc(3.5),
            "captured_at_ms": int(current_trip_start), "gap_before": False, "estimated": True,
        })

    for interval in history["intervals"]:
        distance = interval["distance_km"]
        drop = interval["soc_drop_percent"]
        at = interval["captured_at_ms"]
        all_rate = _window_add(all_window, distance, drop)
        interval_trip = next((t for t in trips if isinstance(t, dict) and
                              (_finite_number(t.get("started_at_ms")) or 0) <= at <=
                              (_finite_number(t.get("ended_at_ms")) or 0)), None)
        interval_trip_start = _finite_number(interval_trip.get("started_at_ms")) if interval_trip else None
        if not history_trip_initialized or interval_trip_start != history_trip_start:
            history_window = []
            history_trip_start = interval_trip_start
            history_trip_initialized = True
        history_rate = _window_add(history_window, distance, drop)
        history_points.append({
            "distance_km": canonical_distance_at(at),
            "consumption_kwh_per_100km": _consumption_from_km_per_soc(history_rate),
            "captured_at_ms": at, "gap_before": interval["gap_before"], "estimated": False,
        })
        if day_start <= at <= now_ms:
            _window_add(today_window, distance, drop)

        if current_trip is not None:
            start = _finite_number(current_trip.get("started_at_ms")) or 0
            end = _finite_number(current_trip.get("ended_at_ms")) or 0
            if start <= at <= end:
                if interval["gap_before"]:
                    current_trip_window = []
                state_rate = _window_add(current_trip_window, distance, drop)
                current_trip_points.append({
                    "distance_km": canonical_distance_at(at, int(current_trip_start)) if current_trip_start is not None else 0.0,
                    "consumption_kwh_per_100km": _consumption_from_km_per_soc(state_rate),
                    "captured_at_ms": at, "gap_before": interval["gap_before"],
                    "estimated": not bool(current_trip_window),
                })

        in_last_charge_cycle = last_charge is None or at >= last_charge
        if in_last_charge_cycle:
            state_rate = _window_add(trip_window, distance, drop)
            trip_points.append({
                "distance_km": canonical_distance_at(at, int(last_charge) if last_charge is not None else None),
                "consumption_kwh_per_100km": _consumption_from_km_per_soc(state_rate),
                "captured_at_ms": at, "gap_before": interval["gap_before"], "estimated": False,
            })
        if last_charge is not None and at >= last_charge:
            state_rate = _window_add(since_charge_window, distance, drop)
            since_charge_points.append({
                "distance_km": canonical_distance_at(at, int(last_charge)),
                "consumption_kwh_per_100km": _consumption_from_km_per_soc(state_rate),
                "captured_at_ms": at, "gap_before": interval["gap_before"], "estimated": False,
            })

    if current_trip is not None and current_trip_points:
        trip_distance = _finite_number(current_trip.get("distance_km")) or 0.0
        last_point_distance = current_trip_points[-1]["distance_km"]
        if trip_distance > last_point_distance + 0.0001:
            current_trip_points.append({
                "distance_km": trip_distance,
                "consumption_kwh_per_100km": current_trip_points[-1]["consumption_kwh_per_100km"],
                "captured_at_ms": int(_finite_number(current_trip.get("ended_at_ms")) or now_ms),
                "gap_before": False, "estimated": True,
            })

    total_distance = sum((_finite_number(x.get("distance_km")) or 0.0) for x in canonical)
    return json.dumps({
        "average_kwh_per_100km": _consumption_from_km_per_soc(sum(all_window) / len(all_window) if all_window else 3.5),
        "today_kwh_per_100km": _consumption_from_km_per_soc(sum(today_window) / len(today_window) if today_window else 3.5),
        "since_charge_kwh_per_100km": _consumption_from_km_per_soc(sum(since_charge_window) / len(since_charge_window) if since_charge_window else 3.5) if last_charge is not None else None,
        "trip_points": trip_points, "since_charge_points": since_charge_points,
        "history_points": history_points, "current_trip_points": current_trip_points,
        "total_distance_km": total_distance,
        "today_distance_km": _finite_number(trip_report.get("distance_today_km")) or 0.0,
        "since_charge_distance_km": _finite_number(trip_report.get("distance_since_last_charge_km")),
        "last_charge_boundary_at_ms": last_charge,
        "excluded_interval_count": history["excluded_interval_count"],
    }, ensure_ascii=False, separators=(",", ":"))


def analyze_charging_sessions(samples_json: str) -> str:
    """Reconstruct cable-insertion sessions from locally persisted vehicle signals."""
    samples = [s for s in _normalized_samples(samples_json) if 0.0 <= s["soc_percent"] <= 100.0]
    sessions: list[dict[str, Any]] = []
    first = None
    last = None
    count = 0

    def finish(status: str, end_at: int | None = None, end_soc: float | None = None) -> None:
        nonlocal first, last, count
        if first is None:
            return
        end = last or first
        sessions.append({
            "started_at_ms": first["captured_at_ms"],
            "ended_at_ms": end_at if end_at is not None else end["captured_at_ms"],
            "start_soc_percent": first["soc_percent"],
            "end_soc_percent": end_soc if end_soc is not None else end["soc_percent"],
            "sample_count": count,
            "status": status,
        })
        first = None
        last = None
        count = 0

    for sample in samples:
        previous = last
        if previous is not None and sample["captured_at_ms"] - previous["captured_at_ms"] > 90_000:
            finish("INTERRUPTED")
        if not sample["online"]:
            finish("INTERRUPTED")
            continue
        if sample["charging"]:
            if first is None:
                first = sample
            last = sample
            count += 1
        elif first is not None:
            finish("COMPLETED", sample["captured_at_ms"], sample["soc_percent"])
    if first is not None:
        finish("CONNECTED")
    sessions.reverse()
    return json.dumps({"sessions": sessions, "sample_count": len(samples)},
                      ensure_ascii=False, separators=(",", ":"))


_BATTERY_SENSOR_TERMS = (
    "voltage", "volt", "temperature", "temp", "coolant", "cabin", "interior",
    "salon", "ambient", "outside", "outdoor", "climate", "hvac", "setpoint",
    "settemp", "targettemp", "desiredtemp", "airtemp", "soh", "stateofhealth",
    "batteryhealth", "current", "amp", "soc", "stateofcharge", "chargelevel",
)


def _is_soc_path(path: str) -> bool:
    normalized = "".join(ch for ch in path.lower() if ch.isalnum())
    return "soc" in normalized or "stateofcharge" in normalized or "chargelevel" in normalized


def _extract_battery_sensor_values(raw_json: str) -> dict[str, float]:
    if not raw_json:
        return {}
    try:
        root = json.loads(raw_json)
    except (TypeError, ValueError, json.JSONDecodeError):
        return {}
    result: dict[str, float] = {}

    def walk(value: Any, path: str, depth: int) -> None:
        if depth > 6 or len(result) >= 300:
            return
        if isinstance(value, dict):
            for key, item in value.items():
                walk(item, f"{path}.{key}" if path else str(key), depth + 1)
        elif isinstance(value, list):
            for index, item in enumerate(value[:12]):
                walk(item, f"{path}[{index}]", depth + 1)
        elif value is None or isinstance(value, bool):
            return
        else:
            normalized = "".join(ch for ch in path.lower() if ch.isalnum())
            if any(term in normalized for term in _BATTERY_SENSOR_TERMS):
                try:
                    number = float(str(value).removesuffix("%"))
                except (TypeError, ValueError):
                    return
                if math.isfinite(number):
                    result[path] = number
    walk(root, "", 0)
    return result


def _metric_group(path: str) -> str:
    normalized = "".join(ch for ch in path.lower() if ch.isalnum())
    if ("12vbattery" in normalized or "auxiliarybattery" in normalized or
        "auxiliaryvoltage" in normalized or "lowvoltagebattery" in normalized):
        return "AUXILIARY_BATTERY"
    if (_is_soc_path(path) or "tractionbattery" in normalized or "packvoltage" in normalized or
        "packcurrent" in normalized or "packtemp" in normalized or "batteryvoltage" in normalized or
        "batterycurrent" in normalized or "batterytemp" in normalized or
        "batteryhealth" in normalized or "stateofhealth" in normalized or "soh" in normalized):
        return "TRACTION_BATTERY"
    if any(term in normalized for term in (
        "cabin", "interior", "salon", "ambient", "outside", "outdoor", "climate",
        "hvac", "coolant", "setpoint", "targettemp", "desiredtemp"
    )):
        return "CLIMATE"
    return "OTHER"


def _metric_priority(path: str) -> int:
    normalized = "".join(ch for ch in path.lower() if ch.isalnum())
    if _is_soc_path(path):
        return 0
    if "tractionbatterytemp" in normalized or "batterytemp" in normalized or "packtemp" in normalized:
        return 1
    if "soh" in normalized or "stateofhealth" in normalized or "batteryhealth" in normalized:
        return 2
    if "12vbatteryvoltage" in normalized or "auxiliaryvoltage" in normalized:
        return 5
    if "batteryvoltage" in normalized or "packvoltage" in normalized or "voltage" in normalized:
        return 3
    if "current" in normalized or "amp" in normalized:
        return 4
    return 10


def analyze_battery_history(history_json: str) -> str:
    """Extract, normalize and quality-filter battery/climate sensor series."""
    try:
        history = json.loads(history_json)
        if not isinstance(history, list):
            history = []
    except (TypeError, ValueError, json.JSONDecodeError):
        history = []
    series: dict[str, list[dict[str, Any]]] = {}
    soc_path = "SOC"
    for row in history:
        if not isinstance(row, dict):
            continue
        captured = str(row.get("captured_at") or "").strip().replace("Z", "+00:00")
        try:
            at = datetime.fromisoformat(captured)
            at_ms = int(at.timestamp() * 1000)
        except (TypeError, ValueError, OverflowError):
            continue
        values = _extract_battery_sensor_values(str(row.get("sensors_json") or ""))
        if soc_path == "SOC":
            found_soc = next((key for key in values if _is_soc_path(key)), None)
            if found_soc is not None:
                soc_path = found_soc
        for path, value in values.items():
            series.setdefault(path, []).append({
                "at_ms": at_ms, "value": value,
                "odometer": _finite_number(row.get("odometer")),
            })
        if not any(_is_soc_path(key) for key in values):
            soc = _finite_number(row.get("soc"))
            odo = _finite_number(row.get("odometer"))
            if soc is not None and 0.0 <= soc <= 100.0:
                series.setdefault(soc_path, []).append({"at_ms": at_ms, "value": soc, "odometer": odo})

    alerts: list[str] = []
    metrics: list[dict[str, Any]] = []
    for path, raw_points in series.items():
        ordered = sorted(raw_points, key=lambda point: point["at_ms"])
        if not ordered:
            continue
        rejected: set[int] = set()
        for index in range(1, len(ordered) - 1):
            before, spike, after = ordered[index - 1:index + 2]
            if (spike["at_ms"] - before["at_ms"] > 180_000 or
                after["at_ms"] - spike["at_ms"] > 180_000):
                continue
            baseline = before["value"]
            deviates = abs(spike["value"] - baseline) >= max(abs(baseline) * 0.20, 1.0)
            returns = abs(after["value"] - baseline) <= max(abs(baseline) * 0.05, 0.5)
            if deviates and returns:
                rejected.add(index)
                alerts.append(f"{path}: одиночный скачок {spike['value']:.2f} — исключён из графика как вероятная ошибка телеметрии")
        trusted = [point for index, point in enumerate(ordered) if index not in rejected] or ordered
        values = [point["value"] for point in trusted]
        metrics.append({
            "path": path, "latest": values[-1], "min": min(values), "max": max(values),
            "samples": len(trusted), "change": values[-1] - values[0],
            "group": _metric_group(path), "points": trusted,
        })
    metrics.sort(key=lambda metric: (_metric_priority(metric["path"]), metric["path"].lower()))
    return json.dumps({"metrics": metrics, "alerts": alerts[:8]},
                      ensure_ascii=False, separators=(",", ":"))
