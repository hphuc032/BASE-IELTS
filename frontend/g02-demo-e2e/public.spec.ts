import { expect, test, type Page } from "@playwright/test";
import { createCatalog, createExercise, createPassage, placePassage, publish } from "../m28-e2e/author";
import { api, authCsrf, data, draftPath, forbidPrivate, original, setting, staffApi, staffPage, title, type Published } from "../m28-e2e/fixture";

async function publicRead(page: Page, path: string, status: number) {
  const response = await page.request.get(path);
  expect(response.status()).toBe(status);
  expect(response.headers()["cache-control"]).toContain("no-store");
  expect(response.headers()["set-cookie"]).toBeUndefined();
  const body = await response.json();
  forbidPrivate(body);
  return body;
}

async function signIn(page: Page, email: string, password: string, staff: boolean) {
  if (!email.endsWith(".invalid")) throw new Error("Use synthetic credentials for the dedicated Demo database");
  if (staff) {
    await page.goto("/teacher");
    await page.getByRole("link", { name: "Staff sign-in" }).click();
  } else {
    await page.goto("/account/login");
  }
  await page.getByLabel("Email address").fill(email);
  try {
    await page.getByLabel("Password", { exact: true }).fill(password);
  } catch {
    throw new Error("Unable to fill the synthetic sign-in password field");
  }
  const login = page.waitForResponse(response => new URL(response.url()).pathname === api + "/auth/login");
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  expect((await login).status()).toBe(200);
  if (staff) await expect(page.getByRole("heading", { name: "Staff dashboard", exact: true })).toBeVisible();
}

async function measureRead(page: Page, path: string, status: number) {
  const durations: number[] = [];
  for (let index = 0; index < 20; index++) {
    const started = performance.now();
    const reply = await page.request.get(path);
    await reply.body();
    durations.push(performance.now() - started);
    expect(reply.status()).toBe(status);
    await reply.dispose();
  }
  durations.sort((left, right) => left - right);
  return { n: durations.length, p95Ms: durations[18].toFixed(2), p99Ms: durations[19].toFixed(2) };
}

test("staff publishes via the signed gateway and anonymous Edge sees only approved projections", async ({ page: staff, browser, baseURL }) => {
  const student = await browser.newPage({ baseURL, ignoreHTTPSErrors: false });
  try {
    expect((await student.request.get("/_demo/ready")).status()).toBe(404);
    expect((await student.request.get(staffApi + "/courses")).status()).toBe(401);
    await signIn(staff, setting("BASE_M26_STAFF_EMAIL"), setting("BASE_M26_BROWSER_PASSWORD"), true);
    const authCookie = (await staff.context().cookies(new URL(api + "/users/me", baseURL).href))
      .find(cookie => cookie.name === "__Secure-BASEIELTS-AUTH");
    if (!authCookie) throw new Error("Expected an authenticated cookie");
    const { domain, secure, httpOnly, sameSite, path } = authCookie;
    expect({ domain, secure, httpOnly, sameSite, path }).toEqual({ domain: new URL(baseURL!).hostname, secure: true, httpOnly: true, sameSite: "Lax", path: "/api/v1" });
    const catalog = await createCatalog(staff);
    const course = staffApi + "/courses/" + catalog.courseId;
    const edit = { slug: "m28-exact-course", title: "Rejected edit", description: null, displayOrder: 1 };
    expect((await staff.request.patch(course, { headers: { Origin: baseURL!, "If-Match": '"1"' }, data: edit })).status()).toBe(403);
    expect((await staff.request.patch(course, {
      headers: { Origin: "https://unrelated-demo-origin.invalid", "If-Match": '"1"', "X-CSRF-TOKEN": await authCsrf(staff) },
      data: edit,
    })).status()).toBe(403);

    const passage = await createPassage(staff);
    await staff.context().setExtraHTTPHeaders({ Origin: baseURL! });
    await placePassage(staff, passage, catalog.lessonId);
    const readingPath = api + "/reading/" + passage.stableId;
    const hidden = await publicRead(student, readingPath, 404);
    const missing = await publicRead(student, api + "/reading/00000000-0000-0000-0000-000000000001", 404);
    expect(hidden.error.code).toBe(missing.error.code);
    expect(hidden.error.message).toBe(missing.error.message);

    const publishPath = draftPath("reading", passage) + "/publish";
    await staff.goto(staffPage(draftPath("reading", passage)));
    let committed = false;
    let attempts = 0;
    await staff.route(url => url.pathname === publishPath, async route => {
      attempts++;
      const response = await route.fetch({ maxRetries: 0, maxRedirects: 0 });
      committed = response.ok();
      await response.dispose();
      await route.abort("connectionreset");
    });
    await staff.getByRole("button", { name: "Publish draft", exact: true }).click();
    await staff.getByRole("button", { name: "Confirm publish", exact: true }).click();
    await expect(staff.getByText(/Publication outcome unknown/)).toBeVisible();
    expect(committed).toBe(true);
    expect(attempts).toBe(1);
    const reading = await publicRead(student, readingPath, 200);
    expect(reading.data.paragraphs.map((paragraph: { body: string }) => paragraph.body)).toEqual([original.second, original.first]);
    const receiptResponse = staff.waitForResponse(response => new URL(response.url()).pathname === staffApi + "/reading/" + passage.stableId + "/publications");
    await staff.getByRole("button", { name: "Check receipt", exact: true }).click();
    const receipt = await data<{ outcome: string; result: Published }>(await receiptResponse);
    expect(receipt.outcome).toBe("COMMITTED");
    expect(receipt.result).toMatchObject({ stableId: passage.stableId, editionId: passage.editionId });
    await staff.getByRole("button", { name: "Clear receipt reference", exact: true }).click();

    const exercise = (await createExercise(staff, passage, "exercise")).dto;
    const exercisePath = api + "/exercises/" + exercise.stableId;
    await publicRead(student, exercisePath, 404);
    await publish(staff, "exercises", exercise);
    expect((await publicRead(student, exercisePath, 200)).data).toMatchObject({ id: exercise.stableId, title: title.exercise });
    await student.goto("/student");
    await student.getByRole("navigation", { name: "Student navigation" }).getByRole("link", { name: "Courses", exact: true }).click();
    const search = student.getByRole("searchbox", { name: "Search" });
    await search.fill(title.course);
    await search.press("Enter");
    await expect(student.getByRole("status").filter({ hasText: "1 result." })).toHaveText("1 result.");
    for (const name of [title.course, title.level, title.lesson, title.passage]) {
      await student.getByRole("link", { name, exact: true }).click();
    }
    await expect(student.getByRole("article", { name: title.passage }).locator("p")).toHaveText([original.second, original.first]);
    await student.getByRole("button", { name: "Exercises for this passage" }).click();
    await student.getByRole("link", { name: title.exercise, exact: true }).click();
    await expect(student.getByRole("heading", { name: title.exercise, exact: true, level: 1 })).toBeVisible();

    const learnerIds = new Set<string>();
    for (const account of [1, 2]) {
      const learner = await browser.newPage({ baseURL, ignoreHTTPSErrors: false });
      try {
        await signIn(learner, setting(`BASE_G02_STUDENT_${account}_EMAIL`), setting(`BASE_G02_STUDENT_${account}_PASSWORD`), false);
        const before = await data<{ id: string }>(await learner.request.get(api + "/users/me"));
        await publicRead(learner, readingPath, 200);
        await publicRead(learner, exercisePath, 200);
        expect((await learner.request.get(staffApi + "/courses")).status()).toBe(403);
        expect((await data<{ id: string }>(await learner.request.get(api + "/users/me"))).id).toBe(before.id);
        learnerIds.add(before.id);
      } finally {
        await learner.close();
      }
    }
    expect(learnerIds.size).toBe(2);

    const [staffTiming, studentTiming] = await Promise.all([
      measureRead(staff, course, 200), measureRead(student, readingPath, 200),
    ]);
    console.log("Demo HTTPS concurrency 2", JSON.stringify({ staff: staffTiming, student: studentTiming }));

    await staff.goto(staffPage(staffApi + "/exercises/" + exercise.stableId));
    await staff.getByRole("button", { name: "Withdraw", exact: true }).click();
    const withdraw = staff.waitForResponse(response => new URL(response.url()).pathname.endsWith("/withdraw"));
    await staff.getByRole("button", { name: "Confirm withdraw", exact: true }).click();
    expect((await withdraw).status()).toBe(204);
    await publicRead(student, exercisePath, 404);

    const replacement = await browser.newPage({ baseURL, ignoreHTTPSErrors: false });
    try {
      await signIn(replacement, setting("BASE_M26_STAFF_EMAIL"), setting("BASE_M26_BROWSER_PASSWORD"), true);
      expect((await staff.request.get(course)).status()).toBe(401);
      await replacement.locator(".staff-account summary").click();
      const logout = replacement.waitForResponse(response => new URL(response.url()).pathname === api + "/auth/logout");
      await replacement.getByRole("button", { name: "Sign out", exact: true }).click();
      expect((await logout).status()).toBe(204);
      expect((await replacement.request.get(course)).status()).toBe(401);
    } finally {
      await replacement.close();
    }
  } finally {
    await student.close();
  }
});
