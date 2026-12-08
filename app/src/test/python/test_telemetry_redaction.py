import unittest

from telemetry_redaction import redact_api_value as _redact_api_value


class TelemetryRedactionTest(unittest.TestCase):
    def test_redacts_sensitive_camel_case_fields_recursively(self):
        source = {
            "batteryPercentage": 73,
            "odometer": 1520,
            "currentPosition": {"lat": 55.7, "lon": 37.6},
            "routePoints": [{"latitude": 55.7, "longitude": 37.6}],
            "vehicleLocation": "private",
            "startAddress": "private",
            "accessToken": "private",
            "tripId": 84,
            "nested": [{"gpsPoints": ["private"]}],
        }

        result = _redact_api_value(source)

        self.assertEqual(result["batteryPercentage"], 73)
        self.assertEqual(result["odometer"], 1520)
        self.assertEqual(result["currentPosition"], "[REDACTED]")
        self.assertEqual(result["routePoints"], "[REDACTED]")
        self.assertEqual(result["vehicleLocation"], "[REDACTED]")
        self.assertEqual(result["startAddress"], "[REDACTED]")
        self.assertEqual(result["accessToken"], "[REDACTED]")
        self.assertEqual(result["tripId"], "[REDACTED]")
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


if __name__ == "__main__":
    unittest.main()
