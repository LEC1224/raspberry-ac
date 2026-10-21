"""Pure day-ahead price planning, without network access or IR transmission.

The input is a complete local calendar day represented by contiguous UTC
quarter-hours. Comfort settings use elapsed hours; optimization uses quarter
slots so individual prices and 15-minute boundaries remain intact on DST days.
``enabled`` controls execution elsewhere; disabled automation can still preview
the plan that these settings would produce.
"""

import math

INTERVAL_SECONDS = 900
SLOTS_PER_HOUR = 4


DEFAULT_CONFIG = {
    "enabled": False,
    "zone": "SE3",
    "normal_hours": 4,
    "normal_consecutive_hours": 4,
    "split_peak_enabled": True,
    "split_peak_hours": 8,
    "min_recovery_hours": 2,
    "expensive_day_enabled": True,
    "expensive_day_multiplier": 1.5,
    "expensive_hours": 12,
    "expensive_consecutive_hours": 6,
    "minimum_price": 0.0,
}


def _number(value, name):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError("%s must be a finite number" % name)
    try:
        finite = math.isfinite(value)
    except OverflowError:
        finite = False
    if not finite:
        raise ValueError("%s must be a finite number" % name)
    return value


def _config(supplied):
    if not isinstance(supplied, dict):
        raise ValueError("config must be an object")
    unknown = set(supplied).difference(DEFAULT_CONFIG)
    if unknown:
        raise ValueError("Unknown setting: %s" % sorted(unknown)[0])
    config = dict(DEFAULT_CONFIG)
    config.update(supplied)
    for key in ("enabled", "split_peak_enabled", "expensive_day_enabled"):
        if not isinstance(config[key], bool):
            raise ValueError("%s must be true or false" % key)
    if config["zone"] not in (None, "SE1", "SE2", "SE3", "SE4"):
        raise ValueError("zone must be SE1, SE2, SE3 or SE4")
    for key in ("normal_hours", "normal_consecutive_hours", "split_peak_hours",
                "min_recovery_hours", "expensive_hours", "expensive_consecutive_hours"):
        value = _number(config[key], key)
        if not 0 <= value <= 25 or value * SLOTS_PER_HOUR != int(value * SLOTS_PER_HOUR):
            raise ValueError("%s must be from 0 to 25 hours in quarter-hour steps" % key)
    _number(config["minimum_price"], "minimum_price")
    if _number(config["expensive_day_multiplier"], "expensive_day_multiplier") < 1:
        raise ValueError("expensive_day_multiplier must be at least 1")
    return config


def _intervals(supplied):
    """Validate quarters, with explicit expansion of legacy hourly callers.

    Production cache migration must discard formerly averaged hourly prices;
    this compatibility path cannot reconstruct their missing quarter prices.
    """
    if not isinstance(supplied, list) or len(supplied) not in (23, 24, 25, 92, 96, 100):
        raise ValueError("A complete price day must contain 92, 96 or 100 quarter-hours")
    duration = 3600 if len(supplied) in (23, 24, 25) else INTERVAL_SECONDS
    result = []
    for index, row in enumerate(supplied):
        if not isinstance(row, dict):
            raise ValueError("Each price interval must be an object")
        try:
            start = _number(row["start"], "start")
            end = _number(row["end"], "end")
            price = _number(row["price"], "price")
        except KeyError as error:
            raise ValueError("Each price interval requires start, end and price") from error
        if end - start != duration or start % INTERVAL_SECONDS:
            raise ValueError("Price slots must cover aligned elapsed quarter-hours")
        if index and start != result[-1]["end"]:
            raise ValueError("Price intervals must be ordered and contiguous")
        source_duration = row.get("source_interval_seconds", duration)
        if source_duration not in (INTERVAL_SECONDS, 3600) or isinstance(source_duration, bool):
            raise ValueError("Source price intervals must be quarter-hour or one-hour")
        for offset in range(0, duration, INTERVAL_SECONDS):
            result.append({"start": start + offset, "end": start + offset + INTERVAL_SECONDS,
                           "price": float(price), "source_interval_seconds": source_duration})
    return result


def _blocks(indices):
    """Return half-open ranges of consecutive selected quarter indices."""
    blocks = []
    for index in sorted(indices):
        if blocks and blocks[-1][1] == index:
            blocks[-1] = (blocks[-1][0], index + 1)
        else:
            blocks.append((index, index + 1))
    return blocks


def _split_selection(hours, config):
    cap = int(config["split_peak_hours"] * SLOTS_PER_HOUR)
    if not config["split_peak_enabled"] or cap <= config["normal_hours"] * SLOTS_PER_HOUR:
        return None
    eligible = [index for index, hour in enumerate(hours)
                if hour["price"] > config["minimum_price"]]
    if len(eligible) < cap:
        return None
    ranked = sorted(eligible, key=lambda index: (-hours[index]["price"], index))
    # Ties at the cutoff do not establish a distinct second peak. Otherwise a
    # single four-hour peak could expand by arbitrarily selecting four equally
    # cheap early hours merely because the tie-breaker chose those indices.
    if len(ranked) > cap and hours[ranked[cap - 1]]["price"] <= hours[ranked[cap]]["price"]:
        return None
    selected = sorted(ranked[:cap])
    blocks = _blocks(selected)
    if len(blocks) != 2:
        return None
    if any(end - start > config["normal_consecutive_hours"] * SLOTS_PER_HOUR for start, end in blocks):
        return None
    if blocks[1][0] - blocks[0][1] < config["min_recovery_hours"] * SLOTS_PER_HOUR:
        return None
    return selected


def _prefer(candidate, current):
    """Prefer higher avoided price, fewer starts, then earlier intervals."""
    if current is None:
        return True
    if candidate[0] != current[0]:
        return candidate[0] > current[0]
    if candidate[1] != current[1]:
        return candidate[1] < current[1]
    return candidate[2] < current[2]


def _select(hours, cap, consecutive, recovery, minimum_price):
    """Select quarter slots using bounded contiguous-block dynamic programming.

    Each prefix/selected-count state stores its best feasible complete runs.
    Considering each final run costs O(day slots * daily cap * run cap), without
    multiplying the state count by recovery length. Maximize eligible OFF
    duration first, price second, then fewer starts and earlier intervals.
    """
    if cap == 0 or consecutive == 0:
        return []
    cap = min(len(hours), cap)
    consecutive = min(len(hours), consecutive, cap)
    # An ON quarter separates runs even when the configured recovery is zero;
    # adjacent runs would instead be one run subject to the consecutive cap.
    gap = max(1, recovery)
    empty = (0.0, 0, ())
    prefixes = [{0: empty}]
    for index, hour in enumerate(hours):
        following = dict(prefixes[-1])  # End this prefix with the current slot ON.
        run_price = 0.0
        for length in range(1, min(consecutive, index + 1) + 1):
            start = index + 1 - length
            if hours[start]["price"] <= minimum_price:
                break
            run_price += hours[start]["price"]
            if not math.isfinite(run_price):
                raise ValueError("Selected interval prices exceed numeric limits")
            previous = prefixes[max(0, start - gap)]
            indices = tuple(range(start, index + 1))
            for used, value in previous.items():
                total = used + length
                if total > cap:
                    continue
                candidate = (value[0] + run_price, value[1] + 1, value[2] + indices)
                if not math.isfinite(candidate[0]):
                    raise ValueError("Selected interval prices exceed numeric limits")
                if _prefer(candidate, following.get(total)):
                    following[total] = candidate
        prefixes.append(following)
    final = prefixes[-1]
    return list(final[max(final)][2])


def plan_day(hours, config, weekly_average=None):
    """Return a JSON-serializable OFF plan from quarter-hour spot prices.

    ``weekly_average`` must represent all seven preceding complete local days;
    callers must pass ``None`` when that history is incomplete. A non-positive
    weekly average never activates the unusually expensive-day policy.
    """
    config = _config(config)
    hours = _intervals(hours)
    if weekly_average is not None:
        weekly_average = float(_number(weekly_average, "weekly_average"))
    average = math.fsum(hour["price"] / len(hours) for hour in hours)
    expensive = (config["normal_hours"] > 0 and config["expensive_day_enabled"] and weekly_average is not None
                 and weekly_average > 0
                 and average >= weekly_average * config["expensive_day_multiplier"])
    if config["normal_hours"] == 0:
        policy = "normal"
        selected = []
        explanation = "Daily OFF hours are set to zero; no automatic shutoffs are planned."
    elif expensive:
        policy = "expensive"
        selected = _select(hours, int(config["expensive_hours"] * SLOTS_PER_HOUR),
                           int(config["expensive_consecutive_hours"] * SLOTS_PER_HOUR),
                           int(config["min_recovery_hours"] * SLOTS_PER_HOUR), config["minimum_price"])
        explanation = ("The daily average is at least %.2f times the preceding week's average; "
                       "the expensive-day limits apply." % config["expensive_day_multiplier"])
    else:
        selected = _split_selection(hours, config)
        if selected is not None:
            policy = "split_peak"
            explanation = ("The most expensive eligible quarters total %g hours in two peaks with at least "
                           "%g recovery hours between them." %
                           (config["split_peak_hours"], config["min_recovery_hours"]))
        else:
            policy = "normal"
            selected = _select(hours, int(config["normal_hours"] * SLOTS_PER_HOUR),
                               int(config["normal_consecutive_hours"] * SLOTS_PER_HOUR),
                               int(config["min_recovery_hours"] * SLOTS_PER_HOUR), config["minimum_price"])
            explanation = "The normal daily, consecutive and recovery limits apply."
            if config["expensive_day_enabled"] and weekly_average is None:
                explanation += " A complete preceding week is not yet available."
            elif config["expensive_day_enabled"] and weekly_average <= 0:
                explanation += " A non-positive weekly average cannot trigger the expensive-day policy."
    windows = []
    for start, end in _blocks(selected):
        windows.append({"start": hours[start]["start"], "end": hours[end - 1]["end"],
                        "hours": (end - start) / SLOTS_PER_HOUR,
                        "average_price": math.fsum(hour["price"] / (end - start) for hour in hours[start:end])})
    selected = set(selected)
    for index, hour in enumerate(hours):
        hour["off"] = index in selected
    return {"policy": policy, "off_hours": len(selected) / SLOTS_PER_HOUR, "average_price": average,
            "weekly_average": weekly_average, "expensive_day": bool(expensive),
            "windows": windows, "interval_seconds": INTERVAL_SECONDS,
            "intervals": hours, "hours": hours, "explanation": explanation}
