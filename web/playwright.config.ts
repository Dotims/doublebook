import { defineConfig, devices } from "@playwright/test";

/** Runs against a stack that is already up: "make up", then "make e2e". */
export default defineConfig({
  testDir: "e2e",
  outputDir: "test-results",
  // The visitors share one address and one hall, so they come one after another.
  workers: 1,
  fullyParallel: false,
  timeout: 60_000,
  expect: { timeout: 15_000 },
  forbidOnly: true,
  reporter: [["list"]],
  use: {
    baseURL: process.env.DOUBLEBOOK_PAGE ?? "http://localhost:18080",
    trace: "retain-on-failure",
  },
  projects: [
    {
      name: "desktop",
      use: { ...devices["Desktop Chrome"], viewport: { width: 1280, height: 900 } },
    },
    { name: "phone", use: { ...devices["Pixel 7"], colorScheme: "dark" } },
  ],
});
