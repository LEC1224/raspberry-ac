"""Toshiba AC packet facts validated against IRremoteESP8266 and WH-TG01NE.

References: github.com/crankyoldgit/IRremoteESP8266/src/ir_Toshiba.{h,cpp}
This module does not access hardware or transmit.
"""
from functools import reduce
from operator import xor

MODES = {"auto": 0, "cool": 1, "dry": 2, "heat": 3, "fan": 4}
FANS = {"auto": 0, "quiet": 1, "1": 2, "2": 3, "3": 4, "4": 5, "5": 6}
SWINGS = {"step": 0, "on": 1, "off": 2, "toggle": 4}
BASE = bytes.fromhex("F2 0D 03 FC 01 80 07 00 86")


def checksum(data):
    return reduce(xor, data, 0)


def validate_packet(data):
    if (len(data) not in (7, 9, 10) or data[:2] != b"\xf2\x0d"
            or data[2] ^ data[3] != 255 or (data[2] & 15) + 6 != len(data)
            or checksum(data) != 0):
        raise ValueError("Invalid Toshiba length, header or checksum")
    if bool(data[4] & 0x20) != (len(data) == 7):
        raise ValueError("Invalid Toshiba short-message flag")
    if bool(data[4] & 0x08) != (len(data) == 10):
        raise ValueError("Invalid Toshiba long-message flag")


def describe_packet(data):
    validate_packet(data)
    result = {"hex": data.hex(" ").upper(), "bits": len(data) * 8,
              "model": data[2] >> 4, "checksum_valid": True}
    if len(data) == 7:
        reverse = {v: k for k, v in SWINGS.items()}
        action = reverse.get(data[5] & 7)
        if action is None:
            raise ValueError("Unrecognised Toshiba swing command")
        result.update(type="swing", swing=action)
        return result
    mode = data[6] & 7
    reverse_modes = {v: k for k, v in MODES.items()}
    reverse_fans = {v: k for k, v in FANS.items()}
    if mode not in (*reverse_modes, 7) or (data[6] >> 5) not in reverse_fans:
        raise ValueError("Unrecognised Toshiba mode or fan speed")
    temperature = 17 + (data[5] >> 4)
    if not 17 <= temperature <= 30:
        raise ValueError("Special Toshiba temperature is outside the normal range")
    extra = data[8] if len(data) == 10 else 0
    if extra not in (0, 1, 3):
        raise ValueError("Unrecognised Toshiba extended feature; keep raw recording")
    result.update(type="state", power=mode != 7,
                  mode=reverse_modes.get(mode), temp=temperature,
                  fan=reverse_fans[data[6] >> 5],
                  boost={0: "normal", 1: "hi-power", 3: "eco"}[extra],
                  filter=bool(data[7] & 0x10), template=data.hex())
    return result


def decode_events(events):
    """Decode all repeated/full/swing frames of one raw button command."""
    starts = [i for i in range(len(events) - 1)
              if events[i][0] == "pulse" and 3300 <= events[i][1] <= 5500
              and events[i + 1][0] == "space" and 3200 <= events[i + 1][1] <= 5500]
    if not starts or starts[0] != 0:
        raise ValueError("No clean Toshiba header at the start of the command")
    results = []
    for number, start in enumerate(starts):
        end = starts[number + 1] if number + 1 < len(starts) else len(events)
        bits = []
        i = start + 2
        while i + 1 < end and events[i + 1][1] < 3000:
            mark, space = events[i], events[i + 1]
            if mark[0] != "pulse" or space[0] != "space" or not 300 <= mark[1] <= 1000:
                raise ValueError("Invalid Toshiba data pulse")
            if 200 <= space[1] <= 900:
                bits.append(0)
            elif 1100 <= space[1] <= 2300:
                bits.append(1)
            else:
                raise ValueError("Invalid Toshiba data space")
            i += 2
        tail = events[i:end]
        if (len(tail) not in (1, 2) or tail[0][0] != "pulse"
                or not 300 <= tail[0][1] <= 1000
                or len(tail) == 2 and (tail[1][0] != "space" or tail[1][1] < 4000)
                or len(bits) not in (56, 72, 80)):
            raise ValueError("Incomplete Toshiba frame or footer")
        data = bytes(sum(bits[n + b] << (7 - b) for b in range(8))
                     for n in range(0, len(bits), 8))
        results.append(describe_packet(data))
    return results


def encode_state(state):
    if state["mode"] not in MODES or state["fan"] not in FANS:
        raise ValueError("Unknown Toshiba mode or fan")
    if not 17 <= state["temp"] <= 30 or not isinstance(state["temp"], int):
        raise ValueError("Temperature must be a whole number from 17 to 30 C")
    boost = state.get("boost", "normal")
    if boost not in ("normal", "eco", "hi-power"):
        raise ValueError("Unknown Toshiba boost setting")
    template = bytes.fromhex(state.get("template", BASE.hex()))
    validate_packet(template)
    if len(template) < 9:
        raise ValueError("State template must be a full Toshiba packet")
    length = 10 if state["power"] and boost != "normal" else 9
    data = bytearray(template[:8])
    data.extend([0] * (length - len(data)))
    model = state.get("model", template[2] >> 4)
    if model not in (0, 1):
        raise ValueError("Unsupported Toshiba remote model")
    data[2] = model << 4 | (length - 6)
    data[3] = data[2] ^ 255
    data[4] = data[4] & ~0x28 | (0x08 if length == 10 else 0)
    data[5] = (state["temp"] - 17) << 4 | (data[5] & 15)
    data[6] = (data[6] & 0x18) | FANS[state["fan"]] << 5 | (MODES[state["mode"]] if state["power"] else 7)
    data[7] = data[7] & ~0x10 | (0x10 if state.get("filter", False) else 0)
    if length == 10:
        data[8] = 3 if boost == "eco" else 1
    data[-1] = checksum(data[:-1])
    return bytes(data)


def encode_swing(action, model=0):
    if action not in SWINGS or model not in (0, 1):
        raise ValueError("Unknown Toshiba swing action or remote model")
    length = model << 4 | 1
    data = bytes([0xF2, 0x0D, length, length ^ 255, 0x21, SWINGS[action]])
    return data + bytes([checksum(data)])


def waveform(packets, repeats=None):
    """Match this handset: one FIX frame, two copies for other controls."""
    if repeats is not None and repeats not in (1, 2, 3):
        raise ValueError("Use one to three complete frame copies")
    events = []
    for data in packets:
        validate_packet(data)
        copies = repeats if repeats is not None else (
            1 if len(data) == 7 and (data[5] & 7) == SWINGS["step"] else 2)
        for _ in range(copies):
            if events:
                events.append(("space", 7400))
            events.extend([("pulse", 4400), ("space", 4300)])
            for byte in data:
                for bit in range(7, -1, -1):
                    events.extend([("pulse", 580), ("space", 1600 if byte & 1 << bit else 490)])
            events.append(("pulse", 580))
    return events


def mode2(events):
    return "".join("%s %d\n" % event for event in events)


class CommandAssembler:
    """Split ir-ctl's continuous mode2 stream at the configured idle timeout."""
    def __init__(self):
        self.lines = []
        self.started_at = None

    def feed(self, line, received_at):
        words = line.split()
        if not words:
            return None
        if words[0] == "timeout":
            if not self.lines:
                return None
            capture = ("".join(self.lines) + line, self.started_at)
            self.lines, self.started_at = [], None
            return capture
        if not self.lines and words[0] != "pulse":
            return None
        if not self.lines:
            self.started_at = received_at
        self.lines.append(line)
        return None
