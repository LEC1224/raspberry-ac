import { bindings, defineConfig, exports } from "cf/config";

const name = "raspberry-ac-esp32";
const gateway = process.env.AC_TAILNET_ENTRY;
if (gateway !== undefined && (!/^esp32-ac-gateway-[a-z0-9]{10,20}$/.test(gateway) || process.env.AC_RELAY_HOST))
  throw new Error("Use a separate gateway name and unset AC_RELAY_HOST for a private gateway build");

const phone = {
  LIVE: bindings.durableObject({ worker: name, exportName: "Controller" }),
  CLIENT: bindings.secret(),
  SECRET: bindings.secret(),
};
export default defineConfig({
  worker: gateway ? {
    name: gateway,
    entrypoint: "./phone.mjs",
    compatibilityDate: "2026-12-15",
    workersDev: true,
    observability: { enabled: false },
    env: phone,
  } : {
    name,
    entrypoint: "./relay.mjs",
    compatibilityDate: "2026-12-15",
    workersDev: !process.env.AC_RELAY_HOST,
    domains: process.env.AC_RELAY_HOST ? [process.env.AC_RELAY_HOST] : [],
    observability: { enabled: true, headSamplingRate: 0.01, traces: { enabled: true } },
    exports: { Controller: exports.durableObject({ storage: "sqlite" }) },
    env: { ...phone, BOARD: bindings.secret() },
  },
});
