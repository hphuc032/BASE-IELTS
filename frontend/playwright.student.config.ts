import { defineConfig } from "@playwright/test";

const baseURL = process.env.BASE_M27_BROWSER_ORIGIN;
const artifacts = process.env.BASE_M27_ARTIFACTS;
if (process.env.BASE_M27_PUBLIC_FIXTURE !== "true" || !baseURL
    || !/^https:\/\/127\.0\.0\.1:[1-9]\d{3,4}$/.test(baseURL) || !artifacts) {
  throw new Error("A dedicated HTTPS Student fixture is required");
}

export default defineConfig({
  testDir: "./student-e2e",
  testMatch: "**/*.spec.ts",
  outputDir: artifacts + "/playwright-results",
  workers: 1,
  timeout: 90_000,
  reporter: "list",
  use: {
    baseURL, channel: "msedge", ignoreHTTPSErrors: true, actionTimeout: 10_000,
    trace: "off", video: "off", screenshot: "off",
    launchOptions: {
      env: Object.fromEntries(Object.entries(process.env).filter(([name]) => !/^BASE_(?:M27|DB)_/.test(name))),
    },
  },
});
