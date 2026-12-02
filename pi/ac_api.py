#!/usr/bin/env python3
"""Paired, local-network HTTP bridge to the existing IR controller.

Discovery, pairing and state reads never send IR. Price automation starts
disabled; an enabled worker owns scheduled sends and durable OFF restoration.
Control requests use the CLI's validation, file lock and atomic state updates.
"""
import argparse
from collections import OrderedDict
from contextlib import contextmanager
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import ipaddress
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import uuid

import controller
from dht22_recovery import RecoveringDht22Reader
import energy_manager


PORT = 8765
STATE_KEYS = ("power", "mode", "temp", "fan", "boost", "swing", "source",
              "updated_at", "last_seen_at")
MODES = ("auto", "heat", "cool", "dry", "fan")
FANS = ("auto", "1", "2", "3", "4", "5", "quiet")


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def digest(value):
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def local_address(value):
    try:
        address = ipaddress.ip_address(value)
    except ValueError:
        return False
    if address.version != 4:
        return False
    return address.is_loopback or any(address in network for network in (
        ipaddress.ip_network("10.0.0.0/8"), ipaddress.ip_network("172.16.0.0/12"),
        ipaddress.ip_network("192.168.0.0/16")))


class AuthStore:
    """Secrets stay outside the project, with cross-process and thread locks."""
    def __init__(self, directory):
        self.directory = Path(directory) / "network"
        self.directory.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.path = self.directory / "auth.json"
        self.lock = threading.RLock()
        with self.locked() as data:
            if not self.path.exists():
                self.save(data)

    @contextmanager
    def locked(self):
        with self.lock, (self.directory / "auth.lock").open("a+") as lock:
            if controller.fcntl:
                controller.fcntl.flock(lock, controller.fcntl.LOCK_EX)
            try:
                data = json.loads(self.path.read_text()) if self.path.exists() else {
                    "instance_id": str(uuid.uuid4()), "tokens": {}, "pairing": None}
                yield data
            finally:
                if controller.fcntl:
                    controller.fcntl.flock(lock, controller.fcntl.LOCK_UN)

    def save(self, data):
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8",
                                         dir=str(self.directory), delete=False) as out:
            temporary = Path(out.name)
            json.dump(data, out)
            out.write("\n")
            out.flush()
            os.fsync(out.fileno())
        try:
            os.chmod(temporary, 0o600)
            os.replace(str(temporary), str(self.path))
        finally:
            if temporary.exists():
                temporary.unlink()

    def enable_pairing(self, seconds=900):
        code = "".join(secrets.choice("23456789ABCDEFGHJKLMNPQRSTUVWXYZ") for _ in range(8))
        with self.locked() as data:
            data["pairing"] = {"hash": digest(code), "expires_at": time.time() + seconds,
                               "attempts": 0}
            self.save(data)
        return code

    def info(self):
        with self.locked() as data:
            pairing = data.get("pairing")
            return {"product": "raspberry-ac", "api_version": 1,
                    "instance_id": data["instance_id"], "name": "Raspberry AC",
                    "pairing_available": bool(pairing and pairing["expires_at"] > time.time()
                                              and pairing["attempts"] < 10)}

    def pair(self, body):
        if not isinstance(body, dict) or set(body) != {"code", "name"}:
            raise ApiError(400, "Supply a pairing code and device name")
        code, name = body["code"], body["name"]
        if not isinstance(code, str) or not isinstance(name, str) or not 1 <= len(name) <= 80:
            raise ApiError(400, "Invalid pairing request")
        with self.locked() as data:
            pairing = data.get("pairing")
            if not pairing or pairing["expires_at"] <= time.time() or pairing["attempts"] >= 10:
                raise ApiError(403, "Open a new pairing window on the Pi")
            pairing["attempts"] += 1
            self.save(data)
            if not hmac.compare_digest(digest(code.strip().upper()), pairing["hash"]):
                raise ApiError(403, "Pairing code did not match")
            token = secrets.token_urlsafe(32)
            device_id = str(uuid.uuid4())
            data["tokens"][device_id] = {"hash": digest(token), "name": name,
                                         "created_at": time.time()}
            data["pairing"] = None  # Each window admits one phone.
            self.save(data)
            return {"token": token, "device_id": device_id, "instance_id": data["instance_id"]}

    def authorized(self, authorization):
        if not authorization.startswith("Bearer ") or len(authorization) > 128:
            return False
        token_hash = digest(authorization[7:])
        with self.locked() as data:
            return any(hmac.compare_digest(token_hash, item["hash"])
                       for item in data["tokens"].values())


def command_arguments(body):
    """Only expose typed controls, never shell text, files or device selection."""
    if not isinstance(body, dict) or set(body) - {"command", "value", "settings", "request_id", "dry_run"}:
        raise ApiError(400, "Invalid command fields")
    request_id = body.get("request_id")
    try:
        if not isinstance(request_id, str) or str(uuid.UUID(request_id)) != request_id:
            raise ValueError()
    except ValueError:
        raise ApiError(400, "Supply a UUID request_id")
    if "dry_run" in body and type(body["dry_run"]) is not bool:
        raise ApiError(400, "dry_run must be boolean")
    command = body.get("command")
    if not isinstance(command, str):
        raise ApiError(400, "Invalid command")
    arguments = [command]
    if command in ("on", "off", "fix"):
        if "value" in body or "settings" in body:
            raise ApiError(400, "This command takes no value")
    elif command in ("mode", "fan", "temperature", "swing", "eco", "hi-power"):
        if "settings" in body:
            raise ApiError(400, "This command takes one value")
        value = body.get("value")
        choices = {"mode": MODES, "fan": FANS, "swing": ("on", "off", "toggle"),
                   "eco": ("on", "off"), "hi-power": ("on", "off")}
        if command == "temperature":
            if type(value) is not int or not 17 <= value <= 30:
                raise ApiError(400, "Temperature must be an integer from 17 to 30")
        elif not isinstance(value, str) or value not in choices[command]:
            raise ApiError(400, "Invalid value for " + command)
        arguments.append(str(value))
    elif command == "set":
        settings = body.get("settings")
        if "value" in body or not isinstance(settings, dict) or not settings:
            raise ApiError(400, "Supply settings")
        choices = {"mode": MODES, "fan": FANS, "eco": ("on", "off"),
                   "hi_power": ("on", "off"), "swing": ("on", "off", "step", "toggle")}
        for key, value in settings.items():
            if key == "temp":
                if type(value) is not int or not 17 <= value <= 30:
                    raise ApiError(400, "Temperature must be an integer from 17 to 30")
            elif key not in choices or not isinstance(value, str) or value not in choices[key]:
                raise ApiError(400, "Invalid setting: " + str(key))
            arguments.extend(["--" + key.replace("_", "-"), str(value)])
    else:
        raise ApiError(400, "Unknown control command")
    if body.get("dry_run", False):
        arguments.append("--dry-run")
    return arguments


class Application:
    def __init__(self, directory=None):
        self.store = controller.StateStore(directory)
        self.auth = AuthStore(self.store.directory)
        self.command_lock = threading.Lock()
        self.results = OrderedDict()
        self.apk_path = Path(__file__).with_name("raspberry-ac.apk")
        self.energy = energy_manager.EnergyManager(self.store)
        room_sensor = getattr(self.energy, "sensor", None)
        if room_sensor is not None:
            room_sensor.reader = RecoveringDht22Reader(room_sensor.reader, room_sensor.stop_event)

    def state(self):
        with self.store.locked() as state:
            return {key: state.get(key) for key in STATE_KEYS}

    def run_command(self, arguments):
        env = dict(os.environ, RASPBERRY_AC_STATE_DIR=str(self.store.directory))
        try:
            result = subprocess.run([sys.executable, str(Path(__file__).with_name("ac_ir.py"))]
                                    + arguments, capture_output=True, text=True, env=env,
                                    timeout=12)
        except subprocess.TimeoutExpired:
            raise ApiError(504, "Command timed out; check settings before sending again")
        except OSError:
            raise ApiError(503, "Controller could not start")
        if result.returncode:
            message = result.stderr.strip().removeprefix("Error: ") if sys.version_info >= (3, 9) \
                else result.stderr.strip().replace("Error: ", "", 1)
            raise ApiError(422, message[:400] or "IR transmission failed")
        return {"sent": "--dry-run" not in arguments, "state": self.state(),
                "message": "Command sent" if "--dry-run" not in arguments else "Preview only",
                **({"preview": result.stdout} if "--dry-run" in arguments else {})}

    def command(self, body, principal):
        arguments = command_arguments(body)
        key = (digest(principal), body["request_id"])
        signature = json.dumps(body, sort_keys=True)
        # Serializing the result cache and send prevents repeated swing/FIX requests.
        with self.command_lock:
            now = time.monotonic()
            while self.results and (len(self.results) >= 256 or
                                    next(iter(self.results.values()))[0] < now - 600):
                self.results.popitem(last=False)
            if key in self.results:
                _, old_signature, status, result = self.results[key]
                if signature != old_signature:
                    raise ApiError(409, "request_id was already used for another command")
                if status != 200:
                    raise ApiError(status, result)
                return result
            try:
                result = self.run_command(arguments)
            except ApiError as exc:
                self.results[key] = (now, signature, exc.status, str(exc))
                raise
            if "--dry-run" not in arguments:
                self.energy.pause(24, reason="Manual app control paused automation for 24 hours")
            result["energy"] = self.energy.snapshot()
            self.results[key] = (now, signature, 200, result)
            return result


class Handler(BaseHTTPRequestHandler):
    server_version = "RaspberryAC/1"
    protocol_version = "HTTP/1.1"

    def setup(self):
        super().setup()
        self.connection.settimeout(5)

    def log_message(self, format, *args):
        pass  # Never put credentials or pairing requests in journal logs.

    def check_request(self, allow_browser=False):
        if not local_address(self.client_address[0]):
            raise ApiError(403, "Local network access only")
        host = self.headers.get("Host", "").split(":", 1)[0].lower()
        if not local_address(host) and host not in ("localhost", "raspberry-ac.lan", "raspberry-ac.local"):
            raise ApiError(403, "Invalid local host")
        if not allow_browser and ("Origin" in self.headers or "Sec-Fetch-Site" in self.headers):
            raise ApiError(403, "Use the paired controller app")
        if "Transfer-Encoding" in self.headers:
            raise ApiError(400, "Chunked requests are not supported")

    def body(self):
        if self.headers.get("Content-Type", "").split(";", 1)[0].strip() != "application/json":
            raise ApiError(415, "Use application/json")
        try:
            size = int(self.headers.get("Content-Length", "-1"))
            if not 0 < size <= 4096:
                raise ValueError()
            raw = self.rfile.read(size)
            if len(raw) != size:
                raise ValueError()
            return json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeError):
            raise ApiError(400, "Invalid or oversized JSON request")

    def respond(self, status, value):
        data = json.dumps(value, ensure_ascii=True).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        if status >= 400:
            # A rejected POST can still have an unread body. Never treat its bytes
            # as a subsequent request on the HTTP/1.1 connection.
            self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def dispatch(self, method):
        try:
            download = method == "GET" and self.path == "/app.apk"
            self.check_request(allow_browser=download)
            app = self.server.app
            if download:
                if not app.apk_path.is_file():
                    raise ApiError(404, "Android app has not been installed on the Pi")
                with app.apk_path.open("rb") as apk:
                    self.send_response(200)
                    self.send_header("Content-Type", "application/vnd.android.package-archive")
                    self.send_header("Content-Disposition", 'attachment; filename="raspberry-ac.apk"')
                    self.send_header("Content-Length", str(os.fstat(apk.fileno()).st_size))
                    self.send_header("Cache-Control", "no-store")
                    self.end_headers()
                    shutil.copyfileobj(apk, self.wfile)
                return
            elif method == "GET" and self.path == "/v1/info":
                result = app.auth.info()
            elif method == "POST" and self.path == "/v1/pair":
                result = app.auth.pair(self.body())
            else:
                authorization = self.headers.get("Authorization", "")
                if not app.auth.authorized(authorization):
                    raise ApiError(401, "Pair this phone with the Pi")
                if method == "GET" and self.path == "/v1/state":
                    result = {"state": app.state(), "energy": app.energy.snapshot()}
                elif method == "GET" and self.path == "/v1/energy":
                    result = app.energy.snapshot()
                elif method == "POST" and self.path in ("/v1/energy/config", "/v1/energy/pause"):
                    body = self.body()
                    try:
                        with app.command_lock:
                            if self.path.endswith("/config"):
                                result = app.energy.configure(body)
                            elif isinstance(body, dict) and set(body) == {"hours"}:
                                result = app.energy.pause(body["hours"])
                            else:
                                raise ValueError("Supply only pause hours")
                    except ValueError as exc:
                        raise ApiError(400, str(exc))
                elif method == "POST" and self.path == "/v1/commands":
                    result = app.command(self.body(), authorization)
                else:
                    raise ApiError(404, "Unknown endpoint")
            self.respond(200, result)
        except ApiError as exc:
            self.respond(exc.status, {"error": str(exc)})
        except (BrokenPipeError, ConnectionResetError, TimeoutError):
            pass
        except Exception:
            # Avoid exposing filesystem paths or internal exception details.
            self.respond(500, {"error": "Controller service error"})

    def do_GET(self):
        self.dispatch("GET")

    def do_POST(self):
        self.dispatch("POST")


def make_server(app, host="0.0.0.0", port=PORT):
    server = ThreadingHTTPServer((host, port), Handler)
    server.daemon_threads = True
    server.app = app
    return server


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--state-dir", type=Path)
    commands = parser.add_subparsers(dest="command", required=True)
    serve = commands.add_parser("serve")
    serve.add_argument("--host", default="0.0.0.0")
    serve.add_argument("--port", type=int, default=PORT)
    pair = commands.add_parser("pair", help="Open a one-phone pairing window")
    pair.add_argument("--seconds", type=int, default=900, metavar="SECONDS",
                      help="Pairing window length, 60..86400 seconds (default: 900)")
    pair.add_argument("--output", type=Path, required=True,
                      help="Write the private code to this file, never stdout")
    commands.add_parser("revoke", help="Revoke all paired phones")
    args = parser.parse_args()
    if args.command == "pair" and not 60 <= args.seconds <= 86400:
        parser.error("--seconds must be between 60 and 86400")
    app = Application(args.state_dir)
    if args.command == "pair":
        code = app.auth.enable_pairing(args.seconds)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        fd = os.open(str(args.output), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w") as out:
            out.write("Raspberry AC pairing code: " + code + "\n")
            out.write("Valid for %d minutes, for one phone. Open the app on the same Wi-Fi.\n"
                      % (args.seconds // 60))
        print("Pairing window opened; code written to the private file.")
    elif args.command == "revoke":
        with app.auth.locked() as data:
            data.update(tokens={}, pairing=None)
            app.auth.save(data)
        print("Paired phones revoked.")
    else:
        with make_server(app, args.host, args.port) as server:
            app.energy.start(app.command_lock)
            print("Raspberry AC local API listening on port %d" % server.server_port, flush=True)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                pass
            finally:
                app.energy.stop()


if __name__ == "__main__":
    main()
