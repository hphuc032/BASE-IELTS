import { expect, test, type Page } from "@playwright/test";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { checkWorkspaceWidths } from "../fixtures/m210-responsive";

function fixture(name: string) {
  const value = process.env["BASE_M26_" + name];
  if (!value) throw new Error("Missing fixture setting " + name);
  return value;
}

async function activate(page: Page, tokenName: string) {
  await page.goto("/account/login");
  const status = await page.evaluate(async ({ token, newPassword }) => {
    const csrf = await fetch("/api/v1/auth/csrf?scope=PREAUTH", { cache: "no-store" });
    if (!csrf.ok) return csrf.status;
    const body = await csrf.json();
    const response = await fetch("/api/v1/auth/verify-email", {
      method: "POST",
      headers: { "X-CSRF-TOKEN": body.data.token, "Content-Type": "application/json" },
      body: JSON.stringify({ token, newPassword }),
    });
    return response.status;
  }, { token: fixture(tokenName), newPassword: fixture("BROWSER_PASSWORD") });
  expect(status).toBe(204);
}

async function signIn(page: Page, emailName: string) {
  await page.goto("/teacher");
  await page.getByRole("link", { name: "Staff sign-in" }).click();
  await page.getByLabel("Email address").fill(fixture(emailName));
  await page.getByLabel("Password", { exact: true }).fill(fixture("BROWSER_PASSWORD"));
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
}

async function capture(page: Page, name: string) {
  await page.screenshot({ path: join(fixture("ARTIFACTS"), name + ".png"), fullPage: true });
}

async function checkWidth(page: Page, width: number, height: number, screenshot: string) {
  await page.setViewportSize({ width, height });
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
  await capture(page, screenshot);
}

function nextResponse(page: Page, method: string, path: string) {
  return page.waitForResponse(response => response.request().method() === method
    && new URL(response.url()).pathname === path);
}

async function editAndPublishPassage(page: Page) {
  const navigation = page.getByRole("navigation", { name: "Staff navigation" });
  await navigation.getByRole("link", { name: "Reading" }).click();
  await expect(page.getByRole("heading", { name: "Reading", exact: true, level: 1 })).toBeVisible();
  await page.getByRole("button", { name: "New passage" }).click();
  await page.getByLabel("Slug", { exact: true }).fill("city-gardens");
  await page.getByLabel("Title", { exact: true }).fill("City gardens");
  const created = nextResponse(page, "POST", "/api/v1/teacher/reading");
  await page.getByRole("button", { name: "Create passage", exact: true }).click();
  const creation = await created;
  expect(creation.status()).toBe(201);
  const { stableId, editionId } = (await creation.json()).data;
  const root = "/api/v1/teacher/reading/" + stableId;
  const draft = root + "/drafts/" + editionId;
  const add = page.getByRole("button", { name: "Add paragraph", exact: true });
  await add.click();
  await add.click();
  await page.getByLabel("Paragraph 1 text").fill("Community gardens give residents a place to grow food.");
  await page.getByLabel("Paragraph 2 text").fill("The volunteers also share practical lessons about soil.");
  await page.getByRole("button", { name: "Add translation" }).first().click();
  await page.getByLabel("Translation 1 language").fill("vi");
  await page.getByLabel("Translation 1 text").fill("Vườn cộng đồng là nơi cư dân trồng thực phẩm.");
  const save = page.getByRole("button", { name: "Save draft", exact: true });
  const firstSave = nextResponse(page, "PUT", draft);
  await save.click();
  const first = await firstSave;
  expect(first.status()).toBe(200);
  const firstDraft = (await first.json()).data;
  expect(firstDraft.paragraphs).toHaveLength(2);
  const paragraph = firstDraft.paragraphs[0].paragraphId;
  expect(paragraph).toMatch(/^[a-f0-9-]{36}$/);

  await page.getByRole("button", { name: "Move paragraph 1 down" }).click();
  const secondSave = nextResponse(page, "PUT", draft);
  await save.click();
  const second = await secondSave;
  expect(second.status()).toBe(200);
  expect(second.headers().etag).not.toBe(first.headers().etag);
  expect((await second.json()).data.paragraphs[1].paragraphId).toBe(paragraph);
  const readingPreview = nextResponse(page, "GET", draft + "/preview");
  await page.getByRole("button", { name: "Open preview" }).click();
  expect((await readingPreview).status()).toBe(200);
  const previewCard = page.getByRole("heading", { name: "Passage preview", exact: true }).locator("..");
  await expect(previewCard.getByText("The volunteers also share practical lessons about soil.", { exact: true })).toBeVisible();
  await capture(page, "04-passage-editor");
  await checkWorkspaceWidths(page, "staff-passage", page.getByRole("button", { name: "Save draft", exact: true }), fixture("ARTIFACTS"));
  await checkWidth(page, 390, 844, "passage-390");
  await page.setViewportSize({ width: 1280, height: 900 });

  await page.getByRole("button", { name: "Manage placement" }).click();
  await page.getByLabel("Placement course").selectOption({ label: "Reading Foundations revised" });
  await page.getByLabel("Placement level").selectOption({ label: "Intermediate" });
  await page.getByLabel("Placement lesson").selectOption({ label: "Finding the main idea" });
  const placed = nextResponse(page, "PUT", root + "/placement");
  await page.getByRole("button", { name: "Assign first placement" }).click();
  expect((await placed).status()).toBe(200);
  await expect(page.getByText("Placement saved at position 1.")).toBeVisible();

  const publish = page.getByRole("button", { name: "Publish draft", exact: true });
  await publish.click();
  await checkWorkspaceWidths(page, "staff-publication-confirm", page.getByRole("button", { name: "Confirm publish", exact: true }), fixture("ARTIFACTS"));
  await page.keyboard.press("Escape");
  await expect(page.getByRole("dialog")).toHaveCount(0);
  await expect(publish).toBeFocused();
  await publish.press("Enter");
  const intents: string[] = [];
  page.on("request", request => {
    if (request.method() === "POST" && new URL(request.url()).pathname === draft + "/publish") {
      intents.push(request.headers()["publication-operation-id"]);
    }
  });
  await writeFile(join(fixture("ARTIFACTS"), "drop-next-publication-receipt"), "", { flag: "wx" });
  await page.getByRole("button", { name: "Confirm publish" }).click();
  await expect(page.getByText(/Publication outcome unknown/)).toBeVisible();
  expect(intents).toHaveLength(1);
  expect(intents[0]).toMatch(/^[a-f0-9-]{36}$/);
  await expect(page.getByLabel("Publication operation ID")).toHaveValue(intents[0]);
  await page.reload();
  await expect(page.getByText(/Publication outcome unknown/)).toBeVisible();
  await expect(page.getByLabel("Publication operation ID")).toHaveValue(intents[0]);
  const lookedUp = page.waitForResponse(response => {
    const url = new URL(response.url());
    return response.request().method() === "GET" && url.pathname === root + "/publications"
      && url.searchParams.get("operationId") === intents[0];
  });
  await page.getByRole("button", { name: "Check receipt" }).click();
  const receipt = await lookedUp;
  expect(receipt.status()).toBe(200);
  const committed = (await receipt.json()).data;
  expect(committed.operationId).toBe(intents[0]);
  expect(committed.outcome).toBe("COMMITTED");
  expect(committed.result.editionId).toBe(editionId);
  await expect(page.getByText(/Publication committed/)).toBeVisible();
  expect(intents).toHaveLength(1);
  await capture(page, "06-publication-recovery");
  await checkWorkspaceWidths(page, "staff-publication-recovery", page.getByRole("button", { name: "Check receipt" }), fixture("ARTIFACTS"));
  return { stableId: String(stableId), editionId: String(editionId), paragraph: String(firstDraft.paragraphs[1].paragraphId) };
}

async function editExercise(page: Page, passage: Awaited<ReturnType<typeof editAndPublishPassage>>) {
  await page.getByRole("navigation", { name: "Staff navigation" }).getByRole("link", { name: "Exercises" }).click();
  await expect(page.getByRole("heading", { name: "Exercises", exact: true, level: 1 })).toBeVisible();
  await page.getByRole("button", { name: "New exercise" }).click();
  await page.getByLabel("Slug", { exact: true }).fill("city-gardens-exercise");
  await page.getByLabel("Title", { exact: true }).fill("City gardens practice");
  await page.getByRole("combobox", { name: "Passage", exact: true }).selectOption(passage.stableId);
  await page.getByRole("combobox", { name: "Passage edition", exact: true }).selectOption(passage.editionId);
  await page.getByLabel("Exam", { exact: true }).check();
  await page.getByLabel("Exam duration (seconds)").fill("120");
  const historyReads: string[] = [];
  page.on("request", request => {
    const url = new URL(request.url());
    if (request.method() === "GET" && /\/api\/v1\/teacher\/exercises\/[a-f0-9-]+\/publications$/.test(url.pathname)) {
      historyReads.push(url.pathname);
    }
  });
  const created = nextResponse(page, "POST", "/api/v1/teacher/exercises");
  await page.getByRole("button", { name: "Create exercise", exact: true }).click();
  const creation = await created;
  expect(creation.status()).toBe(201);
  const { stableId, editionId, passageVersionId, examDurationSeconds } = (await creation.json()).data;
  expect(passageVersionId).toBe(passage.editionId);
  expect(examDurationSeconds).toBe(120);
  await expect(page.getByRole("heading", { name: "No frozen editions", exact: true })).toBeVisible();

  const draft = "/api/v1/teacher/exercises/" + stableId + "/drafts/" + editionId;
  await page.getByRole("button", { name: "Add group", exact: true }).click();
  await page.getByRole("button", { name: "Add question", exact: true }).click();
  const prompt = "What do the volunteers share?";
  const explanation = "The second passage sentence provides the answer.";
  await page.getByRole("combobox", { name: "Question 1 type", exact: true }).selectOption("MULTIPLE_CHOICE_SINGLE");
  await page.getByLabel("Question 1 prompt").fill(prompt);
  await page.getByLabel("Question 1 points").fill("1.25");
  await page.getByLabel("Option 1", { exact: true }).fill("Practical lessons");
  await page.getByLabel("Option 2", { exact: true }).fill("Train schedules");
  await page.getByRole("combobox", { name: "Correct option", exact: true }).selectOption({ label: "Option 1 · Practical lessons" });
  await page.getByLabel("Private explanation").fill(explanation);
  await page.getByRole("button", { name: "Add Evidence", exact: true }).click();
  await page.getByRole("combobox", { name: "Evidence 1 paragraph", exact: true }).selectOption(passage.paragraph);

  const saved = nextResponse(page, "PUT", draft);
  await page.getByRole("button", { name: "Save draft", exact: true }).click();
  const save = await saved;
  expect(save.status()).toBe(200);
  const draftDto = (await save.json()).data;
  expect(draftDto.passageVersionId).toBe(passage.editionId);
  const question = draftDto.groups[0].questions[0];
  expect(question.type).toBe("MULTIPLE_CHOICE_SINGLE");
  expect(question.points).toBe(1.25);
  expect(question.evidence[0].paragraphId).toBe(passage.paragraph);
  const previewed = nextResponse(page, "GET", draft + "/preview");
  await page.getByRole("button", { name: "Open preview" }).click();
  const preview = await previewed;
  expect(preview.status()).toBe(200);
  const sanitized = (await preview.json()).data.groups[0].questions[0];
  expect(sanitized.prompt).toBe(prompt);
  for (const field of ["marking", "explanation", "evidence", "points"]) expect(sanitized).not.toHaveProperty(field);
  await expect(page.getByRole("heading", { name: "Exercise preview" })).toBeVisible();
  await expect(page.getByRole("region", { name: "Preview group 1" }).getByText(prompt)).toBeVisible();
  await capture(page, "05-exercise-editor");
  await checkWorkspaceWidths(page, "staff-exercise", page.getByRole("button", { name: "Save draft", exact: true }), fixture("ARTIFACTS"));
  await checkWidth(page, 390, 844, "exercise-390");
  await page.setViewportSize({ width: 1280, height: 900 });
  expect(historyReads).toEqual(["/api/v1/teacher/exercises/" + stableId + "/publications"]);
}

async function createCatalog(page: Page, kind: "course" | "level" | "lesson", name: string, key: string) {
  await page.getByRole("button", { name: "New " + kind }).click();
  await page.getByLabel(kind === "level" ? "Name" : "Title", { exact: true }).fill(name);
  await page.getByLabel(kind === "level" ? "Code" : "Slug", { exact: true }).fill(key);
  const created = page.waitForResponse(response => response.request().method() === "POST"
    && response.url().endsWith("/" + kind + "s"));
  await page.getByRole("button", { name: "Create " + kind, exact: true }).click();
  const response = await created;
  expect(response.status()).toBe(201);
  await expect(page.getByRole("heading", { name, exact: true })).toBeVisible();
  return { path: new URL(response.headers().location, response.url()).pathname, tag: response.headers().etag };
}

async function rejectStaleActorEdit(page: Page, coursePath: string) {
  const secondTab = await page.context().newPage();
  try {
    await activate(secondTab, "OTHER_STAFF_TOKEN");
  } finally { await secondTab.close(); }

  await signIn(page, "STAFF_EMAIL");
  await expect(page.getByRole("heading", { name: "Staff dashboard" })).toBeVisible();
  await page.goto(coursePath.replace(/^\/api\/v1/, ""));
  await expect(page.getByRole("heading", { name: "Reading Foundations revised", exact: true })).toBeVisible();
  await page.getByLabel("Title", { exact: true }).fill("Stale actor must not write");

  // Use the real login endpoint without a frontend broadcast to preserve the stale form.
  const preauth = await page.request.get("/api/v1/auth/csrf?scope=PREAUTH");
  expect(preauth.status()).toBe(200);
  const nextActor = await page.request.post("/api/v1/auth/login", {
    headers: { "X-CSRF-TOKEN": (await preauth.json()).data.token },
    data: { email: fixture("OTHER_STAFF_EMAIL"), password: fixture("BROWSER_PASSWORD") },
  });
  expect(nextActor.status()).toBe(200);
  expect((await page.request.get("/api/v1/users/me").then(response => response.json())).data.displayName).toBe("Second Staff Fixture");

  const attempt = nextResponse(page, "PATCH", coursePath);
  await page.getByRole("button", { name: "Save changes", exact: true }).click();
  const rejected = await attempt;
  expect(rejected.status()).toBe(403);
  expect((await rejected.json()).error.code).toBe("CSRF_INVALID");
  expect((await page.request.get(coursePath).then(response => response.json())).data.title).toBe("Reading Foundations revised");
}

test("staff browser manages Catalog, drafts and publication under the real M1 session", async ({ page, browser }) => {
  const applicationErrors: string[] = [];
  function routeLabel(value: string) {
    return value ? new URL(value).pathname.replace(/[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}/g, ":id") : "(no browser location)";
  }
  page.on("response", response => {
    if (response.status() === 404 || response.status() >= 500) {
      console.log("Staff browser HTTP", response.status(), response.request().method(), routeLabel(response.url()));
    }
  });
  page.on("pageerror", error => {
    const property = /(?:reading|setting) '([a-zA-Z0-9_-]+)'/.exec(error.message)?.[1];
    const reactCode = /Minified React error #(\d+)/.exec(error.message)?.[1];
    const category = [error.name, property, reactCode].filter(Boolean).join(" ");
    applicationErrors.push(category);
    console.error("Staff browser exception", category);
  });
  page.on("console", message => {
    if (message.type() !== "error") return;
    const frozenDraftRead = message.text().includes("status of 404")
      && /\/api\/v1\/teacher\/reading\/[a-f0-9-]+\/drafts\/[a-f0-9-]+$/.test(message.location().url);
    const interruptedReceipt = message.text().includes("net::ERR_CONTENT_LENGTH_MISMATCH")
      && /\/api\/v1\/teacher\/reading\/[a-f0-9-]+\/drafts\/[a-f0-9-]+\/publish$/.test(message.location().url);
    if (!frozenDraftRead && !interruptedReceipt && !/^Failed to load resource: (?:the server responded with a status of (?:401|403|412)\b|net::ERR_(?:EMPTY_RESPONSE|CONNECTION_RESET))/.test(message.text())) {
      const networkCode = /net::ERR_[A-Z_]+|status of \d{3}/.exec(message.text())?.[0];
      applicationErrors.push((networkCode ?? "unexpected browser console error") + " " + routeLabel(message.location().url));
    }
  });
  await page.goto("/teacher/courses");
  await expect(page.getByRole("link", { name: "Staff sign-in" })).toBeVisible();
  await expect(page.getByRole("button", { name: "New course" })).toHaveCount(0);
  expect((await page.request.get("/api/v1/teacher/courses")).status()).toBe(401);

  await activate(page, "STAFF_TOKEN");
  await signIn(page, "STAFF_EMAIL");
  await expect(page.getByRole("heading", { name: "Staff dashboard" })).toBeVisible();
  const auth = (await page.context().cookies()).find(cookie => cookie.name === "__Secure-BASEIELTS-AUTH");
  expect(Boolean(auth?.secure && auth.httpOnly && auth.path === "/api/v1" && auth.sameSite === "Lax")).toBe(true);
  const publicResponse = await page.request.get("/api/v1/public/courses");
  expect([401, 403, 404]).toContain(publicResponse.status());
  await page.reload();
  await expect(page.getByRole("heading", { name: "Staff dashboard" })).toBeVisible();
  await capture(page, "01-staff-dashboard");
  await checkWorkspaceWidths(page, "staff-dashboard", page.getByRole("navigation", { name: "Staff navigation" }).getByRole("link", { name: "Dashboard" }), fixture("ARTIFACTS"));

  const nav = page.getByRole("navigation", { name: "Staff navigation" });
  await nav.getByRole("link", { name: "Courses" }).click();
  await expect(page.getByRole("heading", { name: "Courses", exact: true, level: 1 })).toBeVisible();
  const course = await createCatalog(page, "course", "Reading Foundations", "reading-foundations");
  await capture(page, "02-course-management");
  await checkWorkspaceWidths(page, "staff-course", page.getByRole("button", { name: "New level", exact: true }), fixture("ARTIFACTS"));
  const level = await createCatalog(page, "level", "Intermediate", "intermediate");
  const lesson = await createCatalog(page, "lesson", "Finding the main idea", "main-idea");
  await capture(page, "03-lesson-navigation");
  await checkWorkspaceWidths(page, "staff-lesson", page.getByLabel("Title", { exact: true }), fixture("ARTIFACTS"));

  const unauthorized = await page.request.patch(course.path, {
    headers: { "If-Match": course.tag },
    data: { slug: "reading-foundations", title: "Unauthorized write", description: null, displayOrder: 1 },
  });
  expect(unauthorized.status()).toBe(403);

  const csrf = await page.request.get("/api/v1/auth/csrf?scope=AUTH");
  expect(csrf.ok()).toBe(true);
  const headers = { "X-CSRF-TOKEN": (await csrf.json()).data.token, "If-Match": course.tag };
  const values = { slug: "reading-foundations", title: "Reading Foundations revised", description: null, displayOrder: 1 };
  expect((await page.request.patch(course.path, { headers, data: values })).status()).toBe(200);
  expect((await page.request.patch(course.path, { headers, data: values })).status()).toBe(412);
  expect((await page.request.get(level.path)).ok()).toBe(true);
  expect((await page.request.get(lesson.path)).ok()).toBe(true);

  for (const viewport of [{ width: 820, height: 1000 }, { width: 390, height: 844 }]) {
    await nav.getByRole("link", { name: "Dashboard" }).click();
    await expect(page.getByRole("heading", { name: "Staff dashboard" })).toBeVisible();
    await checkWidth(page, viewport.width, viewport.height, "dashboard-" + viewport.width);
  }
  await page.setViewportSize({ width: 1280, height: 900 });
  await editExercise(page, await editAndPublishPassage(page));

  const learner = await browser.newPage({ ignoreHTTPSErrors: true, baseURL: fixture("BROWSER_ORIGIN") });
  try {
    await activate(learner, "LEARNER_TOKEN");
    await signIn(learner, "LEARNER_EMAIL");
    await expect(learner.getByText("Staff access is unavailable", { exact: true })).toBeVisible();
    expect((await learner.request.get(course.path)).status()).toBe(403);
  } finally { await learner.close(); }

  const second = await browser.newPage({ ignoreHTTPSErrors: true, baseURL: fixture("BROWSER_ORIGIN") });
  try {
    await signIn(second, "STAFF_EMAIL");
    await expect(second.getByRole("heading", { name: "Staff dashboard" })).toBeVisible();
    expect((await page.request.get(course.path)).status()).toBe(401);
    await page.reload();
    await expect(page.getByRole("link", { name: "Staff sign-in" })).toBeVisible();
  } finally { await second.close(); }
  await rejectStaleActorEdit(page, course.path);
  await page.reload();
  await expect(page.getByRole("heading", { name: "Reading Foundations revised", exact: true })).toBeVisible();
  await page.locator("summary").filter({ hasText: "Second Staff Fixture" }).click();
  const signedOut = nextResponse(page, "POST", "/api/v1/auth/logout");
  await page.getByRole("button", { name: "Sign out", exact: true }).click();
  const logout = await signedOut;
  expect(logout.status()).toBe(204);
  expect(logout.headers()["set-cookie"]).toBeUndefined();
  await expect(page.getByRole("link", { name: "Staff sign-in" })).toBeVisible();
  // The accepted M1 endpoint revokes the server-side session without rewriting its cookie.
  expect((await page.context().cookies()).some(cookie => cookie.name === "__Secure-BASEIELTS-AUTH")).toBe(true);
  expect((await page.request.get("/api/v1/users/me")).status()).toBe(401);
  expect((await page.request.get(course.path)).status()).toBe(401);
  expect(await page.evaluate(() => Object.keys(sessionStorage).some(key => key.startsWith("base-ielts-staff-receipt:")))).toBe(false);
  expect(applicationErrors).toEqual([]);
});
