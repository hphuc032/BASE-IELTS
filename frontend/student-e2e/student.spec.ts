import { expect, test, type Page } from "@playwright/test";
import { createHash } from "node:crypto";
import { join } from "node:path";
import { checkWorkspaceWidths } from "../fixtures/m210-responsive";

function id(key: string) {
  return createHash("md5").update("m25:" + key).digest("hex")
    .replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5");
}

async function screenshot(page: Page, name: string) {
  const directory = process.env.BASE_M27_ARTIFACTS;
  if (!directory) throw new Error("Missing fixture evidence directory");
  await page.screenshot({ path: join(directory, name + ".png"), fullPage: true });
}

const passageId = id("passage:m25-passage");
const hiddenPassage = id("passage:m25-private");
const unknownId = "10000000-0000-0000-0000-000000000042";

test("anonymous Student traverses Catalog and sees original Reading and Exercise metadata", async ({ page }) => {
  const errors: string[] = [];
  page.on("pageerror", error => errors.push(error.name));
  page.on("console", message => {
    if (message.type() !== "error") return;
    const origin = message.location().url;
    const path = origin.startsWith("https://") ? new URL(origin).pathname : "(inline)";
    errors.push(message.text().slice(0, 300) + " " + path);
  });
  const publicResponses: number[] = [];
  page.on("response", response => {
    if (new URL(response.url()).pathname.startsWith("/api/v1/")) publicResponses.push(response.status());
  });

  await page.setViewportSize({ width: 1280, height: 900 });
  await page.goto("/student");
  await expect(page.getByRole("navigation", { name: "Student navigation" })).toBeVisible();
  await screenshot(page, "01-student-home");
  const artifacts = process.env.BASE_M27_ARTIFACTS;
  if (!artifacts) throw new Error("Missing fixture evidence directory");
  await checkWorkspaceWidths(page, "student-home", page.getByRole("navigation", { name: "Student navigation" }).getByRole("link", { name: "Courses", exact: true }), artifacts);
  const coursesLink = page.getByRole("navigation", { name: "Student navigation" }).getByRole("link", { name: "Courses", exact: true });
  await page.keyboard.press("Tab");
  await coursesLink.focus();
  await expect(coursesLink).toBeFocused();
  await expect(coursesLink).toHaveCSS("outline-style", "solid");
  await coursesLink.press("Enter");
  await expect(page.getByRole("heading", { name: "Courses", level: 1 })).toBeVisible();
  const resultsStatus = page.getByRole("status").filter({ hasText: /^\d+ results?\.$/ });
  const initialStatus = await resultsStatus.elementHandle();
  await page.getByRole("searchbox", { name: "Search" }).fill("%_");
  await page.getByRole("button", { name: "Search", exact: true }).click();
  const course = page.getByRole("link", { name: "ViỆt %_ Literacy", exact: true });
  await expect(course).toBeVisible();
  await expect(resultsStatus).toHaveText("1 result.");
  expect(await resultsStatus.evaluate((element, initial) => element === initial, initialStatus)).toBe(true);
  await expect(page.getByRole("link", { name: "Empty course", exact: true })).toHaveCount(0);
  await screenshot(page, "02-course-search");
  await checkWorkspaceWidths(page, "student-search", page.getByRole("searchbox", { name: "Search" }), artifacts);
  await course.click();
  await page.getByRole("link", { name: "Active level", exact: true }).click();
  await page.getByRole("link", { name: "Active lesson", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Active lesson", exact: true, level: 1 })).toBeVisible();

  const passage = page.getByRole("link", { name: "ViỆt đọc", exact: true });
  const placed = page.getByRole("link", { name: "m25-placed first", exact: true });
  await expect(placed).toBeVisible();
  await expect(passage).toBeVisible();
  const order = await placed.evaluate((item, title) => {
    const after = Array.from(document.links).find(link => link.textContent?.trim() === title);
    return after ? Boolean(item.compareDocumentPosition(after) & Node.DOCUMENT_POSITION_FOLLOWING) : false;
  }, "ViỆt đọc");
  expect(order).toBe(true);
  await screenshot(page, "03-lesson-reading");
  await checkWorkspaceWidths(page, "student-lesson", passage, artifacts);
  await passage.click();
  await expect(page.getByRole("heading", { name: "ViỆt đọc", exact: true, level: 1 })).toBeVisible();
  await expect(page.getByText("m25-passage paragraph 1", { exact: true })).toBeVisible();
  await expect(page.getByText("m25-passage paragraph 2", { exact: true })).toBeVisible();
  await expect(page.getByText(/PRIVATE_.+SENTINEL/)).toHaveCount(0);
  await screenshot(page, "04-original-passage");
  await checkWorkspaceWidths(page, "student-reading", page.getByRole("button", { name: "Exercises for this passage" }), artifacts);
  await page.getByRole("button", { name: "Exercises for this passage" }).click();
  await page.getByRole("link", { name: "m25-exercise first", exact: true }).click();
  await expect(page.getByRole("heading", { name: "m25-exercise first", exact: true, level: 1 })).toBeVisible();
  await expect(page.getByText(/Learning/i).first()).toBeVisible();
  await expect(page.getByText(/Exam/i).first()).toBeVisible();
  await expect(page.getByRole("button", { name: /start|submit/i })).toHaveCount(0);
  await expect(page.getByText(/PRIVATE_.+SENTINEL/)).toHaveCount(0);
  await screenshot(page, "05-exercise-information");
  await checkWorkspaceWidths(page, "student-exercise", page.getByRole("heading", { name: "m25-exercise first", level: 1 }), artifacts);

  for (const width of [820, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    await screenshot(page, "exercise-" + width);
  }

  await page.goto("/student/reading/" + hiddenPassage);
  await expect(page.getByText(/unavailable/i).first()).toBeVisible();
  await expect(page.getByText(/m25-private second/)).toHaveCount(0);
  await screenshot(page, "06-concealed-reading");
  await page.getByRole("link", { name: "BASE IELTS", exact: true }).click();
  await expect(page.getByRole("heading", { name: "BASE IELTS", exact: true })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "Student navigation" })).toHaveCount(0);
  expect(errors).toEqual([]);
  expect(publicResponses.filter(status => status >= 500)).toEqual([]);
  expect((await page.context().cookies()).some(cookie => /-AUTH$/.test(cookie.name))).toBe(false);
});

test("fixture ingress conceals protected paths and keeps public reads sessionless", async ({ request }) => {
  const exact = "/api/v1/reading/" + passageId;
  const visible = await request.get(exact);
  expect(visible.status()).toBe(200);
  expect(visible.headers()["cache-control"]).toContain("no-store");
  expect(visible.headers()["set-cookie"]).toBeUndefined();
  const content = await visible.json();
  expect(content.data.paragraphs.map((part: { body: string }) => part.body))
    .toEqual(["m25-passage paragraph 1", "m25-passage paragraph 2"]);
  const prefixed = "/api/v1/reading/";
  const hidden = await request.get(prefixed + hiddenPassage);
  const missing = await request.get(prefixed + unknownId);
  expect(hidden.status()).toBe(404);
  expect(missing.status()).toBe(404);
  const shape = async (response: typeof hidden) => {
    const body = await response.json();
    expect(body.error.traceId).toMatch(/^[a-f0-9-]{36}$/);
    return [body.error.code, body.error.message, body.error.details];
  };
  expect(await shape(hidden)).toEqual(await shape(missing));
  expect((await request.get("/api/v1/public/courses?size=51")).status()).toBe(400);
  expect((await request.get("/api/v1/teacher/courses")).status()).toBe(404);
  expect((await request.post(exact)).status()).toBe(404);
});

test("genuine pending M1 browser and anonymous browser receive identical public projections", async ({ page, request }) => {
  test.skip(!process.env.BASE_M27_IDENTITY_ORIGIN, "Dedicated M1 process required for genuine PENDING verification");
  await page.goto("/account/register");
  const registration = await page.evaluate(async email => {
    const token = await fetch("/api/v1/auth/csrf?scope=PREAUTH", { cache: "no-store" });
    if (!token.ok) return token.status;
    const { data } = await token.json();
    const result = await fetch("/api/v1/auth/register", {
      method: "POST",
      headers: { "X-CSRF-TOKEN": data.token, "Content-Type": "application/json" },
      body: JSON.stringify({ email, displayName: "Student Fixture Pending" }),
    });
    return result.status;
  }, "student-fixture-pending@identity-test.invalid");
  expect(registration).toBe(202);
  const cookieNames = async () => (await page.context().cookies()).map(cookie => cookie.name).sort();
  const before = await cookieNames();
  expect(before).toContain("__Secure-BASEIELTS-PREAUTH");
  expect(before).not.toContain("__Secure-BASEIELTS-AUTH");
  for (const path of ["/api/v1/reading/" + passageId, "/api/v1/reading/" + hiddenPassage]) {
    const responseObserved = page.waitForResponse(response => new URL(response.url()).pathname === path);
    const observedBody = await page.evaluate(async target => (await fetch(target, { cache: "no-store" })).json(), path);
    const browser = await responseObserved;
    const anonymous = await request.get(path);
    expect(browser.status()).toBe(anonymous.status());
    expect(browser.headers()["cache-control"]).toContain("no-store");
    expect((await browser.allHeaders())["set-cookie"]).toBeUndefined();
    const expected = await anonymous.json();
    if (expected.error) {
      expect(observedBody.error.code).toBe(expected.error.code);
      expect(observedBody.error.message).toBe(expected.error.message);
    } else expect(observedBody).toEqual(expected);
  }
  expect(await cookieNames()).toEqual(before);
  expect((await page.request.get("/api/v1/users/me")).status()).toBe(401);
});
