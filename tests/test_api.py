import http.client
import json
from pathlib import Path
import sys
import tempfile
import subprocess
import threading
import time
import unittest
from unittest.mock import patch
import uuid

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import ac_api
import controller


class PairingCliTests(unittest.TestCase):
    def test_pair_help_is_readable_and_invalid_duration_is_rejected_before_state_access(self):
        api = Path(ac_api.__file__)
        help_result = subprocess.run([sys.executable, str(api), "pair", "--help"],
                                     capture_output=True, text=True)
        self.assertEqual(help_result.returncode, 0)
        self.assertIn("60..86400", help_result.stdout)
        self.assertLess(len(help_result.stdout), 2000)
        with tempfile.TemporaryDirectory() as directory:
            state = Path(directory) / "untouched-state"
            for value in ("0", "59", "86401"):
                result = subprocess.run([sys.executable, str(api), "--state-dir", str(state),
                                         "pair", "--seconds", value, "--output", str(Path(directory) / "code")],
                                        capture_output=True, text=True)
                self.assertEqual(result.returncode, 2)
                self.assertIn("--seconds must be between", result.stderr)
                self.assertLess(len(result.stderr), 1000)
                self.assertFalse(state.exists())


class LocalApiTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.app = ac_api.Application(self.directory.name)
        self.app.store.save(controller.initial_state())
        self.code = self.app.auth.enable_pairing()
        self.server = ac_api.make_server(self.app, "127.0.0.1", 0)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.token = None

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.directory.cleanup()

    def request(self, method, path, body=None, headers=None):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        supplied = {"Content-Type": "application/json"}
        if self.token:
            supplied["Authorization"] = "Bearer " + self.token
        supplied.update(headers or {})
        data = json.dumps(body) if body is not None else None
        connection.request(method, path, body=data, headers=supplied)
        response = connection.getresponse()
        result = response.status, json.loads(response.read())
        self.assertEqual(response.getheader("Cache-Control"), "no-store")
        connection.close()
        return result

    def pair(self):
        status, result = self.request("POST", "/v1/pair", {"code": self.code, "name": "Test phone"})
        self.assertEqual(status, 200)
        self.token = result["token"]
        return result

    def test_discovery_and_pairing_do_not_send_and_pairing_is_single_use(self):
        before = self.app.store.path.read_bytes()
        with patch.object(self.app, "run_command") as run:
            status, info = self.request("GET", "/v1/info")
            self.assertEqual(status, 200)
            self.assertTrue(info["pairing_available"])
            paired = self.pair()
            self.assertEqual(paired["instance_id"], info["instance_id"])
            self.assertEqual(self.request("GET", "/v1/state")[0], 200)
            self.assertEqual(self.request("POST", "/v1/pair",
                             {"code": self.code, "name": "Another phone"})[0], 403)
            run.assert_not_called()
        self.assertEqual(before, self.app.store.path.read_bytes())
        self.assertNotIn(self.token, self.app.auth.path.read_text())
        self.assertNotIn(self.code, self.app.auth.path.read_text())

    def test_unpaired_requests_cannot_read_or_control(self):
        with patch.object(self.app, "run_command") as run:
            self.assertEqual(self.request("GET", "/v1/state")[0], 401)
            self.assertEqual(self.request("GET", "/v1/energy")[0], 401)
            self.assertEqual(self.request("POST", "/v1/energy/config", {"enabled": True})[0], 401)
            self.assertEqual(self.request("POST", "/v1/energy/pause", {"hours": 24})[0], 401)
            self.assertEqual(self.request("POST", "/v1/commands", {
                "command": "on", "request_id": str(uuid.uuid4())})[0], 401)
            run.assert_not_called()

    def test_pairing_expiration_and_failed_attempt_limit(self):
        for _ in range(10):
            self.assertEqual(self.request("POST", "/v1/pair",
                             {"code": "WRONG", "name": "Test"})[0], 403)
        self.assertEqual(self.request("POST", "/v1/pair",
                         {"code": self.code, "name": "Test"})[0], 403)
        self.code = self.app.auth.enable_pairing()
        with self.app.auth.locked() as data:
            data["pairing"]["expires_at"] = time.time() - 1
            self.app.auth.save(data)
        self.assertFalse(self.app.auth.info()["pairing_available"])
        self.assertEqual(self.request("POST", "/v1/pair",
                         {"code": self.code, "name": "Test"})[0], 403)

    def test_duplicate_swing_request_sends_only_once(self):
        self.pair()
        body = {"command": "swing", "value": "toggle", "request_id": str(uuid.uuid4())}
        result = {"sent": True, "state": self.app.state()}
        with patch.object(self.app, "run_command", return_value=result) as run:
            self.assertEqual(self.request("POST", "/v1/commands", body), (200, result))
            self.assertEqual(self.request("POST", "/v1/commands", body), (200, result))
            self.assertEqual(run.call_count, 1)
            body["value"] = "on"
            self.assertEqual(self.request("POST", "/v1/commands", body)[0], 409)
            self.assertEqual(run.call_count, 1)

    def test_concurrent_duplicate_fix_requests_send_once(self):
        self.pair()
        body = {"command": "fix", "request_id": str(uuid.uuid4())}
        results = []
        with patch.object(self.app, "run_command", return_value={"sent": True}) as run:
            threads = [threading.Thread(target=lambda: results.append(
                self.app.command(body, self.token))) for _ in range(8)]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join()
            self.assertEqual(run.call_count, 1)
        self.assertEqual([result["sent"] for result in results], [True] * 8)
        self.assertTrue(all(result == results[0] for result in results))
        self.assertGreater(results[0]["energy"]["status"]["paused_until"], time.time())

    def test_failed_request_is_not_retransmitted_by_duplicate(self):
        self.pair()
        before = self.app.store.path.read_bytes()
        body = {"command": "on", "request_id": str(uuid.uuid4())}
        with patch.object(self.app, "run_command", side_effect=ac_api.ApiError(422, "IR failed")) as run:
            self.assertEqual(self.request("POST", "/v1/commands", body)[0], 422)
            self.assertEqual(self.request("POST", "/v1/commands", body)[0], 422)
            self.assertEqual(run.call_count, 1)
        self.assertEqual(before, self.app.store.path.read_bytes())

    def test_real_cli_dry_run_preserves_state_and_packet_rules(self):
        self.pair()
        before = self.app.store.path.read_bytes()
        status, result = self.request("POST", "/v1/commands", {
            "command": "on", "dry_run": True, "request_id": str(uuid.uuid4())})
        self.assertEqual(status, 200)
        self.assertFalse(result["sent"])
        self.assertIsNone(result["energy"]["status"]["paused_until"])
        self.assertIn("F2 0D 03 FC", result["preview"])
        self.assertEqual(before, self.app.store.path.read_bytes())
        status, result = self.request("POST", "/v1/commands", {
            "command": "set", "settings": {"mode": "dry", "fan": "5"},
            "dry_run": True, "request_id": str(uuid.uuid4())})
        self.assertEqual(status, 422)
        self.assertIn("automatic fan", result["error"])
        self.assertEqual(before, self.app.store.path.read_bytes())

    def test_energy_settings_and_pause_are_authenticated_and_do_not_send(self):
        self.pair()
        before = self.app.store.path.read_bytes()
        with patch.object(self.app, "run_command") as run:
            status, preview = self.request("GET", "/v1/energy")
            self.assertEqual(status, 200)
            self.assertFalse(preview["config"]["enabled"])
            self.assertEqual(preview["config"]["zone"], "SE3")
            status, changed = self.request("POST", "/v1/energy/config", {
                "normal_hours": 3, "normal_consecutive_hours": 3})
            self.assertEqual(status, 200)
            self.assertEqual(changed["config"]["normal_hours"], 3)
            self.assertEqual(self.request("POST", "/v1/energy/config", {"enabled": "true"})[0], 400)
            self.assertEqual(self.request("POST", "/v1/energy/config", {"zone": "SE5"})[0], 400)
            self.assertEqual(self.request("POST", "/v1/energy/pause", {"hours": True})[0], 400)
            self.assertEqual(self.request("POST", "/v1/energy/pause", {"hours": 24, "x": 1})[0], 400)
            status, paused = self.request("POST", "/v1/energy/pause", {"hours": 24})
            self.assertEqual(status, 200)
            self.assertGreater(paused["status"]["paused_until"], time.time())
            self.assertIsNone(self.request("POST", "/v1/energy/pause", {"hours": 0})[1]["status"]["paused_until"])
            run.assert_not_called()
        self.assertEqual(before, self.app.store.path.read_bytes())

    def test_quarter_hour_settings_round_trip_without_transmitting(self):
        self.pair()
        before_state = self.app.store.path.read_bytes()
        with patch.object(self.app, "run_command") as run, patch.object(self.app.energy, "sender") as sender:
            patch_value = {"normal_hours": 1.25, "normal_consecutive_hours": 0.75,
                           "min_recovery_hours": 0.25, "split_peak_hours": 2.5,
                           "expensive_hours": 3.75, "expensive_consecutive_hours": 1.5}
            status, changed = self.request("POST", "/v1/energy/config", patch_value)
            self.assertEqual(status, 200)
            self.assertEqual({key: changed["config"][key] for key in patch_value}, patch_value)
            persisted = self.app.energy.path.read_bytes()
            for invalid in ({"normal_hours": 1.1}, {"min_recovery_hours": 0.1},
                            {"normal_consecutive_hours": True}, {"expensive_hours": 3.125}):
                with self.subTest(invalid=invalid):
                    self.assertEqual(self.request("POST", "/v1/energy/config", invalid)[0], 400)
                    self.assertEqual(self.app.energy.path.read_bytes(), persisted)
            status, fetched = self.request("GET", "/v1/energy")
            self.assertEqual(status, 200)
            self.assertEqual({key: fetched["config"][key] for key in patch_value}, patch_value)
            run.assert_not_called()
            sender.assert_not_called()
        self.assertEqual(self.app.store.path.read_bytes(), before_state)

    def test_reject_invalid_and_injected_controls_before_execution(self):
        self.pair()
        invalid = [
            {"command": "temperature", "value": True},
            {"command": "temperature", "value": 31},
            {"command": "temperature", "value": 23.0},
            {"command": "mode", "value": "heat; reboot"},
            {"command": "send", "value": "/etc/passwd"},
            {"command": "on", "device": "/dev/lirc0"},
            {"command": "set", "settings": {"temp": 0}},
            {"command": "set", "settings": {"--device": "x"}},
            {"command": "set", "settings": []},
            {"command": ["on"]},
            {"command": "on", "dry_run": "false"},
            {"command": "on", "value": "off"},
        ]
        with patch.object(self.app, "run_command") as run:
            for body in invalid:
                with self.subTest(body=body):
                    body["request_id"] = str(uuid.uuid4())
                    self.assertEqual(self.request("POST", "/v1/commands", body)[0], 400)
            self.assertEqual(self.request("POST", "/v1/commands", {"command": "on"})[0], 400)
            run.assert_not_called()

    def test_cross_origin_and_dns_rebinding_requests_are_rejected(self):
        self.pair()
        for headers in ({"Origin": "https://example.com"}, {"Host": "attacker.example"},
                        {"Sec-Fetch-Site": "cross-site"}):
            self.assertEqual(self.request("GET", "/v1/state", headers=headers)[0], 403)

    def test_revoked_token_cannot_send(self):
        self.pair()
        with self.app.auth.locked() as data:
            data["tokens"] = {}
            self.app.auth.save(data)
        self.assertEqual(self.request("GET", "/v1/state")[0], 401)

    def test_reject_oversized_request_and_wrong_content_type(self):
        self.pair()
        self.assertEqual(self.request("POST", "/v1/commands", {"x": "x" * 5000})[0], 400)
        self.assertEqual(self.request("POST", "/v1/commands", {"command": "on"},
                         {"Content-Type": "text/plain"})[0], 415)

    def test_instance_identity_and_token_survive_restart(self):
        self.pair()
        restored = ac_api.Application(self.directory.name)
        self.assertEqual(restored.auth.info()["instance_id"], self.app.auth.info()["instance_id"])
        self.assertTrue(restored.auth.authorized("Bearer " + self.token))
        self.assertFalse(restored.auth.authorized("Bearer invalid"))

    def test_phone_browser_can_download_only_the_fixed_apk(self):
        self.app.apk_path = Path(self.directory.name) / "test.apk"
        self.app.apk_path.write_bytes(b"test apk")
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        connection.request("GET", "/app.apk", headers={"Sec-Fetch-Site": "none"})
        response = connection.getresponse()
        self.assertEqual(response.status, 200)
        self.assertEqual(response.getheader("Content-Type"), "application/vnd.android.package-archive")
        self.assertEqual(response.read(), b"test apk")
        connection.close()
        self.assertEqual(self.request("GET", "/v1/state", headers={"Sec-Fetch-Site": "none"})[0], 403)

    def test_http11_frames_stay_complete_through_pairing_and_state_reads(self):
        # Exercise the Android sequence on one reusable connection, including the
        # different-sized info response after the one-phone pairing window closes.
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        def request(method, path, body=None, token=None):
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            connection.request(method, path, json.dumps(body) if body else None, headers)
            response = connection.getresponse()
            raw = response.read()
            self.assertEqual(response.version, 11)
            self.assertEqual(response.status, 200)
            self.assertEqual(len(raw), int(response.getheader("Content-Length")))
            return json.loads(raw)
        try:
            self.assertTrue(request("GET", "/v1/info")["pairing_available"])
            token = request("POST", "/v1/pair", {"code": self.code, "name": "Test"})["token"]
            self.assertFalse(request("GET", "/v1/info")["pairing_available"])
            self.assertEqual(request("GET", "/v1/state", token=token)["state"]["temp"], 23)
        finally:
            connection.close()

    def test_rejected_unread_post_body_closes_the_connection(self):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        connection.request("POST", "/v1/commands", json.dumps({"command": "on"}),
                           {"Content-Type": "application/json"})
        response = connection.getresponse()
        self.assertEqual(response.status, 401)
        self.assertEqual(response.getheader("Connection"), "close")
        response.read()
        connection.close()


class AddressTests(unittest.TestCase):
    def test_only_ipv4_private_lan_and_loopback_are_accepted(self):
        for address in ("127.0.0.1", "192.168.50.23", "10.1.2.3", "172.16.4.8"):
            self.assertTrue(ac_api.local_address(address))
        for address in ("8.8.8.8", "0.0.0.0", "169.254.1.1", "172.32.0.1", "::1", "bad"):
            self.assertFalse(ac_api.local_address(address))


if __name__ == "__main__":
    unittest.main()
