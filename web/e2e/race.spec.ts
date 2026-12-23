import { expect, test } from "@playwright/test";

test("a race ends with one winner and a verdict", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("status").first()).toContainText("The latest race");

  await page.getByLabel("How many at once").fill("150");
  await page.getByRole("button", { name: "Send 150 buyers" }).click();

  await expect(page.getByText(/^Replay, .* times slower/)).toBeVisible();
  await expect(page.getByText(/^Your race: 150 buyers, one seat/)).toBeVisible();
  await expect(page.getByRole("button", { name: /^1 ?got the seat/ })).toBeVisible();
  await expect(
    page.getByText("They tried to pay 3 times at once and were charged once"),
  ).toBeVisible();
  await expect(page.getByText("Sold once.")).toBeVisible();

  await page.getByText("All 150 requests as a table").click();
  await expect(page.getByRole("cell", { name: "got the seat" })).toHaveCount(1);
  await expect(page.locator(".requests tbody tr")).toHaveCount(150);
});

test("the race can be read with the keyboard", async ({ page }) => {
  await page.goto("/");
  const strip = page.getByRole("slider", { name: /requests for one seat/ });
  await strip.focus();
  await expect(strip).toHaveAttribute("aria-valuetext", /got the seat/);

  await strip.press("End");
  const last = await strip.getAttribute("aria-valuemax");
  await expect(strip).toHaveAttribute("aria-valuenow", String(last));
  await strip.press("Home");
  await expect(strip).toHaveAttribute("aria-valuenow", "1");
});

test("without motion the result is there at once", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await page.goto("/");
  await page.getByRole("button", { name: /^Send/ }).click();

  await expect(page.getByText(/^Your race/)).toBeVisible();
  await expect(page.getByText(/^Replay/)).toHaveCount(0);
});
