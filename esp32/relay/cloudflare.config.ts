import { bindings, defineConfig, exports } from "cf/config";

const name = "raspberry-ac-esp32";
export default defineConfig({
  worker: {
    name,
    entrypoint: "./relay.mjs",
    compatibilityDate: "2026-12-15",
    workersDev: !process.env.AC_RELAY_HOST,
    domains: process.env.AC_RELAY_HOST ? [process.env.AC_RELAY_HOST] : [],
    observability: { enabled: true, headSamplingRate: 0.01, traces: { enabled: true } },
    exports: { Controller: exports.durableObject({ storage: "sqlite" }) },
    env: {
      LIVE: bindings.durableObject({ worker: name, exportName: "Controller" }),
      BOARD: bindings.secret(),
      CLIENT: bindings.secret(),
      SECRET: bindings.secret(),
    },
  },
});
