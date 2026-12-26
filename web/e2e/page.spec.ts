import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";

for (const path of ["/", "/sale", "/nothing-here"]) {
  test(`${path} passes the accessibility rules in both themes`, async ({ page }) => {
    for (const colorScheme of ["light", "dark"] as const) {
      await page.emulateMedia({ colorScheme, reducedMotion: "reduce" });
      await page.goto(path);
      await page.waitForTimeout(1000);
      const { violations } = await new AxeBuilder({ page }).analyze();
      expect(violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target).join(" ")}`)).toEqual(
        [],
      );
    }
  });

  test(`${path} loads without errors and fits the screen`, async ({ page }) => {
    const problems: string[] = [];
    page.on("pageerror", (error) => problems.push(error.message));
    page.on("console", (message) => {
      const missingPage = path === "/nothing-here" && message.text().includes("404");
      if (message.type() === "error" && !missingPage) problems.push(message.text());
    });
    const overflow = () =>
      page.evaluate(
        () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
      );
    await page.goto(path);
    await page.waitForTimeout(1000);
    expect(await overflow()).toBeLessThanOrEqual(0);

    // A screenshot of the whole page makes the window a few pixels wide for a moment.
    await page.setViewportSize({ width: 16, height: 640 });
    await page.waitForTimeout(300);
    await page.setViewportSize({ width: 320, height: 640 });
    await page.waitForTimeout(300);
    expect(await overflow()).toBeLessThanOrEqual(0);
    expect(problems).toEqual([]);
  });
}

test("the house lights stay as the visitor left them", async ({ page }) => {
  await page.goto("/");
  const lights = page.getByRole("button", { name: "House lights" });
  const bar = page.locator('meta[name="theme-color"]').first();
  const wereUp = (await lights.getAttribute("aria-pressed")) === "true";
  const floor = wereUp ? "rgb(27, 14, 24)" : "rgb(243, 164, 139)";
  const seen = async () => {
    await expect(lights).toHaveAttribute("aria-pressed", String(!wereUp));
    await expect(page.locator("body")).toHaveCSS("background-color", floor);
    await expect(bar).toHaveAttribute("content", floor);
  };

  await lights.click();
  await seen();
  await page.reload();
  await seen();
});
