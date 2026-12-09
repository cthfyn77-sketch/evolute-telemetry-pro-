import json
import unittest

from evaassist_analytics import (estimate_range, analyze_dashboard_consumption,
                                  analyze_driving_efficiency, analyze_battery_consumption,
                                  analyze_charging_sessions, analyze_battery_history)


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

    def test_range_rejects_stale_api_timestamps_and_long_gaps(self):
        stale = self.samples()
        for item in stale:
            item["api_updated_at"] = "2026-12-09T10:00:00Z"
        result = json.loads(estimate_range(70.0, json.dumps(stale), 222.0))
        self.assertEqual(result["valid_intervals"], 0)
        self.assertEqual(result["range_km"], 222.0)

        long_gap = self.samples()
        long_gap[4]["captured_at_ms"] += 180_000
        result = json.loads(estimate_range(70.0, json.dumps(long_gap), 222.0))
        self.assertEqual(result["source"], "OEM_REMAINS_MILEAGE")
        self.assertLess(result["valid_intervals"], 8)

    def test_average_uses_only_last_twenty_completed_trips(self):
        trips = [
            {"completed": True, "ended_at_ms": i, "efficiency_distance_km": 1,
             "efficiency_soc_drop_percent": 1, "efficiency_interval_count": 1}
            for i in range(25)
        ]
        result = json.loads(analyze_dashboard_consumption(json.dumps(trips), "false"))
        self.assertEqual(result["measured_trip_count"], 20)
        self.assertAlmostEqual(result["total_distance_km"], 20.0)
        self.assertAlmostEqual(result["total_energy_kwh"], 10.4)
        self.assertAlmostEqual(result["value_kwh_per_100km"], 52.0)

    def test_driving_efficiency_uses_shared_soc_events(self):
        samples = self.samples(5)
        for i, sample in enumerate(samples):
            sample["captured_at_ms"] = 1000 + i * 15000
        result = json.loads(analyze_driving_efficiency(json.dumps(samples)))
        self.assertEqual(result["interval_count"], 4)
        self.assertAlmostEqual(result["distance_km"], 4.0)
        self.assertAlmostEqual(result["soc_consumed_percent"], 4.0)
        self.assertAlmostEqual(result["km_per_soc_percent"], 1.0)

    def test_battery_consumption_returns_shared_chart_series(self):
        samples = self.samples(5)
        for i, sample in enumerate(samples):
            sample["captured_at_ms"] = 1000 + i * 15000
        trip_report = {
            "trips": [{
                "started_at_ms": 1000, "ended_at_ms": 61000,
                "distance_km": 4.0, "completed": True,
            }],
            "odometer_intervals": [
                {"from_at_ms": 1000 + i * 15000, "to_at_ms": 1000 + (i + 1) * 15000,
                 "distance_km": 1.0}
                for i in range(4)
            ],
            "distance_today_km": 4.0,
            "distance_since_last_charge_km": None,
        }
        result = json.loads(analyze_battery_consumption(
            json.dumps(samples), json.dumps(trip_report), 61000, 0
        ))
        self.assertAlmostEqual(result["average_kwh_per_100km"], 52.0)
        self.assertAlmostEqual(result["today_kwh_per_100km"], 52.0)
        self.assertEqual(len(result["history_points"]), 4)
        self.assertEqual(len(result["current_trip_points"]), 5)
        self.assertTrue(result["current_trip_points"][0]["estimated"])
        self.assertFalse(result["current_trip_points"][1]["estimated"])

    def test_charging_sessions_start_on_cable_insert_and_finish_on_unplug(self):
        samples = self.samples(5)
        for i, sample in enumerate(samples):
            sample["captured_at_ms"] = 1000 + i * 15000
        samples[1]["charging"] = True
        samples[2]["charging"] = True
        samples[3]["charging"] = False
        samples[4]["charging"] = True
        result = json.loads(analyze_charging_sessions(json.dumps(samples)))
        self.assertEqual(result["sample_count"], 5)
        self.assertEqual(len(result["sessions"]), 2)
        self.assertEqual(result["sessions"][0]["status"], "CONNECTED")
        self.assertEqual(result["sessions"][1]["status"], "COMPLETED")
        self.assertEqual(result["sessions"][1]["started_at_ms"], 16000)
        self.assertEqual(result["sessions"][1]["ended_at_ms"], 46000)

    def test_battery_history_rejects_an_isolated_sensor_spike(self):
        history = []
        values = [350.0, 500.0, 351.0]
        for i, value in enumerate(values):
            history.append({
                "captured_at": f"2026-12-09T10:0{i}:00+00:00",
                "soc": 80.0 - i, "odometer": 100.0 + i,
                "sensors_json": json.dumps({"batteryVoltage": value}),
            })
        result = json.loads(analyze_battery_history(json.dumps(history)))
        metric = next(item for item in result["metrics"] if item["path"] == "batteryVoltage")
        self.assertEqual(metric["samples"], 2)
        self.assertAlmostEqual(metric["latest"], 351.0)
        self.assertEqual(len(result["alerts"]), 1)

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
