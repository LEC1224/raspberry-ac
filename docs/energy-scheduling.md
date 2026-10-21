# Day-ahead price scheduling

The Pi can pause a supported Toshiba heat pump during expensive electricity
periods and restore the last known settings afterward. Raspberry AC **1.0.0**
uses individual **15-minute** prices in the Pi planner and Android dashboard.
Graphs, tables, OFF windows and duration settings share that resolution.
**New installations start disabled.** Previews remain available before enabling
automation; choose the correct electricity area and
[verify physical OFF/ON](getting-started.md#6-verify-off-and-on-together) first.

This is price-based load shifting. It does not receive a grid balancing signal,
measure household demand, or confirm whether the heat pump received an IR command.
It also has no room-temperature sensor or measured electricity consumption, so it
cannot calculate actual savings or guarantee a minimum indoor temperature.
Generated scheduled OFF and ON were physically verified on the documented
Toshiba installation. Each builder still needs to validate their own IR path;
software price and dashboard checks do not establish appliance responses.

## Configure from Android

Open **Configure** in the price card. Edits apply when **Save** succeeds on the Pi.
The card shows today's and tomorrow's planned OFF windows, policy, spot-price
averages, source, and any pause or missing-data message. Prices are displayed in
öre/kWh; the API and persisted settings use SEK/kWh (100 öre = 1 SEK).

| Setting | Default | Meaning |
| --- | --- | --- |
| Automatic price control | Disabled | Enable execution of the previewed schedule |
| Electricity zone | SE3 | Select SE1, SE2, SE3, or SE4 for your supply |
| Normal OFF hours per day | 4 | Maximum selected duration on a normal day |
| Normal consecutive OFF hours | 4 | Maximum length of each normal or split-peak OFF run |
| Two separated peaks | Allowed | Permit the expanded total only for qualifying separated peaks |
| OFF hours with two peaks | 8 | Expanded total for the strict two-peak rule |
| Recovery hours | 2 | Minimum ON interval between automatic OFF runs |
| Expensive-day expansion | Allowed | Use separate limits when the daily-average threshold is reached |
| Expensive-day threshold | 1.5 | Day average must be at least 1.5 times the preceding seven-day average |
| Expensive-day total OFF hours | 12 | Maximum selected hours on an unusually expensive day |
| Expensive-day consecutive OFF hours | 6 | Maximum length of each expensive-day OFF run |
| Minimum OFF-period price | 0 öre/kWh | Only quarters strictly above this price are eligible |

All OFF-duration and recovery settings accept **0.25-hour increments**: 0.25 h
means 15 minutes, 1.5 h means 90 minutes. Values in the API and saved configuration
remain hours. The normal daily total may be 0–24 hours; setting it to **0 disables
all OFF selection**, including both expansion rules. Consecutive limits are
0.25–12 hours, recovery is 0.25–6 hours, expanded totals are 0–24 hours, and the
expensive-day multiplier is 1.01–10. The price floor can be -1000 to 2000 öre/kWh. Expanded totals
cannot be below the normal total, and a nonzero total cannot be below its
consecutive limit. The expensive-day consecutive limit cannot be below the
normal consecutive limit. Invalid settings are rejected before they are saved.

The table lists software defaults. Existing installations retain their selected
configuration during an update; example screenshots may show different limits.

Use **Pause 24 h** to suspend new automatic shutoffs; **Resume** clears the pause.
The Pi performs the schedule independently of the phone, so closing the app does
not stop enabled automation.

## How quarters are chosen

The Pi preserves every published 15-minute price and schedules individual
quarters. A price spike at 08:15–08:30 can therefore be selected independently of
the other three quarters in that hour. Day boundaries and displayed times use
Europe/Stockholm. Complete days contain **92, 96 or 100 quarters** across 23, 24
or 25 elapsed hours. Repeated autumn times retain their distinct UTC offsets;
the missing spring hour is never invented. Day and preceding-week averages are
weighted by actual elapsed duration.

With default settings, the normal policy selects up to sixteen eligible quarters
(four hours), subject to the four-hour consecutive limit and two-hour recovery
rule. When the most expensive quarters conflict with these limits, the planner
selects the most valuable feasible combination. It prefers filling the permitted
eligible duration, then the highest combined price, then fewer OFF starts and
earlier quarters for ties. The default price floor excludes zero and negative
quarters. A selected window can start or finish at :00, :15, :30 or :45, and its
displayed average includes only the quarters within that window.

With default settings, the split-peak exception examines the **32 highest-priced
eligible quarters**, totaling eight hours. It selects all 32 only when they form
exactly two uninterrupted blocks, each no longer than four hours, with at least
eight complete recovery quarters (two hours) between the blocks.
A tie at the selected-quarter cutoff does not establish a distinct second peak.
Otherwise, the planner uses the normal four-hour budget. It does not manufacture
a second peak by inserting a recovery break into one long expensive period.

Examples with the default settings:

| Shape of the 32 highest-priced eligible quarters | Result |
| --- | --- |
| 07:00–11:00 and 17:00–21:00 | Both four-hour peaks qualify: eight OFF hours |
| 07:15–11:15 and 17:45–21:45 | Quarter-hour boundaries also qualify: eight OFF hours |
| 09:00–17:00 in one continuous block | Normal four-hour budget |
| Two blocks lasting three and five hours | Normal four-hour budget; the five-hour block exceeds the limit |
| Two four-hour blocks separated by one hour | Normal four-hour budget; recovery is too short |

The unusually expensive-day rule takes precedence over the split-peak rule. Its
comparison uses that day's average and all seven preceding complete local price
days for the same zone. The preceding week's average is weighted by actual
duration, including clock-change days. A day averaging at least **150%** of a
positive weekly average receives the twelve-hour total and six-hour consecutive
limits, with the same two-hour recovery gap. Missing history, or a zero/negative
weekly average, leaves this expansion unavailable. The normal and split-peak
policies can still operate when the current day's prices are complete.

Totals are ceilings, not a promise to stop heating for every allowed hour.
Eligible prices and recovery/consecutive constraints can produce a shorter plan.

## Price source and billing

The controller uses the documented free static JSON feed from
[Elpriset just nu](https://www.elprisetjustnu.se/elpris-api). It gets its underlying
EUR prices from ENTSO-E and uses its own EUR/SEK conversion, so SEK values can
differ slightly from official Nord Pool values. The feed needs no account or
API key, offers SE1–SE4, and publishes tomorrow no earlier than 13:00 the day
before. Its prices exclude VAT, taxes, and supplier additions.

Nord Pool confirms that official day-ahead prices now use
[15-minute intervals](https://www.nordpoolgroup.com/en/trading/transition-to-15-minute-market-time-unit-mtu/faq/faq-premium-container/question-9/).
Its supported [market-data API subscriptions](https://www.nordpoolgroup.com/en/services/power-market-data-services/day-ahead-market-data/)
are a separate paid offering. This controller does not use those credentials,
scrape prices with an agent, or charge an OpenAI account for lookups.

Price shifting affects your billed energy price when your contract follows hourly
or quarter-hour spot prices. A monthly-price or fixed-price contract does not
reward using the same energy at a cheaper time; reducing total consumption is
different. See the Swedish regulator's
[explanation of electricity contract types](https://ei.se/konsument/el/elavtal/olika-avtalstyper).
Retailer fees, grid charges, taxes, rebound heating, and actual heat-pump
consumption are outside this price-only planner.

The controller uses public spot prices rather than a Tibber account or invoice
API. Matching the contract's quarter-hour resolution preserves each period's
price signal; it does not reproduce the complete Tibber bill.

## Runtime behavior and missing data

The existing `raspberry-ac-api.service` runs the scheduler; there is no extra
scheduler service. It checks transmission decisions at most every five seconds,
waking earlier at known OFF-window boundaries and restoration deadlines,
and refreshes prices every thirty minutes in a separate worker, so a slow price
download does not block restoring an owned automatic OFF. The Pi needs internet
access to fetch prices; ordinary local controls use only the home LAN.

New automatic shutoffs wait until the Pi has synchronized its clock during the
current boot. The installer uses systemd-timesyncd's volatile
`/run/systemd/timesync/synchronized` marker; a saved boot time alone is insufficient.
Local manual controls remain available before synchronization. If a scheduler-owned
OFF survives a restart with an untrusted clock, the worker attempts ON immediately.
Recovery intervals and pauses created before synchronization are conservatively
rebased when trusted time arrives. Cached plans are rechecked for the actual date
and a price refresh is requested then. A later internet outage does not erase the
marker or prevent a valid cached schedule from running.

Each response is limited to 256 KiB with a ten-second request timeout. Validation
requires finite numeric SEK prices, explicit correct Stockholm offsets,
quarter-hour or hour-long intervals, and ordered, gap-free, non-overlapping
coverage of the entire requested local day. Incomplete or malformed data does
not create a new schedule. For example, an overlapping timestamp found in the
provider's historical autumn clock-change data is rejected rather than repaired.

Current-day and tomorrow's schedules require **native quarter-hour source
prices**. Historical hourly source rows may contribute to the preceding-week
average: each expands to four equal-price quarters with
`source_interval_seconds: 3600`, while native quarters record `900`. That
provenance prevents an expanded historical hour from being mistaken for four
independently published prices in a current schedule.

Upgrading from the hourly planner invalidates its already averaged price cache
and previews, then requests fresh source data. Expanding those old averages
would not recover their original quarters. The migration retains configuration,
manual pauses, elapsed OFF accounting and any scheduler-owned restoration
intent. New OFF decisions wait for valid native quarter-hour prices; an existing
owned OFF retains its restoration safeguards and bounded deadline during the
refresh.

A failed refresh preserves an already validated cache for its exact date and
zone. That day's existing plan can continue offline; yesterday's prices are
never substituted for a missing today. Missing tomorrow does not invalidate
today. Changing zone clears the old-zone prices and previews until new data
arrives. A missed window start is skipped after ninety seconds; a restart,
late download, or reconnection never catches up by issuing an old OFF command.

Before an automatic OFF, the controller must already have last-known power ON.
It records ownership and a restoration deadline before transmitting, preserves
mode/temperature/fan, and tracks elapsed time after its OFF command against the local-day
budget. Consecutive and recovery limits also apply across restarts and midnight;
an active prior-day OFF is restored at the day boundary before another run.

Manual commands from the app, CLI, or original remote when received by the Pi
pause automation for 24 hours. An explicit manual power or mode command wins
and cancels automatic restoration ownership. In particular, a manually OFF unit
is never forced ON by the schedule. App/CLI temperature, fan, or louver adjustments
during an owned automatic OFF retain restoration ownership: the scheduler
restores ON with the updated last-known settings when it observes the pause.
The original remote's full settings packets include power and take precedence;
its separate louver packets retain ownership. Disabling or pausing automation
also restores an OFF that it still owns.

OFF commands are not automatically retried after an uncertain transmission.
The durable restoration intent remains; an owned ON restoration can retry once
a minute if transmission fails. A backwards clock jump pauses new shutoffs for
24 hours. These are software command safeguards, not appliance feedback: a
successful IR tool invocation does not prove the heat pump responded.
The Pi must remain powered and able to transmit for restoration to work; a Pi
power failure cannot turn the heat pump back on or enforce these software limits.

## Local inspection and API

State is stored atomically with a lock in
`~/.local/state/raspberry-ac/energy.json`, alongside the existing IR settings.
It contains configuration, cached prices, previews, daily accounting, pauses,
and any active restoration intent.

The status includes `clock_ready`, a durable `pause_reason`, a separate
`control_error`, and the last 96 scheduler events. Price refreshes update price
errors independently, so they cannot erase a clock-pause or transmission-failure
reason. Events record attempted/completed transmissions and skipped-window reasons;
completion means the local transmission tool succeeded, not appliance feedback.
Event order is preserved across clock corrections, with boot identity and monotonic
timestamps for diagnosis. The existing Android price card shows the current pause,
clock-wait, recovery or missed-start message without an APK update.

Plans expose `interval_seconds: 900` and an `intervals` array containing each
quarter's start/end epochs, SEK/kWh price, planned `off` flag and source
resolution. The compatibility `hours` field contains that same quarter array;
its name no longer implies one-hour rows. `off_hours` and each window's `hours`
remain duration values in hours, including fractions. Status also exposes
`price_interval_seconds: 900` and `price_cache_migrating` for the cache refresh.

These Pi commands inspect or download prices and **do not transmit IR**:

```bash
cd ~/raspberry-ac
python3 energy_manager.py status
python3 energy_manager.py refresh
```

The existing paired API exposes the following bearer-authenticated endpoints:

| Endpoint | Behavior |
| --- | --- |
| `GET /v1/state` | Last-known IR settings plus the energy snapshot |
| `GET /v1/energy` | Configuration, plans, status, and source metadata |
| `POST /v1/energy/config` | Validate and save a partial settings object |
| `POST /v1/energy/pause` | `{"hours": 24}` pauses; `{"hours": 0}` resumes; allowed range is 0–48 hours |

For build, deployment, pairing, and current physical-verification limits, see
the [Android guide](../android/README.md). The price module and planner are pure
software/data checks and do not themselves transmit or confirm an IR command.
