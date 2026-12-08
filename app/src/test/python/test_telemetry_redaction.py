import unittest

from telemetry_redaction import (
    redact_api_value as _redact_api_value,
    redact_error_message as _redact_error_message,
)


class TelemetryRedactionTest(unittest.TestCase):
    def test_redacts_sensitive_camel_case_fields_recursively(self):
        source = {
            "batteryPercentage": 73,
            "odometer": 1520,
            "currentPosition": {"lat": 55.7, "lon": 37.6},
            "routePoints": [{"latitude": 55.7, "longitude": 37.6}],
            "route": "private",
            "polyline": "private",
            "waypoint": "private",
            "vehicleLocation": "private",
            "startAddress": "private",
            "accessToken": "private",
            "tripId": 84,
            "nested": [{"gpsPoints": ["private"]}],
        }

        result = _redact_api_value(source)

        self.assertEqual(result["batteryPercentage"], 73)
        self.assertEqual(result["odometer"], 1520)
        for key in (
            "currentPosition", "routePoints", "route", "polyline",
            "waypoint", "vehicleLocation", "startAddress", "accessToken", "tripId",
        ):
            self.assertEqual(result[key], "[REDACTED]")
        self.assertEqual(result["nested"][0]["gpsPoints"], "[REDACTED]")

    def test_preserves_non_location_timestamp_and_sensor_values(self):
        source = {
            "positionAt": 1796392475629,
            "batteryPercentage": 42,
            "batteryVoltage": 13.8,
            "temperatureOutside": 8,
        }

        self.assertEqual(_redact_api_value(source), source)

    def test_redacts_snake_case_and_coordinate_variants(self):
        source = {
            "current_lat": 55.7,
            "currentLon": 37.6,
            "vehicle_id": "private",
            "refresh_token": "private",
        }

        result = _redact_api_value(source)

        for key in source:
            self.assertEqual(result[key], "[REDACTED]")

    def test_redacts_camel_case_tokens_and_personal_values_in_errors(self):
        message = (
            "request failed accessToken=access-secret "
            "refreshToken=refresh-secret Authorization: Bearer auth-secret "
            "imei=123456789012345 vin=VIN-PRIVATE phone=+79990000000"
        )
        safe = _redact_error_message(message)
        for secret in (
            "access-secret", "refresh-secret", "auth-secret",
            "123456789012345", "VIN-PRIVATE", "+79990000000",
        ):
            self.assertNotIn(secret, safe)
        self.assertGreaterEqual(safe.count("[REDACTED]"), 6)

    def test_redacts_vehicle_and_trip_identifiers_in_error_paths(self):
        safe = _redact_error_message(
            "GET /client-bff-service/telemetry/123456789012345 "
            "GET /car-service/travels/details/0123456789abcdef01234567/84 failed"
        )
        self.assertNotIn("123456789012345", safe)
        self.assertNotIn("0123456789abcdef01234567", safe)
        self.assertIn("{vehicle}", safe)
        self.assertIn("{redacted}", safe)


if __name__ == "__main__":
    unittest.main()
