import datetime as dt
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import energy_prices


def price_rows(day="2026-10-13", interval=900):
    begin, finish = energy_prices.day_bounds(day)
    return [{"time_start": energy_prices.local_iso(start),
             "time_end": energy_prices.local_iso(start + interval),
             "SEK_per_kWh": float((start - begin) // interval)}
            for start in range(begin, finish, interval)]


class Response(io.BytesIO):
    def __init__(self, payload, url):
        super().__init__(payload)
        self.url = url

    def getcode(self):
        return 200

    def geturl(self):
        return self.url


class EnergyPriceTests(unittest.TestCase):
    def test_quarters_preserve_each_published_price(self):
        result = energy_prices.validate_day(price_rows(), "2026-10-13")
        self.assertEqual(len(result), 96)
        self.assertEqual([row["price"] for row in result[:4]], [0, 1, 2, 3])
        self.assertEqual(result[-1]["price"], 95)
        self.assertEqual(result[0]["end"], result[1]["start"])
        self.assertTrue(all(row["end"] - row["start"] == 900 for row in result))
        self.assertTrue(all(row["source_interval_seconds"] == 900 for row in result))

    def test_historical_hourly_prices_and_negative_values_are_allowed(self):
        rows = price_rows(interval=3600)
        rows[0]["SEK_per_kWh"] = -0.12
        result = energy_prices.validate_day(rows, dt.date(2026, 10, 13))
        self.assertEqual(len(result), 96)
        self.assertEqual([row["price"] for row in result[:4]], [-0.12] * 4)
        self.assertTrue(all(row["source_interval_seconds"] == 3600 for row in result))

    def test_mixed_historical_intervals_retain_source_resolution(self):
        rows = price_rows()
        first = dict(rows[0], time_end=rows[3]["time_end"], SEK_per_kWh=-0.25)
        result = energy_prices.validate_day([first] + rows[4:], "2026-10-13")
        self.assertEqual(len(result), 96)
        self.assertEqual([row["price"] for row in result[:5]], [-0.25] * 4 + [4])
        self.assertEqual([row["source_interval_seconds"] for row in result[:5]], [3600] * 4 + [900])

    def test_dst_days_cover_23_and_25_hours(self):
        for day, expected in [("2026-03-29", 23), ("2025-10-26", 25)]:
            with self.subTest(day=day):
                result = energy_prices.validate_day(price_rows(day), day)
                self.assertEqual(len(result), expected * 4)
                self.assertEqual(result[-1]["end"] - result[0]["start"], expected * 3600)
        result = energy_prices.validate_day(price_rows("2025-10-26"), "2025-10-26")
        repeated = [energy_prices.local_iso(row["start"]) for row in result
                    if "T02:00:00" in energy_prices.local_iso(row["start"])]
        self.assertEqual(repeated, ["2025-10-26T02:00:00+02:00", "2025-10-26T02:00:00+01:00"])

    def test_fallback_timezone_matches_modern_stockholm_boundaries(self):
        with patch.object(energy_prices, "STOCKHOLM", None):
            begin, end = energy_prices.day_bounds("2026-03-29")
            self.assertEqual(end - begin, 23 * 3600)
            self.assertEqual(energy_prices.local_iso(begin), "2026-03-29T00:00:00+01:00")
            self.assertEqual(energy_prices.local_iso(end), "2026-03-30T00:00:00+02:00")
            begin, end = energy_prices.day_bounds("2025-10-26")
            self.assertEqual(end - begin, 25 * 3600)
            self.assertEqual(energy_prices.local_iso(begin), "2025-10-26T00:00:00+02:00")
            self.assertEqual(energy_prices.local_iso(end), "2025-10-27T00:00:00+01:00")

    def test_actual_provider_fall_dst_overlap_is_rejected(self):
        # Live 2025-10-26 SE3 data has this incorrect 75-minute end timestamp,
        # followed by the repeated 02:00+01 quarter. Do not silently repair it.
        rows = price_rows("2025-10-26")
        rows[11]["time_end"] = "2025-10-26T03:00:00+01:00"
        with self.assertRaisesRegex(energy_prices.PriceDataError, "quarter-hour"):
            energy_prices.validate_day(rows, "2025-10-26")

    def test_local_date_and_next_day_use_local_calendar(self):
        begin, _ = energy_prices.day_bounds("2026-10-13")
        self.assertEqual(energy_prices.local_date(begin - 1), dt.date(2026, 10, 12))
        self.assertEqual(energy_prices.local_date(begin), dt.date(2026, 10, 13))
        self.assertEqual(energy_prices.next_day("2026-12-31"), dt.date(2027, 1, 1))

    def test_complete_day_required_with_correct_date_and_no_duplicates(self):
        rows = price_rows()
        variants = [rows[:-1], rows[1:], rows[:1] + rows, rows[::-1],
                    rows[:5] + rows[6:], rows[:5] + [rows[4]] + rows[5:]]
        for invalid in variants:
            with self.subTest(count=len(invalid)):
                with self.assertRaises(energy_prices.PriceDataError):
                    energy_prices.validate_day(invalid, "2026-10-13")
        with self.assertRaises(energy_prices.PriceDataError):
            energy_prices.validate_day(rows, "2026-10-14")

    def test_non_numeric_non_finite_boolean_or_wrong_currency_rejected(self):
        for price in [True, False, "0.1", None, float("nan"), float("inf"),
                      -float("inf"), 10 ** 400]:
            rows = price_rows()
            rows[0]["SEK_per_kWh"] = price
            with self.subTest(price=price):
                with self.assertRaises(energy_prices.PriceDataError):
                    energy_prices.validate_day(rows, "2026-10-13")
        rows = price_rows()
        rows[0]["EUR_per_kWh"] = rows[0].pop("SEK_per_kWh")
        with self.assertRaises(energy_prices.PriceDataError):
            energy_prices.validate_day(rows, "2026-10-13")

    def test_invalid_offsets_malformed_time_and_bad_intervals_rejected(self):
        invalid_times = ["2026-10-13T00:00:00", "2026-10-13T00:00:00+25:00",
                         "2026-10-13T00:00:00+01:00", "2026-10-13T00:00:00Z",
                         "2026-10-13T00:00:00.5+02:00", "2026-10-13T00:00+02:00"]
        for stamp in invalid_times:
            rows = price_rows()
            rows[0]["time_start"] = stamp
            with self.subTest(stamp=stamp):
                with self.assertRaises(energy_prices.PriceDataError):
                    energy_prices.validate_day(rows, "2026-10-13")
        rows = price_rows()
        rows[0]["time_end"] = "2026-10-13T00:30:00+02:00"
        with self.assertRaises(energy_prices.PriceDataError):
            energy_prices.validate_day(rows, "2026-10-13")

    def test_http_fetch_is_bounded_uses_fixed_https_and_timeout(self):
        payload = json.dumps(price_rows()).encode("utf-8")
        def open_response(request, timeout):
            self.assertEqual(request.full_url, "https://www.elprisetjustnu.se/api/v1/prices/2026/10-13_SE3.json")
            self.assertEqual(timeout, 10)
            return Response(payload, request.full_url)
        with patch.object(energy_prices.urllib.request, "urlopen", side_effect=open_response) as fetch:
            result = energy_prices.fetch_day("2026-10-13", "SE3")
            self.assertEqual(len(result), 96)
            fetch.assert_called_once()
        for payload in [b"x" * (energy_prices.MAX_RESPONSE_BYTES + 1), b"not json", b"\xff"]:
            with patch.object(energy_prices.urllib.request, "urlopen",
                              side_effect=lambda request, timeout: Response(payload, request.full_url)):
                with self.assertRaises(energy_prices.PriceDataError):
                    energy_prices.fetch_day("2026-10-13", "SE3")

    def test_invalid_zone_or_date_never_starts_network_request(self):
        with patch.object(energy_prices.urllib.request, "urlopen") as fetch:
            for zone in ["SE5", "se3", "SE3/../../private", None]:
                with self.assertRaises(ValueError):
                    energy_prices.fetch_day("2026-10-13", zone)
            for day in ["2026-10-33", "2026/10/13", dt.datetime(2026, 10, 13), None]:
                with self.assertRaises(ValueError):
                    energy_prices.fetch_day(day, "SE3")
            fetch.assert_not_called()


if __name__ == "__main__":
    unittest.main()
