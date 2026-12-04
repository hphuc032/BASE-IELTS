import { defineConfig } from "@playwright/test";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";

const origin = process.env.BASE_G02_E2E_ORIGIN;
const artifacts = process.env.BASE_G02_E2E_ARTIFACTS;
const originFile = resolve(__dirname, "../tools/demo/runtime/public-origin.txt");
if (!origin || !/^https:\/\/[a-z0-9-]+\.trycloudflare\.com$/.test(origin) ||
    origin !== readFileSync(originFile, "utf8") || !artifacts) {
  throw new Error("The exact active G02 Quick Tunnel origin and an evidence directory are required");
}

export default defineConfig({
  testDir: "./g02-demo-e2e",
  outputDir: artifacts,
  workers: 1,
  retries: 0,
  reporter: "list",
  timeout: 180_000,
  use: {
    baseURL: origin,
    channel: "msedge",
    ignoreHTTPSErrors: false,
    actionTimeout: 12_000,
    trace: "off",
    video: "off",
    screenshot: "off",
    launchOptions: { env: Object.fromEntries(Object.entries(process.env).filter(([key]) => !key.startsWith("BASE_"))) },
  },
});
