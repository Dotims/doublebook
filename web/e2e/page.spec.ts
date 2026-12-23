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
    await page.goto(path);
    await page.waitForTimeout(1000);
    const overflow = await page.evaluate(
      () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
    );
    expect(problems).toEqual([]);
    expect(overflow).toBeLessThanOrEqual(0);
  });
}
