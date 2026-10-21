"""Validated Swedish day-ahead prices, preserving elapsed quarter-hour slots.

The documented public source provides ENTSO-E prices and its own EUR/SEK
conversion. These are spot prices before VAT, tax, or retailer additions.
"""

import calendar
import datetime as dt
import json
import math
import re
import time
import urllib.request


SOURCE = "Elpriset just nu.se / ENTSO-E"
SOURCE_URL = "https://www.elprisetjustnu.se/elpris-api"
PRICE_URL = "https://www.elprisetjustnu.se/api/v1/prices/{year}/{month}-{day}_{zone}.json"
ZONES = ("SE1", "SE2", "SE3", "SE4")
MAX_RESPONSE_BYTES = 256 * 1024
FETCH_TIMEOUT_SECONDS = 10
INTERVAL_SECONDS = 900
UTC = dt.timezone.utc
_TIMESTAMP = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?[+-]\d{2}:\d{2}$")

try:
    from zoneinfo import ZoneInfo
    STOCKHOLM = ZoneInfo("Europe/Stockholm")
except (ImportError, KeyError):
    # Python 3.8 on the development PC, and Windows without tzdata, both need
    # this dependency-free fallback. Sweden has used these EU rules since 1996.
    STOCKHOLM = None


class PriceDataError(ValueError):
    """The provider response is incomplete or unsuitable for scheduling."""


def _date(value):
    if isinstance(value, dt.datetime):
        raise ValueError("Use a local calendar date, not a datetime")
    if isinstance(value, dt.date):
        result = value
    elif isinstance(value, str):
        try:
            result = dt.date.fromisoformat(value)
        except ValueError:
            raise ValueError("Date must use YYYY-MM-DD") from None
        if result.isoformat() != value:
            raise ValueError("Date must use YYYY-MM-DD")
    else:
        raise ValueError("Date must be a date or YYYY-MM-DD string")
    if STOCKHOLM is None and result.year < 1996:
        raise ValueError("Stockholm timezone fallback supports dates from 1996")
    return result


def _finite_number(value):
    if not isinstance(value, (int, float)) or isinstance(value, bool):
        return False
    try:
        return math.isfinite(value)
    except OverflowError:
        return False


def _offset_seconds(epoch):
    """Modern Stockholm offset; DST transitions are at 01:00 UTC."""
    year = dt.datetime.fromtimestamp(epoch, UTC).year
    if year < 1996:
        raise ValueError("Stockholm timezone fallback supports dates from 1996")
    march_last = dt.date(year, 3, 31)
    october_last = dt.date(year, 10, 31)
    march_sunday = march_last - dt.timedelta(days=(march_last.weekday() + 1) % 7)
    october_sunday = october_last - dt.timedelta(days=(october_last.weekday() + 1) % 7)
    begin = calendar.timegm(march_sunday.timetuple()) + 3600
    end = calendar.timegm(october_sunday.timetuple()) + 3600
    return 7200 if begin <= epoch < end else 3600


def _local_datetime(epoch):
    if not _finite_number(epoch):
        raise ValueError("Time must be a finite UTC epoch number")
    if STOCKHOLM is not None:
        return dt.datetime.fromtimestamp(epoch, STOCKHOLM)
    offset = dt.timezone(dt.timedelta(seconds=_offset_seconds(epoch)))
    return dt.datetime.fromtimestamp(epoch, offset)


def local_date(epoch=None):
    """Return the Stockholm calendar date at a UTC epoch (or now)."""
    return _local_datetime(time.time() if epoch is None else epoch).date()


def local_iso(epoch):
    """Return an offset-bearing Stockholm timestamp, including repeated hours."""
    return _local_datetime(epoch).isoformat(timespec="seconds")


def _midnight_epoch(date_value):
    if STOCKHOLM is not None:
        return int(dt.datetime.combine(date_value, dt.time(), STOCKHOLM).timestamp())
    # At Stockholm midnight the UTC date can still be the previous day. Check
    # the offset at the CET candidate, then apply the actual CET/CEST offset.
    utc_midnight = calendar.timegm(date_value.timetuple())
    return utc_midnight - _offset_seconds(utc_midnight - 3600)


def day_bounds(date_value):
    """Return UTC epochs for local midnight boundaries (23, 24, or 25 hours)."""
    day = _date(date_value)
    following = day + dt.timedelta(days=1)
    return _midnight_epoch(day), _midnight_epoch(following)


def next_day(date_value):
    """Return the following local calendar day as a date."""
    return _date(date_value) + dt.timedelta(days=1)


def _parse_timestamp(value):
    if not isinstance(value, str) or not _TIMESTAMP.fullmatch(value):
        raise PriceDataError("Price timestamps require an explicit ISO 8601 offset")
    try:
        parsed = dt.datetime.fromisoformat(value)
        epoch = parsed.timestamp()
        actual = _local_datetime(epoch)
    except (ValueError, OverflowError, OSError):
        raise PriceDataError("Invalid price timestamp") from None
    if parsed.microsecond or parsed.utcoffset() != actual.utcoffset():
        raise PriceDataError("Price timestamps must use the correct Stockholm offset")
    return int(epoch)


def validate_day(data, date_value):
    """Return a complete 92/96/100-quarter day without averaging prices.

    Historical hourly source intervals expand to four equal-price quarters.
    ``source_interval_seconds`` preserves that provenance so callers can tell
    those quarters apart from independently published quarter-hour prices.
    """
    begin, finish = day_bounds(date_value)
    if not isinstance(data, list) or not data or len(data) > 100:
        raise PriceDataError("Expected a complete list of at most 100 price intervals")
    cursor = begin
    intervals = []
    for row in data:
        if not isinstance(row, dict):
            raise PriceDataError("Each price interval must be an object")
        price = row.get("SEK_per_kWh")
        if not _finite_number(price):
            raise PriceDataError("SEK_per_kWh must be a finite number")
        start = _parse_timestamp(row.get("time_start"))
        end = _parse_timestamp(row.get("time_end"))
        if start != cursor:
            raise PriceDataError("Price intervals are not ordered, contiguous, and unique")
        if end - start not in (900, 3600):
            raise PriceDataError("Prices must use quarter-hour or one-hour intervals")
        if (start - begin) % 900 or end > finish:
            raise PriceDataError("Price interval lies outside the requested local day")
        intervals.append((start, end, float(price)))
        cursor = end
    if cursor != finish:
        raise PriceDataError("Prices do not cover the complete requested local day")

    # Work in UTC elapsed quarters, so repeated autumn timestamps remain
    # distinct and missing spring intervals are never invented.
    result = []
    for row_start, row_end, price in intervals:
        for start in range(row_start, row_end, INTERVAL_SECONDS):
            result.append({"start": start, "end": start + INTERVAL_SECONDS,
                           "price": price, "source_interval_seconds": row_end - row_start})
    return result


def fetch_day(date_value, zone):
    """Fetch one date/zone, without credentials or automatic network retries."""
    day = _date(date_value)
    if zone not in ZONES:
        raise ValueError("Electricity zone must be SE1, SE2, SE3, or SE4")
    url = PRICE_URL.format(year=day.year, month="%02d" % day.month,
                           day="%02d" % day.day, zone=zone)
    request = urllib.request.Request(url, headers={
        "Accept": "application/json",
        "User-Agent": "raspberry-ac/1.0 (private home electricity scheduler)",
    })
    with urllib.request.urlopen(request, timeout=FETCH_TIMEOUT_SECONDS) as response:
        if response.getcode() != 200 or response.geturl() != url:
            raise PriceDataError("Unexpected price API status or redirect")
        raw = response.read(MAX_RESPONSE_BYTES + 1)
    if len(raw) > MAX_RESPONSE_BYTES:
        raise PriceDataError("Price API response exceeds 256 KiB")
    try:
        data = json.loads(raw.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        raise PriceDataError("Price API response is not valid UTF-8 JSON") from None
    return validate_day(data, day)
