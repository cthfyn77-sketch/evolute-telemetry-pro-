from types import SimpleNamespace

from evaconnect.redact import public_geo_sensors, public_status
from evaconnect_android import _redact_api_value


def telemetry(sensors):
    return SimpleNamespace(
        sensors=sensors,
        is_online=True,
        online_state="online",
        car_state_updated_at="2026-01-01T00:00:00Z",
        buttons=[],
        warnings=[],
    )


def test_geo_projection_is_hidden_without_explicit_opt_in():
    value = telemetry({"lat": 55.75, "lon": 37.61, "course": 90, "batteryPercentage": 70})

    assert public_geo_sensors(value) == {}
    status = public_status(value, include_pii=False)
    assert "geo" not in status
    assert "55.75" not in str(status)
    assert "37.61" not in str(status)


def test_geo_projection_returns_only_valid_vehicle_coordinates_after_opt_in():
    value = telemetry({
        "lat": "55.75",
        "lon": "37.61",
        "course": "90",
        "batteryPercentage": 70,
        "vin": "must-not-be-included",
    })

    assert public_geo_sensors(value, include_pii=True) == {
        "lat": 55.75,
        "lon": 37.61,
        "course": 90.0,
    }
    status = public_status(value, include_pii=True)
    assert status["geo"] == {"lat": 55.75, "lon": 37.61, "course": 90.0}
    assert "vin" not in str(status["geo"])


def test_geo_projection_rejects_invalid_and_non_finite_values():
    value = telemetry({
        "lat": 91,
        "lon": float("nan"),
        "course": 361,
    })

    assert public_geo_sensors(value, include_pii=True) == {}


def test_raw_android_payload_never_contains_geo_values():
    raw = {
        "sensors": {
            "lat": 55.75,
            "lon": 37.61,
            "course": 90,
            "batteryPercentage": 70,
        }
    }

    redacted = _redact_api_value(raw)
    assert redacted == {"sensors": {"batteryPercentage": 70}}
