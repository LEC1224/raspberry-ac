// Expand the schedule before returning the same public API as the LAN.
// Each quarter costs one scaled integer on the constrained outbound link.
export function expandPlans(text) {
  if (!text.includes('"quarter_prices":')) return text;
  const snapshot = JSON.parse(text);
  for (const plan of (snapshot.energy || snapshot).plans) {
    if (!plan.quarter_prices) continue;
    const { quarter_prices, quarter_start } = plan;
    if (!Number.isSafeInteger(quarter_start) || ![92, 96, 100].includes(quarter_prices.length))
      throw new Error("Invalid day");
    plan.intervals = quarter_prices.map((price, i) => {
      if (!Number.isSafeInteger(price) || Math.abs(price) > 20000000) throw new Error("Invalid price");
      const start = quarter_start + i * 900;
      return {
        start, end: start + 900, price: price / 100000,
        off: plan.windows.some(w => w.start <= start && start < w.end),
        source_interval_seconds: 900,
      };
    });
    delete plan.quarter_prices;
    delete plan.quarter_start;
  }
  return JSON.stringify(snapshot);
}
