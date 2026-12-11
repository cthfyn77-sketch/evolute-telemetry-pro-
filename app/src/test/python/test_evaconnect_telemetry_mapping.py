import ast
import pathlib
import unittest
from types import SimpleNamespace

from evaconnect_telemetry_mapping import extract_telemetry_fields


class EvaAssistTelemetryMappingTest(unittest.TestCase):
    def test_reads_normal_sensor_dictionary(self):
        telemetry = SimpleNamespace(sensors={
            "batteryPercentage": 64,
            "odometer": 38519.0,
            "remainsBatteryMileage": 241,
            "isOnline": True,
        })
        result = extract_telemetry_fields(telemetry)
        self.assertEqual(result["soc"], 64.0)
        self.assertEqual(result["odometer"], 38519.0)
        self.assertEqual(result["stock_range"], 241.0)
        self.assertTrue(result["online"])

    def test_falls_back_to_nested_api_raw_and_aliases(self):
        telemetry = SimpleNamespace(
            sensors={},
            api_raw={"data": {"vehicle": {
                "batteryPercent": "63,5",
                "totalMileage": "38520.5",
                "remainingRange": "239",
                "onlineState": "online",
                "isReady": "true",
                "updatedAt": "2026-12-11T00:36:08Z",
            }}},
            is_online=False,
        )
        result = extract_telemetry_fields(telemetry)
        self.assertEqual(result["soc"], 63.5)
        self.assertEqual(result["odometer"], 38520.5)
        self.assertEqual(result["stock_range"], 239.0)
        self.assertTrue(result["online"])
        self.assertTrue(result["ready"])
        self.assertEqual(result["updated_at"], "2026-12-11T00:36:08Z")

    def test_falls_back_to_sdk_attributes(self):
        telemetry = SimpleNamespace(
            sensors={},
            battery_percentage=62,
            total_odometer=38521,
            remains_battery_mileage=230,
            is_online=True,
        )
        result = extract_telemetry_fields(telemetry)
        self.assertEqual(result["soc"], 62.0)
        self.assertEqual(result["odometer"], 38521.0)
        self.assertEqual(result["stock_range"], 230.0)
        self.assertTrue(result["online"])

    def test_missing_required_fields_is_explicit(self):
        with self.assertRaisesRegex(ValueError, "missing SOC or odometer"):
            extract_telemetry_fields(SimpleNamespace(sensors={"isOnline": True}))


    def test_android_bridge_python_syntax(self):
        bridge = pathlib.Path("app/src/main/python/evaconnect_android.py")
        ast.parse(bridge.read_text(encoding="utf-8"), filename=str(bridge))


if __name__ == "__main__":
    unittest.main()
