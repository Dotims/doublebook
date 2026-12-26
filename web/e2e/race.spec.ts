import { expect, type Page, test } from "@playwright/test";

/** The page gets this race instead of the latest one. The winner does not manage to pay. */
async function showUnpaidRace(page: Page, endMs: number) {
  const shot = { startMs: 0, coreMs: 1, endMs, refusedBy: "", phases: { look: 1, claim: 1 } };
  const steps = [
    { type: "start", data: { eventId: 1, buyers: 2 } },
    { type: "shot", data: { ...shot, buyer: 0, status: 201, code: "" } },
    { type: "shot", data: { ...shot, buyer: 1, status: 409, code: "SEATS_TAKEN" } },
    { type: "checkout", data: { copy: 1, startMs: 9, endMs: 12, status: 502, code: "NO_ANSWER" } },
    { type: "seat", data: { status: "HELD", version: 1, tickets: 0 } },
    {
      type: "verdict",
      data: {
        obstacle: null,
        newViolations: 0,
        eventsChecked: 1,
        requestsRead: 3,
        secondsAfterTheRace: 1,
      },
    },
  ];
  await page.route("**/api/v1/attacks/last-race", (route) =>
    route.fulfill({ body: steps.map((step) => JSON.stringify(step)).join("\n") }),
  );
  await page.goto("/");
}

test("a race ends with one winner and a verdict", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("status").first()).toContainText("The latest race");

  await page.getByLabel("How many at once").fill("150");
  await page.getByRole("button", { name: "Send 150 buyers" }).click();

  await expect(page.getByText(/^Replay, .* times slower/)).toBeVisible();
  await expect(page.getByText(/^Your race: 150 buyers, one seat/)).toBeVisible();
  await expect(page.locator(".group", { hasText: "got the seat" }).locator(".big")).toHaveText("1");
  await expect(
    page.getByText("They tried to pay 3 times at once and were charged once"),
  ).toBeVisible();
  await expect(page.getByText("Sold once.")).toBeVisible();

  await page.getByText("All 150 requests as a table").click();
  await expect(page.getByRole("cell", { name: "got the seat" })).toHaveCount(1);
  await expect(page.locator(".requests tbody tr")).toHaveCount(150);
});

test("the counters grow with the replay and end with the result", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("button", { name: "Send 200 buyers" }).click();

  const answered = await page.evaluate(async () => {
    const seen: number[] = [];
    while (!document.querySelector("[role=status]")?.textContent?.startsWith("Your race")) {
      const counters = [...document.querySelectorAll(".group .big")];
      seen.push(counters.reduce((sum, counter) => sum + Number(counter.textContent), 0));
      await new Promise(requestAnimationFrame);
    }
    return seen;
  });
  expect(answered[0]).toBe(0);
  expect(answered).toEqual(answered.toSorted((a, b) => a - b));
  expect(new Set(answered).size).toBeGreaterThan(10);

  await page.getByText("All 200 requests as a table").click();
  await expect(page.locator(".requests tbody tr")).toHaveCount(200);
  for (const outcome of ["got the seat", "stood in line and lost", "found it taken"]) {
    const rows = await page.getByRole("cell", { name: outcome }).count();
    await expect(page.locator(".group", { hasText: outcome }).locator(".big")).toHaveText(
      `${rows}`,
    );
  }
});

/** How much of the scale is painted in the frame in which so many buyers have their answer. */
const paintedAfter = (page: Page, answers: number) =>
  page.locator(".ended canvas").evaluate(async (canvas: HTMLCanvasElement, answers) => {
    canvas.scrollIntoView({ block: "center" });
    const answered = () =>
      [...document.querySelectorAll(".group .big")].reduce(
        (sum, counter) => sum + Number(counter.textContent),
        0,
      );
    do await new Promise(requestAnimationFrame);
    while (answered() < answers);
    const context = canvas.getContext("2d");
    if (!context) throw new Error("No 2d canvas");
    const { data } = context.getImageData(0, 0, canvas.width, canvas.height);
    return data.filter((value, i) => i % 4 === 3 && value > 0).length;
  }, answers);

test("people reach the scale one by one", async ({ page }) => {
  await page.goto("/");
  await expect(page.getByRole("status").first()).toContainText("The latest race");
  await page.getByRole("button", { name: "Send 200 buyers" }).click();
  await expect(page.getByText(/^Replay/)).toBeVisible();

  const early = await paintedAfter(page, 20);
  await expect(page.getByText(/^Your race/)).toBeVisible();
  await expect.poll(() => paintedAfter(page, 200)).toBeGreaterThan(early * 1.5);
});

test("a seat that nobody bought is not called sold", async ({ page }) => {
  await showUnpaidRace(page, 9);

  await expect(page.locator(".ruling")).toContainText("Not sold.");
  await expect(page.locator(".ruling")).not.toContainText("Sold once.");
});

test("a round value at the very end of the scale stays on the page", async ({ page }) => {
  await showUnpaidRace(page, 599);

  await expect(page.getByText("600 ms", { exact: true })).toBeVisible();
  const scale = await page.locator(".strip-axis").boundingBox();
  const label = await page.getByText("600 ms", { exact: true }).boundingBox();
  expect((label?.x ?? 0) + (label?.width ?? 0)).toBeLessThanOrEqual(
    (scale?.x ?? 0) + (scale?.width ?? 0),
  );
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
