import itertools
import json
from pathlib import Path
import sys
import unittest

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
from energy_planner import plan_day


def day(prices):
    start = 1791842400
    return [{"start": start + index * 3600, "end": start + (index + 1) * 3600,
             "price": price} for index, price in enumerate(prices)]


def quarter_day(prices):
    start = 1791842400
    return [{"start": start + index * 900, "end": start + (index + 1) * 900,
             "price": price} for index, price in enumerate(prices)]


def expanded(indices):
    return [quarter for index in indices for quarter in range(index * 4, (index + 1) * 4)]


def chosen(plan):
    return [index for index, row in enumerate(plan["intervals"]) if row["off"]]


class EnergyPlannerTests(unittest.TestCase):
    def assert_limits(self, plan, total, consecutive, recovery):
        self.assertLessEqual(plan["off_hours"], total)
        for window in plan["windows"]:
            self.assertLessEqual(window["hours"], consecutive)
        for previous, following in zip(plan["windows"], plan["windows"][1:]):
            self.assertGreaterEqual(following["start"] - previous["end"], recovery * 3600)

    def test_single_eight_hour_peak_keeps_four_hour_limit(self):
        plan = plan_day(day([1] * 5 + [10, 11, 12, 13, 14, 15, 16, 17] + [1] * 11), {})
        self.assertEqual(plan["policy"], "normal")
        self.assertEqual(chosen(plan), expanded([9, 10, 11, 12]))
        self.assert_limits(plan, 4, 4, 2)

    def test_two_four_hour_peaks_with_two_recovery_hours_select_all_eight(self):
        prices = [1] * 3 + [10] * 4 + [1] * 2 + [9] * 4 + [1] * 11
        plan = plan_day(day(prices), {})
        self.assertEqual(plan["policy"], "split_peak")
        self.assertEqual(chosen(plan), expanded([3, 4, 5, 6, 9, 10, 11, 12]))
        self.assert_limits(plan, 8, 4, 2)

    def test_one_recovery_hour_does_not_expand(self):
        plan = plan_day(day([1] * 3 + [10] * 4 + [1] + [9] * 4 + [1] * 12), {})
        self.assertEqual(plan["policy"], "normal")
        self.assertEqual(plan["off_hours"], 4)

    def test_three_peaks_do_not_expand(self):
        plan = plan_day(day([10] * 3 + [1] * 2 + [9] * 3 + [1] * 2 + [8] * 2 + [1] * 12), {})
        self.assertEqual(plan["policy"], "normal")
        self.assert_limits(plan, 4, 4, 2)

    def test_tied_cutoff_does_not_invent_a_second_peak(self):
        plan = plan_day(day([1] * 8 + [10] * 4 + [1] * 12), {})
        self.assertEqual(plan["policy"], "normal")
        self.assertEqual(chosen(plan), expanded([8, 9, 10, 11]))

    def test_expensive_day_is_limited_to_twelve_hours_six_consecutive(self):
        plan = plan_day(day([5] * 24), {}, weekly_average=2.5)
        self.assertEqual(plan["policy"], "expensive")
        self.assertTrue(plan["expensive_day"])
        self.assertEqual(chosen(plan), expanded(list(range(6)) + list(range(8, 14))))
        self.assert_limits(plan, 12, 6, 2)

    def test_nonpositive_or_missing_history_never_triggers_expensive_day(self):
        for weekly_average in (None, 0, -1):
            with self.subTest(weekly_average=weekly_average):
                plan = plan_day(day([100] * 24), {}, weekly_average)
                self.assertFalse(plan["expensive_day"])
                self.assertEqual(plan["policy"], "normal")
                self.assertEqual(plan["off_hours"], 4)

    def test_minimum_price_is_strict_and_zero_negative_prices_are_skipped(self):
        plan = plan_day(day([0, -2, 1, 0, 0, 2] + [-1] * 18), {})
        self.assertEqual(chosen(plan), expanded([2, 5]))
        plan = plan_day(day([1, 1.1] + [0] * 22), {"minimum_price": 1})
        self.assertEqual(chosen(plan), expanded([1]))

    def test_consecutive_limits_and_recovery_apply_with_custom_settings(self):
        plan = plan_day(day([10] * 24), {"normal_hours": 5, "normal_consecutive_hours": 2,
                                      "min_recovery_hours": 3, "split_peak_enabled": False})
        self.assertEqual(chosen(plan), expanded([0, 1, 5, 6, 10]))
        self.assert_limits(plan, 5, 2, 3)

    def test_expensive_limits_and_threshold_can_be_configured(self):
        config = {"expensive_hours": 7, "expensive_consecutive_hours": 3,
                  "expensive_day_multiplier": 3, "min_recovery_hours": 1}
        plan = plan_day(day([6] * 24), config, 2)
        self.assertEqual(plan["policy"], "expensive")
        self.assertEqual(plan["off_hours"], 7)
        self.assert_limits(plan, 7, 3, 1)
        self.assertFalse(plan_day(day([5.99] * 24), config, 2)["expensive_day"])

    def test_spring_and_autumn_dst_days_use_elapsed_hours(self):
        for count in (23, 25):
            with self.subTest(count=count):
                plan = plan_day(day([1] * count), {})
                self.assertEqual(len(plan["intervals"]), count * 4)
                self.assertEqual(plan["off_hours"], 4)
                self.assertEqual(plan["windows"][0]["end"] - plan["windows"][0]["start"], 4 * 3600)

    def test_ties_prefer_fewer_windows_then_earlier_hours(self):
        plan = plan_day(day([5] * 24), {"split_peak_enabled": False})
        self.assertEqual(chosen(plan), expanded([0, 1, 2, 3]))
        self.assertEqual(len(plan["windows"]), 1)

    def test_optimizer_matches_exhaustive_feasible_subsets(self):
        prices = [0, 7, 2, 9, 0, 6, 8, 1, 4, 0] + [0] * 86
        plan = plan_day(quarter_day(prices), {"normal_hours": 0.75,
                                             "normal_consecutive_hours": 0.5,
                                             "min_recovery_hours": 0.5,
                                             "split_peak_enabled": False})
        candidates = []
        for indices in itertools.combinations(range(10), 3):
            if any(prices[index] <= 0 for index in indices):
                continue
            blocks = []
            for index in indices:
                if blocks and blocks[-1][-1] + 1 == index:
                    blocks[-1].append(index)
                else:
                    blocks.append([index])
            if any(len(block) > 2 for block in blocks):
                continue
            if any(b[0] - a[-1] - 1 < 2 for a, b in zip(blocks, blocks[1:])):
                continue
            candidates.append((sum(prices[index] for index in indices), -len(blocks), indices))
        expected = sorted(candidates, key=lambda value: (-value[0], -value[1], value[2]))[0][2]
        self.assertEqual(chosen(plan), list(expected))

    def test_zero_cap_and_disabled_execution_still_allow_safe_preview(self):
        self.assertEqual(plan_day(day([2] * 24), {"normal_hours": 0})["off_hours"], 0)
        self.assertEqual(plan_day(day([2] * 24), {"normal_consecutive_hours": 0})["off_hours"], 0)
        self.assertEqual(plan_day(day([2] * 24), {"enabled": False})["off_hours"], 4)

    def test_zero_normal_hours_disables_both_expanded_policies(self):
        prices = [1] * 3 + [10] * 4 + [1] * 2 + [9] * 4 + [1] * 11
        for history in (None, 0.5):
            with self.subTest(history=history):
                plan = plan_day(day(prices), {"normal_hours": 0, "enabled": True}, history)
                self.assertEqual(plan["off_hours"], 0)
                self.assertEqual(plan["windows"], [])
                self.assertFalse(plan["expensive_day"])
                self.assertEqual(plan["policy"], "normal")

    def test_invalid_slots_and_config_are_rejected(self):
        invalid_days = [day([1] * 22), day([1] * 26)]
        wrong_duration = day([1] * 24)
        wrong_duration[1]["end"] += 1
        invalid_days.append(wrong_duration)
        missing_hour = day([1] * 24)
        missing_hour[1]["start"] += 3600
        missing_hour[1]["end"] += 3600
        invalid_days.append(missing_hour)
        nonfinite = day([1] * 24)
        nonfinite[1]["price"] = float("nan")
        invalid_days.append(nonfinite)
        for prices in invalid_days:
            with self.subTest(prices=prices):
                with self.assertRaises(ValueError):
                    plan_day(prices, {})
        for config in ({"normal_hours": True}, {"normal_hours": -1},
                       {"normal_hours": 26}, {"minimum_price": float("inf")},
                       {"expensive_day_multiplier": 0}, {"zone": "SE5"},
                       {"enabled": 1}, {"unknown": 1}):
            with self.subTest(config=config):
                with self.assertRaises(ValueError):
                    plan_day(day([1] * 24), config)

    def test_result_is_json_serializable_and_input_is_not_mutated(self):
        prices = day([1] * 24)
        encoded = json.dumps(prices)
        json.dumps(plan_day(prices, {}), allow_nan=False)
        self.assertEqual(json.dumps(prices), encoded)

    def test_within_hour_spike_selects_its_exact_quarter(self):
        # An hourly average would hide the 08:15 spike among three zero prices.
        prices = [0] * 96
        prices[33] = 12
        plan = plan_day(quarter_day(prices), {"normal_hours": 0.25,
                                             "split_peak_enabled": False})
        self.assertEqual(chosen(plan), [33])
        self.assertEqual(plan["off_hours"], 0.25)
        self.assertEqual(plan["average_price"], 12 / 96)
        window = plan["windows"][0]
        self.assertEqual(window["start"], quarter_day(prices)[33]["start"])
        self.assertEqual(window["end"] - window["start"], 900)
        self.assertEqual(window["hours"], 0.25)
        self.assertEqual(window["average_price"], 12)

    def test_fractional_limits_produce_exact_quarter_boundaries(self):
        prices = [0] * 96
        prices[9:14] = [5, 6, 7, 8, 9]
        plan = plan_day(quarter_day(prices), {"normal_hours": 1.25,
                                             "normal_consecutive_hours": 1.25,
                                             "min_recovery_hours": 0.75,
                                             "split_peak_enabled": False})
        self.assertEqual(chosen(plan), list(range(9, 14)))
        self.assertEqual(plan["off_hours"], 1.25)
        self.assertEqual(plan["windows"][0]["hours"], 1.25)
        self.assertEqual(plan["windows"][0]["average_price"], 7)
        self.assert_limits(plan, 1.25, 1.25, 0.75)

    def test_quarter_peaks_require_all_recovery_quarters(self):
        prices = [1] * 96
        prices[7:23] = [10] * 16
        prices[31:47] = [9] * 16
        plan = plan_day(quarter_day(prices), {})
        self.assertEqual(plan["policy"], "split_peak")
        self.assertEqual(chosen(plan), list(range(7, 23)) + list(range(31, 47)))
        self.assert_limits(plan, 8, 4, 2)
        # Move the second four-hour block 15 minutes earlier: 1h45 is too short.
        prices[30:46], prices[46] = [9] * 16, 1
        plan = plan_day(quarter_day(prices), {})
        self.assertEqual(plan["policy"], "normal")
        self.assert_limits(plan, 4, 4, 2)

    def test_fractional_split_and_expensive_day_caps(self):
        prices = [0] * 96
        prices[1:4], prices[7:10] = [8] * 3, [7] * 3
        config = {"normal_hours": 0.75, "normal_consecutive_hours": 0.75,
                  "split_peak_hours": 1.5, "min_recovery_hours": 0.75}
        plan = plan_day(quarter_day(prices), config)
        self.assertEqual(plan["policy"], "split_peak")
        self.assertEqual(plan["off_hours"], 1.5)
        self.assertIn("1.5 hours", plan["explanation"])
        expensive = plan_day(quarter_day([4] * 96),
                             {"expensive_hours": 1.75, "expensive_consecutive_hours": 1.25,
                              "min_recovery_hours": 0.5}, weekly_average=2)
        self.assertEqual(expensive["policy"], "expensive")
        self.assertEqual(chosen(expensive), list(range(5)) + [7, 8])
        self.assert_limits(expensive, 1.75, 1.25, 0.5)

    def test_zero_recovery_does_not_bypass_consecutive_quarter_limit(self):
        plan = plan_day(quarter_day([10] * 96),
                        {"normal_hours": 0.75, "normal_consecutive_hours": 0.25,
                         "min_recovery_hours": 0, "split_peak_enabled": False})
        self.assertEqual(chosen(plan), [0, 2, 4])
        self.assert_limits(plan, 0.75, 0.25, 0)

    def test_native_dst_quarters_and_legacy_hourly_provenance(self):
        for count in (92, 96, 100):
            with self.subTest(count=count):
                prices = [-1] * count
                prices[-1] = 2
                plan = plan_day(quarter_day(prices), {})
                self.assertEqual(len(plan["intervals"]), count)
                self.assertEqual(chosen(plan), [count - 1])
                self.assertEqual(plan["off_hours"], 0.25)
                self.assertAlmostEqual(plan["average_price"], (3 - count) / count)
                self.assertTrue(all(row["source_interval_seconds"] == 900
                                    for row in plan["intervals"]))
        plan = plan_day(day([1] * 24), {})
        self.assertEqual(plan["interval_seconds"], 900)
        self.assertIs(plan["hours"], plan["intervals"])
        self.assertTrue(all(row["source_interval_seconds"] == 3600 for row in plan["intervals"]))

    def test_malformed_quarters_and_non_quarter_config_are_rejected(self):
        variants = [quarter_day([1] * 95), quarter_day([1] * 97)]
        gap = quarter_day([1] * 96)
        gap[2]["start"] += 900
        gap[2]["end"] += 900
        variants.append(gap)
        half_hour = quarter_day([1] * 96)
        half_hour[2]["end"] += 900
        variants.append(half_hour)
        unaligned = quarter_day([1] * 96)
        for row in unaligned:
            row["start"] += 1
            row["end"] += 1
        variants.append(unaligned)
        unknown_source = quarter_day([1] * 96)
        unknown_source[0]["source_interval_seconds"] = 1800
        variants.append(unknown_source)
        for invalid in variants:
            with self.subTest(invalid=invalid[:3]):
                with self.assertRaises(ValueError):
                    plan_day(invalid, {})
        for value in (0.1, 0.3, True, -0.25, 25.25, float("nan"), float("inf")):
            with self.subTest(value=value):
                with self.assertRaises(ValueError):
                    plan_day(quarter_day([1] * 96), {"normal_hours": value})


if __name__ == "__main__":
    unittest.main()
