import { defineConfig } from "@playwright/test";

const baseURL = process.env.BASE_M27_BROWSER_ORIGIN;
const artifacts = process.env.BASE_M27_ARTIFACTS;
if (process.env.BASE_M28_FIXTURE !== "true" || !baseURL || !/^https:\/\/127\.0\.0\.1:[1-9][0-9]{3,4}$/.test(baseURL) || !artifacts) {
  throw new Error("A dedicated HTTPS M2.8 integration fixture is required");
}
const port = Number(baseURL.slice(baseURL.lastIndexOf(":") + 1));
if (port < 1024 || port > 65535) throw new Error("An isolated M2.8 ingress port is required");

export default defineConfig({
  testDir: "./m28-e2e",
  testMatch: "**/*.spec.ts",
  outputDir: artifacts + "/m28-playwright-results",
  workers: 1,
  timeout: 240_000,
  reporter: "list",
  use: {
    baseURL, channel: "msedge", ignoreHTTPSErrors: true, actionTimeout: 10_000,
    trace: "off", video: "off", screenshot: "off",
    launchOptions: {
      env: Object.fromEntries(Object.entries(process.env).filter(([name]) => !/^BASE_(?:M26|M27|M28|DB)_/.test(name))),
    },
  },
});
