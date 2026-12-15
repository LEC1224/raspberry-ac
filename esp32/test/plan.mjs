import assert from "node:assert/strict";
import { expandPlans } from "../relay/plan.mjs";

for (const length of [92, 96, 100]) {
  const start = 1797202800;
  const plan = { quarter_start: start, quarter_prices: Array(length).fill(-715),
    windows: [{start: start + 900, end: start + 2700, price_end: start + 7200}] };
  plan.quarter_prices[0] = 217653;
  const input = { plans: [plan] };
  for (const data of [input, { energy: input }]) {
    const snapshot = JSON.parse(expandPlans(JSON.stringify(data)));
    const day = (snapshot.energy || snapshot).plans[0];
    assert.equal(day.quarter_prices, undefined);
    assert.equal(day.intervals.length, length);
    assert.equal(day.intervals[0].price, 2.17653);
    assert.equal(day.intervals.at(-1).end, start + length * 900);
    assert.equal(day.intervals.at(-1).price, -.00715);
    assert.deepEqual(day.intervals.filter(x => x.off).map(x => x.start), [start + 900, start + 1800]);
  }
}
assert.equal(expandPlans('{"state":{}}'), '{"state":{}}');
assert.throws(() => expandPlans('{"plans":[{"quarter_prices":[]}]}'));
console.log("Passed compact day, window, malformed data and legacy reply checks");
