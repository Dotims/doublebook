import AxeBuilder from "@axe-core/playwright";
import { expect, type Page, test } from "@playwright/test";

const panel = (page: Page) => page.getByRole("region", { name: "Your seats" });

async function findSeats(page: Page, count: string) {
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  const size = page.getByRole("group", { name: "Seats together" });
  await size.getByRole("radio", { name: count }).check();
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
  await payOneSeat(page, "takes the money and hangs");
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

test("whatever the provider can do is readable in full", async ({ page }) => {
  await findSeats(page, "1");
  await page.getByRole("button", { name: "Hold 1 seat" }).click();
  const provider = page.getByLabel("The payment provider");
  await expect(provider).toBeVisible();
  for (const width of [1100, 390, 320]) {
    await page.setViewportSize({ width, height: 800 });
    const cut = await provider.evaluate((select: HTMLSelectElement) =>
      [...select.options]
        .filter((option) => {
          const free = select.cloneNode() as HTMLSelectElement;
          free.append(option.cloneNode(true));
          free.style.cssText = "position: absolute; width: max-content; max-width: none";
          select.after(free);
          const needed = free.offsetWidth;
          free.remove();
          return needed > select.offsetWidth;
        })
        .map((option) => option.text),
    );
    expect(cut, `at ${width} px`).toEqual([]);
  }
  await page.getByRole("button", { name: "Let it go" }).click();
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

test("every seat stands out from the floor in both themes", async ({ page }) => {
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
      const between = (name: string, floor: string) => {
        const [a, b] = [luminance(name), luminance(floor)];
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
      };
      // The floor of a section is painted while it is open. A held seat has an outline in ink.
      return ["--ground", "--paint"].map((floor) => ({
        seats: ["--free", "--ink", "--sold", "--you-ring"].map((name) => between(name, floor)),
        rowNumbers: between("--muted", floor),
      }));
    });
    for (const { seats, rowNumbers } of contrast) {
      for (const seat of seats) expect(seat).toBeGreaterThanOrEqual(3);
      expect(rowNumbers).toBeGreaterThanOrEqual(4.5);
    }
  }
});

test("the name of a seat does not stay behind when a section opens", async ({ page, isMobile }) => {
  test.skip(isMobile, "A finger does not rest on the map.");
  await page.goto("/sale");
  await expect(page.getByText("This map is live.")).toBeVisible();
  const tip = page.locator(".map-tip");
  const name = async () => ((await tip.isVisible()) ? tip.innerText() : "");
  const map = await page.getByRole("application").boundingBox();
  if (!map) throw new Error("Not on the page");
  const mouse = { x: Math.round(map.x + map.width * 0.45), y: 0 };
  // Down from the top of the map, to the first seat there.
  for (mouse.y = Math.round(map.y); !(await tip.isVisible()); mouse.y += 4) {
    expect(mouse.y).toBeLessThan(map.y + map.height / 2);
    await page.mouse.move(mouse.x, mouse.y);
  }
  mouse.y -= 4;
  const before = await name();

  await page.mouse.down();
  await page.mouse.up();
  await expect(page.getByRole("button", { name: "Show the whole hall" })).toBeVisible();
  await page.waitForTimeout(1200);
  const after = await name();
  expect(after).not.toBe(before);
  if (after) {
    const box = await tip.boundingBox();
    if (!box) throw new Error("Not on the page");
    expect(Math.abs(box.x + box.width / 2 - mouse.x)).toBeLessThan(30);
    expect(Math.abs(box.y + box.height - mouse.y)).toBeLessThan(50);
  }
  await page.mouse.move(mouse.x + 1, mouse.y);
  await page.mouse.move(mouse.x, mouse.y);
  expect(await name()).toBe(after);
});

test("the numbers leave room for the button beside an open section", async ({ page, isMobile }) => {
  test.skip(isMobile, "On a phone an open section covers the numbers.");
  await page.setViewportSize({ width: 1100, height: 688 });
  await page.goto("/sale");
  await page.getByRole("button", { name: "Open section B, €150 a seat" }).click();
  await page.waitForTimeout(800);

  const button = await page.getByRole("button", { name: "Show the whole hall" }).boundingBox();
  const numbers = await page.locator(".legend li").all();
  expect(numbers).toHaveLength(4);
  for (const number of numbers) {
    const box = await number.boundingBox();
    if (!box || !button) throw new Error("Not on the page");
    const beside = box.x >= button.x + button.width || button.x >= box.x + box.width;
    const below = box.y >= button.y + button.height || button.y >= box.y + box.height;
    expect(beside || below).toBe(true);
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
