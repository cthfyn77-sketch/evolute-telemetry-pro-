import json
import sys
import types
import unittest
from pathlib import Path
from types import SimpleNamespace

# The host-side Python CI intentionally does not install httpx. Stub only the
# transport client so the Android bridge can be tested without network access.
PYTHON_ROOT = Path(__file__).resolve().parents[2] / "main" / "python"
package = types.ModuleType("evaconnect")
package.__path__ = [str(PYTHON_ROOT / "evaconnect")]
sys.modules.setdefault("evaconnect", package)
client_module = types.ModuleType("evaconnect.client")
client_module.EvoluteClient = object
sys.modules["evaconnect.client"] = client_module

import evaconnect_android as bridge


class FakeClient:
    def __init__(self, token_store):
        self.tokens = token_store
        self.closed = False
        self.last_trip_args = None

    def close(self):
        self.closed = True

    def request_otp(self, phone, phone_country):
        self.requested_otp = (phone, phone_country)

    def sign_in(self, phone, code):
        from evaconnect.models import AuthTokens
        tokens = AuthTokens(
            access_token="access-test",
            refresh_token="refresh-test",
            user_id="user-test",
            user_token="user-token-test",
            widget_id="widget-test",
        )
        self.tokens.apply_tokens(tokens)
        return tokens

    def default_car_id(self):
        return "0123456789abcdef01234567"

    def get_telemetry(self, car_id=None):
        return SimpleNamespace(api_raw={
            "batteryPercentage": "82",
            "odometer": "1492.4",
            "remainsMileage": 328,
            "isOnline": True,
            "isCarStateReady": False,
            "positionAt": 1796392475629,
            "imei": "123456789012345",
            "sensors": {
                "batteryVoltage": "13.8",
                "batteryTemperature": "21",
                "currentPosition": {"lat": 55.7, "lon": 37.6},
            },
        })

    def list_trips(self, car_id, **kwargs):
        self.last_trip_args = (car_id, kwargs)
        return SimpleNamespace(
            total=1, offset=0, limit=20,
            rows=[SimpleNamespace(
                travel_id=41,
                segment_start_time=1796392475,
                segment_end_time=1796393675,
                start_date=1796392475000,
                end_date=1796393675000,
                battery={"first": 82, "last": 79},
                odometer={"first": 1488, "last": 1491},
                start_addr="private",
            )],
        )

    def get_trip(self, car_id, travel_id, start_time):
        self.last_trip_args = (car_id, travel_id, start_time)
        return SimpleNamespace(
            distance=3,
            battery_consumption=-3,
            points_total=18,
            battery={"first": 82, "last": 79},
            odometer={"first": 1488, "last": 1491},
            start_addr="private",
            points=[{"time": 1796392475000, "lat": 55.7, "lon": 37.6}],
        )


class EvaAssistAndroidBridgeTest(unittest.TestCase):
    def setUp(self):
        self.original_client = bridge.EvoluteClient
        bridge.EvoluteClient = FakeClient

    def tearDown(self):
        bridge.EvoluteClient = self.original_client

    def test_sms_request_returns_success_without_exposing_credentials(self):
        result = json.loads(bridge.request_otp("+79990000000", "RU"))
        self.assertTrue(result["ok"])
        self.assertNotIn("access_token", result)
        self.assertNotIn("refresh_token", result)

    def test_sign_in_returns_tokens_for_keystore_persistence(self):
        result = json.loads(bridge.sign_in("+79990000000", "1234"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["access_token"], "access-test")
        self.assertEqual(result["refresh_token"], "refresh-test")
        self.assertEqual(result["user_id"], "user-test")

    def test_telemetry_maps_vehicle_values_and_redacts_identifiers_and_location(self):
        result = json.loads(bridge.fetch_telemetry("old-access", "old-refresh"))
        self.assertTrue(result["ok"])
        self.assertEqual(result["soc"], 82)
        self.assertEqual(result["odometer"], 1492.4)
        self.assertEqual(result["stock_range"], 328)
        self.assertTrue(result["online"])
        self.assertFalse(result["ready"])
        self.assertEqual(result["updated_at"], 1796392475629)
        safe = json.loads(result["sensors_json"])
        self.assertEqual(safe["batteryPercentage"], "82")
        self.assertEqual(safe["imei"], "[REDACTED]")
        self.assertEqual(safe["sensors"]["currentPosition"], "[REDACTED]")
        self.assertNotIn("123456789012345", result["sensors_json"])
        self.assertNotIn("55.7", result["sensors_json"])

    def test_trip_page_returns_transient_detail_reference_and_safe_fields_only(self):
        result = json.loads(bridge.fetch_server_trips("access", "refresh", 20, 0))
        self.assertTrue(result["ok"])
        self.assertEqual(result["rows"][0]["detail_ref"], 41)
        self.assertEqual(result["rows"][0]["segment_start_time"], 1796392475)
        self.assertEqual(result["rows"][0]["battery"], {"first": 82, "last": 79})
        self.assertNotIn("start_addr", result["rows"][0])
        self.assertNotIn("travel_id", result["rows"][0])

    def test_trip_details_omit_addresses_and_gps_points(self):
        result = json.loads(
            bridge.fetch_server_trip_details("access", "refresh", 41, 1796392475)
        )
        self.assertTrue(result["ok"])
        self.assertEqual(result["trip"]["server_distance_raw"], 3)
        self.assertEqual(result["trip"]["server_battery_consumption_raw"], -3)
        self.assertEqual(result["trip"]["points_total"], 18)
        self.assertNotIn("start_addr", result["trip"])
        self.assertNotIn("points", result["trip"])

    def test_api_errors_are_returned_as_redacted_json(self):
        class FailingClient(FakeClient):
            def default_car_id(self):
                raise RuntimeError(
                    "GET /car-service/travels/search/0123456789abcdef01234567 failed"
                )
        bridge.EvoluteClient = FailingClient
        result = json.loads(bridge.fetch_server_trips("access", "refresh"))
        self.assertFalse(result["ok"])
        self.assertNotIn("0123456789abcdef01234567", result["error"])
        self.assertIn("{redacted}", result["error"])


if __name__ == "__main__":
    unittest.main()

    def test_android_token_store_is_memory_only(self):
        store = bridge._token_store("access-secret", "refresh-secret")
        self.assertIsNone(store.path)
        self.assertEqual(store.access_token, "access-secret")
        self.assertEqual(store.refresh_token, "refresh-secret")

    def test_rotated_tokens_are_returned_even_if_followup_request_fails(self):
        class RefreshThenFailClient(FakeClient):
            def default_car_id(self):
                self.tokens.access_token = "rotated-access"
                self.tokens.refresh_token = "rotated-refresh"
                raise RuntimeError("telemetry temporarily unavailable")

        bridge.EvoluteClient = RefreshThenFailClient
        result = json.loads(bridge.fetch_telemetry("old-access", "old-refresh"))
        self.assertFalse(result["ok"])
        self.assertEqual(result["access_token"], "rotated-access")
        self.assertEqual(result["refresh_token"], "rotated-refresh")
        self.assertIn("telemetry temporarily unavailable", result["error"])
