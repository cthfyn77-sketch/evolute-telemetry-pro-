import json
import unittest

from evaassist_analytics import estimate_range, analyze_dashboard_consumption


class EvaAssistAnalyticsTests(unittest.TestCase):
    def samples(self, count=9):
        return [
            {"odometer_km": 100.0 + i, "soc_percent": 80.0 - i,
             "captured_at_ms": 1000 + i * 15000, "online": True, "charging": False}
            for i in range(count)
        ]

    def test_range_uses_last_eight_real_one_km_intervals(self):
        result = json.loads(estimate_range(72.0, json.dumps(self.samples()), 310.0))
        self.assertEqual(result["source"], "CORE_RANGE_ESTIMATOR_8KM")
        self.assertAlmostEqual(result["range_km"], 72.0)
        self.assertEqual(result["valid_intervals"], 8)
        self.assertAlmostEqual(result["soc_per_100km"], 100.0)

    def test_range_falls_back_to_oem_until_eight_intervals(self):
        result = json.loads(estimate_range(70.0, json.dumps(self.samples(8)), 245.0))
        self.assertEqual(result["source"], "OEM_REMAINS_MILEAGE")
        self.assertEqual(result["range_km"], 245.0)

    def test_range_excludes_offline_and_charging_intervals(self):
        samples = self.samples()
        samples[4]["online"] = False
        samples[6]["charging"] = True
        result = json.loads(estimate_range(70.0, json.dumps(samples), 222.0))
        self.assertEqual(result["source"], "OEM_REMAINS_MILEAGE")
        self.assertEqual(result["valid_intervals"], 4)

    def test_current_trip_does_not_fall_back_to_historical_average(self):
        trips = [
            {"completed": True, "ended_at_ms": 10, "efficiency_distance_km": 10,
             "efficiency_soc_drop_percent": 10, "efficiency_interval_count": 10},
            {"completed": False, "started_at_ms": 20, "efficiency_distance_km": 0,
             "efficiency_soc_drop_percent": 0, "efficiency_interval_count": 0},
        ]
        result = json.loads(analyze_dashboard_consumption(json.dumps(trips), "true"))
        self.assertEqual(result["label"], "Текущий")
        self.assertIsNone(result["value_kwh_per_100km"])

    def test_between_trips_is_distance_weighted_over_valid_history(self):
        trips = [
            {"completed": True, "ended_at_ms": 1, "efficiency_distance_km": 10,
             "efficiency_soc_drop_percent": 10, "efficiency_interval_count": 10},
            {"completed": True, "ended_at_ms": 2, "efficiency_distance_km": 30,
             "efficiency_soc_drop_percent": 15, "efficiency_interval_count": 15},
        ]
        result = json.loads(analyze_dashboard_consumption(json.dumps(trips), "false"))
        self.assertEqual(result["label"], "Средний")
        self.assertAlmostEqual(result["value_kwh_per_100km"], 32.5)
        self.assertEqual(result["measured_trip_count"], 2)


if __name__ == "__main__":
    unittest.main()
