import { defineConfig } from "@playwright/test";

const baseURL = process.env.BASE_M26_BROWSER_ORIGIN;
const artifacts = process.env.BASE_M26_ARTIFACTS;
if (process.env.BASE_M26_STAFF_FIXTURE !== "true" || !baseURL
    || !/^https:\/\/127\.0\.0\.1:\d{4,5}$/.test(baseURL) || !artifacts) {
  throw new Error("A dedicated HTTPS staff fixture is required");
}

export default defineConfig({
  testDir: "./staff-e2e",
  testMatch: "**/*.spec.ts",
  outputDir: artifacts + "/playwright-results",
  workers: 1,
  timeout: 180_000,
  reporter: "list",
  use: {
    baseURL, channel: "msedge", ignoreHTTPSErrors: true, trace: "off", video: "off", screenshot: "off", actionTimeout: 10_000,
    launchOptions: {
      env: Object.fromEntries(Object.entries(process.env).filter(([name]) => !/^BASE_(?:M26|DB)_/.test(name))),
    },
  },
});
