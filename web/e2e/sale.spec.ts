import AxeBuilder from "@axe-core/playwright";
import { expect, type Page, test } from "@playwright/test";

const panel = (page: Page) => page.getByRole("region", { name: "Your seats" });

async function findSeats(page: Page, count: string) {
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  await page.getByLabel("Seats together").selectOption(count);
  await page.getByRole("button", { name: /^Find/ }).click();
  await expect(panel(page).getByRole("listitem")).toHaveCount(Number(count));
}

test("two seats are held, paid for and kept", async ({ page }) => {
  await findSeats(page, "2");
  await page.getByRole("button", { name: "Hold 2 seats" }).click();
  await expect(page.getByRole("timer")).toHaveAccessibleName(/seconds left to pay/);

  // A reload in the middle of the purchase must not lose the seats.
  await page.reload();
  await expect(page.getByRole("timer")).toBeVisible();
  await page.waitForTimeout(600);
  await page.getByRole("button", { name: /^Pay €/ }).click();
  await expect(panel(page).getByText("These seats are yours.")).toBeVisible();

  await page.reload();
  await expect(page.getByRole("heading", { name: "Your tickets" })).toBeVisible();
  await expect(page.locator(".ticket")).toHaveCount(2);
});

async function payOneSeat(page: Page, provider: string) {
  await findSeats(page, "1");
  await page.getByRole("button", { name: "Hold 1 seat" }).click();
  await page.getByLabel("The payment provider").selectOption({ label: provider });
  await page.waitForTimeout(600);
  await page.getByRole("button", { name: /^Pay €/ }).click();
}

const money = (page: Page) => page.getByRole("list", { name: "What happened to the money" });

test("a request that hangs does not keep the visitor waiting", async ({ page }) => {
  await payOneSeat(page, "takes the money and lets the first request hang");
  await expect(panel(page).getByText("This seat is yours.")).toBeVisible({ timeout: 2500 });
  await expect(money(page)).toContainText("Provider's notice: took €");
  await expect(money(page)).toContainText("Answer to request 2: took €");
  await expect(money(page)).toContainText("Request 1 got no answer");
});

test("half of the money buys nothing and goes back", async ({ page }) => {
  await payOneSeat(page, "takes only half of the money");
  await expect(panel(page).getByText("Your money went back.")).toBeVisible();
  await expect(money(page)).toContainText(
    /(Provider answers|Answer to request \d)(, \d+ times)?: took €[\d.]+ of €/,
  );
  await expect(money(page)).toContainText(
    /(Provider answers|Answer to request \d)(, \d+ times)?: sent €[\d.]+ back/,
  );

  await page.getByRole("button", { name: "Choose seats again" }).click();
  await expect(page.getByRole("button", { name: /^(Find|Hold)/ })).toBeVisible();
  await expect(page.getByRole("heading", { name: /^Your ticket/ })).toHaveCount(0);
});

test("a sale that does not answer is asked again for the same seats", async ({ page }) => {
  const keys: (string | undefined)[] = [];
  await page.route("**/api/v1/events/*/holds", async (route) => {
    keys.push(route.request().headers()["idempotency-key"]);
    // The first request arrives, but its answer is lost. The second one finds no database.
    if (keys.length === 1) await route.fetch();
    if (keys.length < 3) {
      await route.fulfill({ status: 503, json: { status: 503, code: "UNAVAILABLE" } });
    } else {
      await route.continue();
    }
  });
  await findSeats(page, "2");

  await page.getByRole("button", { name: "Hold 2 seats" }).click();
  await expect(page.getByText("The sale does not answer. Asking again.")).toBeVisible();

  await expect(page.getByRole("timer")).toBeVisible();
  await expect(page.getByText("The sale does not answer")).toHaveCount(0);
  expect(new Set(keys).size).toBe(1);
});

test("a payment goes on while the page is loaded again", async ({ page }) => {
  await payOneSeat(page, "needs 2 seconds");
  await expect(money(page)).toContainText("Waiting for the provider");
  await page.waitForTimeout(500);
  await page.reload();
  await expect(panel(page).getByText("This seat is yours.")).toBeVisible();
  await expect(page.locator(".ticket")).toHaveCount(1);
});

test("the payment passes the accessibility rules in both themes", async ({ page }) => {
  const problems = async () => {
    const found: string[] = [];
    for (const colorScheme of ["light", "dark"] as const) {
      await page.emulateMedia({ colorScheme, reducedMotion: "reduce" });
      await page.waitForTimeout(100);
      const { violations } = await new AxeBuilder({ page }).analyze();
      found.push(...violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target).join(" ")}`));
    }
    return found;
  };
  await findSeats(page, "1");
  await page.getByRole("button", { name: "Hold 1 seat" }).click();
  await expect(page.getByRole("timer")).toBeVisible();
  expect(await problems()).toEqual([]);

  await page.getByLabel("The payment provider").selectOption({ label: "declines the card" });
  await page.getByRole("button", { name: /^Pay €/ }).click();
  await expect(panel(page).getByText("The payment did not go through.")).toBeVisible();
  expect(await problems()).toEqual([]);
});

/** Walks to a seat such as "A row 3 seat 18". The arrow keys start at the best seat of the hall. */
async function pointAt(page: Page, seat: string) {
  const [, row, col] = seat.match(/^A row (\d+) seat (\d+)/) ?? [];
  const map = page.getByRole("application");
  await map.focus();
  await map.press("ArrowUp");
  for (let i = 1; i < Number(row); i++) await map.press("ArrowUp");
  const sideways = Number(col) - 21;
  for (let i = 0; i < Math.abs(sideways); i++) {
    await map.press(sideways > 0 ? "ArrowRight" : "ArrowLeft");
  }
  return page.locator(".map-tip");
}

test("another visitor sees a seat being taken and let go", async ({ page, browser }) => {
  await findSeats(page, "1");
  const seat = await panel(page).getByRole("listitem").locator("span").first().innerText();
  const other = await (await browser.newContext()).newPage();
  await other.goto("/sale");
  await expect(other.getByText("This map is live.")).toBeVisible();
  const tip = await pointAt(other, seat);
  await expect(tip).toHaveText(`${seat}, €170`);

  await page.getByRole("button", { name: "Hold 1 seat" }).click();
  await expect(page.getByRole("timer")).toBeVisible();
  await expect(tip).toHaveText(`${seat}, somebody is deciding`);

  await page.getByRole("button", { name: "Let it go" }).click();
  await expect(tip).toHaveText(`${seat}, €170`);
  await other.context().close();
});

test("a seat is chosen with the keyboard alone", async ({ page }) => {
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  const map = page.getByRole("application");
  await map.focus();
  await map.press("ArrowUp");
  for (let i = 0; i < 24; i++) await map.press("ArrowUp");
  const spoken = page.locator("[aria-live=assertive]");
  await expect(spoken).toContainText("A row 25 seat 21");

  for (let i = 0; i < 20 && !(await spoken.innerText()).includes("€"); i++) {
    await map.press("ArrowRight");
  }
  await map.press("Enter");
  await expect(panel(page).getByRole("listitem")).toHaveCount(1);
  await map.press("Escape");
  await expect(page.getByRole("button", { name: "Show the whole hall" })).toHaveCount(0);
});

test("going back closes the section before it leaves the page", async ({ page }) => {
  await page.goto("/sale");
  await page.getByRole("button", { name: "Open section B, €150 a seat" }).click();
  await expect(page.getByRole("button", { name: "Show the whole hall" })).toBeVisible();

  await page.goBack();
  await expect(page.getByRole("button", { name: "Show the whole hall" })).toHaveCount(0);
  expect(new URL(page.url()).pathname).toBe("/sale");
});

test("nothing has the focus before the visitor asks for it", async ({ page }) => {
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  expect(await page.evaluate(() => document.activeElement?.tagName)).toBe("BODY");
});

test("every colour of the map stands out from the background in both themes", async ({ page }) => {
  await page.goto("/sale");
  for (const colorScheme of ["light", "dark"] as const) {
    await page.emulateMedia({ colorScheme });
    const contrast = await page.evaluate(() => {
      const style = getComputedStyle(document.documentElement);
      const luminance = (name: string) => {
        const [r, g, b] = (style.getPropertyValue(name).match(/[\d.]+/g) ?? []).map((value) => {
          const part = Number(value) / 255;
          return part <= 0.04045 ? part / 12.92 : ((part + 0.055) / 1.055) ** 2.4;
        });
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
      };
      const against = (name: string) => {
        const [a, b] = [luminance(name), luminance("--ground")];
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
      };
      return {
        seats: ["--free", "--held", "--sold", "--you"].map(against),
        rowNumbers: against("--muted"),
      };
    });
    for (const seat of contrast.seats) expect(seat).toBeGreaterThanOrEqual(3);
    expect(contrast.rowNumbers).toBeGreaterThanOrEqual(4.5);
  }
});

test("without motion a section opens at once", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  const section = page.getByRole("button", { name: /^Open section B/ });
  const before = await section.boundingBox();
  await section.click();
  await page.evaluate(
    () => new Promise((done) => requestAnimationFrame(() => setTimeout(done, 60))),
  );
  const opened = await section.boundingBox();
  await page.waitForTimeout(600);

  expect(opened).not.toEqual(before);
  expect(await section.boundingBox()).toEqual(opened);
});
