import { expect, test, type Page, type Request } from "@playwright/test";
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { clonePassage, createCatalog, createExercise, createPassage, placePassage, publish } from "./author";
import {
  activateStaff, api, authCsrf, browserWidths, capture, confidential, data, draftPath, forbidPrivate, nextResponse,
  original, pendingCookies, pendingEmail, registerPending, setting, signIn, staffApi, staffPage, title,
  type Exercise, type Passage, type Published,
} from "./fixture";

function publicPath(kind: "reading" | "exercises", id: string) {
  return api + "/" + kind + "/" + id;
}

async function projection(page: Page, path: string, status = 200) {
  const response = await page.request.get(path);
  expect(response.status()).toBe(status);
  expect(response.headers()["cache-control"]).toContain("no-store");
  expect(response.headers()["set-cookie"]).toBeUndefined();
  const body = await response.json();
  forbidPrivate(body);
  return body;
}

async function reading(page: Page, id: string, expected: string[]) {
  const body = await projection(page, publicPath("reading", id));
  expect(body.data.id).toBe(id);
  expect(body.data.paragraphs.map((paragraph: { body: string }) => paragraph.body)).toEqual(expected);
}

async function exercise(page: Page, exerciseDto: Exercise, expectedTitle: string) {
  const body = await projection(page, publicPath("exercises", exerciseDto.stableId));
  expect(body.data).toMatchObject({
    id: exerciseDto.stableId, title: expectedTitle,
    modes: exerciseDto.availableModes, examDurationSeconds: exerciseDto.examDurationSeconds,
  });
}

async function studentBrowse(page: Page) {
  await page.goto("/student");
  await expect(page.getByRole("heading", { name: "Student home", exact: true })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "Staff navigation" })).toHaveCount(0);
  const nav = page.getByRole("navigation", { name: "Student navigation" });
  const courses = nav.getByRole("link", { name: "Courses", exact: true });
  await courses.focus();
  await expect(courses).toBeFocused();
  await courses.press("Enter");
  const field = page.getByRole("searchbox", { name: "Search" });
  await field.fill("m28-nonexistent-match");
  await field.press("Enter");
  await expect(page.getByRole("status").filter({ hasText: "0 results." })).toHaveText("0 results.");
  await expect(page.getByText("No courses found.")).toBeVisible();
  await field.fill(title.course);
  await field.press("Enter");
  await expect(page.getByRole("status").filter({ hasText: "1 result." })).toHaveText("1 result.");
  await page.getByRole("link", { name: title.course, exact: true }).click();
  await page.getByRole("link", { name: title.level, exact: true }).click();
  await page.getByRole("link", { name: title.lesson, exact: true }).click();
  await expect(page.getByRole("heading", { name: title.lesson, exact: true, level: 1 })).toBeVisible();
  await page.goBack();
  await expect(page.getByRole("link", { name: title.lesson, exact: true })).toBeVisible();
  await page.goForward();
  await expect(page.getByRole("heading", { name: title.lesson, exact: true, level: 1 })).toBeVisible();
}

async function assertBrowserReading(page: Page, words: string[], excluded?: string) {
  await expect(page.getByRole("heading", { name: title.passage, exact: true, level: 1 })).toBeVisible();
  const article = page.getByRole("article", { name: title.passage });
  await expect(article.locator("p")).toHaveText(words);
  if (excluded) await expect(article.getByText(excluded, { exact: true })).toHaveCount(0);
  await expect(page.getByText(confidential.translation)).toHaveCount(0);
}

async function loseAndReconcile(page: Page, passage: Passage, first: Exercise, second: Exercise, student: Page) {
  const path = staffApi + "/reading/" + passage.stableId;
  const publishPath = draftPath("reading", passage) + "/publish";
  await page.goto(staffPage(draftPath("reading", passage)));
  await page.getByRole("button", { name: "Bundle Exercise drafts", exact: true }).click();
  for (const name of [title.first, title.second]) {
    await page.getByRole("listitem").filter({ has: page.getByText(name, { exact: true }) })
      .getByRole("button", { name: "Add to bundle", exact: true }).click();
  }
  await expect(page.getByText("2 selected", { exact: true })).toBeVisible();
  const captured: Request[] = [];
  page.on("request", request => {
    if (request.method() === "POST" && new URL(request.url()).pathname === publishPath) captured.push(request);
  });
  // The fixture ingress drops exactly the next successful publication receipt
  // after the application handles it. The request is never replayed automatically.
  await writeFile(join(setting("BASE_M27_ARTIFACTS"), "drop-next-publication-receipt"), "", { flag: "wx" });
  await page.getByRole("button", { name: "Publish draft", exact: true }).click();
  await page.getByRole("button", { name: "Confirm publish", exact: true }).click();
  await expect(page.getByText(/Publication outcome unknown/)).toBeVisible();
  expect(captured).toHaveLength(1);
  const intent = captured[0];
  const operationId = intent.headers()["publication-operation-id"];
  const tag = intent.headers()["if-match"];
  expect(operationId).toMatch(/^[a-f0-9-]{36}$/);
  expect(tag).toBe('"' + passage.revision + '"');
  const expectedMembers = [first, second].map(member => ({
    stableId: member.stableId, editionId: member.editionId, expectedRevision: member.revision,
  }));
  expect(intent.postDataJSON()).toEqual({ bundle: expectedMembers });
  await expect(page.getByLabel("Publication operation ID")).toHaveValue(operationId);
  // The student is already able to observe the committed change even though
  // the staff browser cannot yet distinguish commit from an unsuccessful request.
  await reading(student, passage.stableId, [original.revised, original.first]);

  await page.reload();
  await expect(page.getByText(/Publication outcome unknown/)).toBeVisible();
  const observed = nextResponse(page, "GET", path + "/publications", { operationId });
  await page.getByRole("button", { name: "Check receipt", exact: true }).click();
  const receipt = await data<{ operationId: string; outcome: string; result: Published }>(await observed);
  expect(receipt.operationId).toBe(operationId);
  expect(receipt.outcome).toBe("COMMITTED");
  expect(receipt.result).toMatchObject({ stableId: passage.stableId, editionId: passage.editionId });
  expect(receipt.result.bundle).toHaveLength(2);
  for (const item of expectedMembers) {
    expect(receipt.result.bundle).toContainEqual(expect.objectContaining({ stableId: item.stableId, editionId: item.editionId }));
  }
  await expect(page.getByText(/Publication committed/)).toBeVisible();
  expect(captured).toHaveLength(1);
  const replay = await page.request.post(publishPath, {
    headers: { "X-CSRF-TOKEN": await authCsrf(page), "If-Match": tag, "Publication-Operation-Id": operationId },
    data: intent.postDataJSON(),
  });
  expect(await data<Published>(replay)).toEqual(receipt.result);
  await capture(page, "bundle-recovery");
  await page.getByRole("button", { name: "Clear receipt reference", exact: true }).click();
  await expect(page.getByLabel("Publication operation ID")).toHaveValue("");
  return receipt.result;
}

async function mutateVisibility(page: Page, kind: "reading" | "exercises", id: string, action: "withdraw" | "archive") {
  await page.goto(staffPage(staffApi + "/" + kind + "/" + id));
  const button = page.getByRole("button", { name: action === "withdraw" ? "Withdraw" : "Archive", exact: true });
  await button.click();
  const response = nextResponse(page, "POST", staffApi + "/" + kind + "/" + id + "/" + action);
  await page.getByRole("button", { name: "Confirm " + action, exact: true }).click();
  expect((await response).status()).toBe(204);
  await expect(page.getByText(action === "withdraw" ? "Publication withdrawn." : "Item archived.", { exact: true })).toBeVisible();
}

test("Staff and Student share the exact authoring, publication and public projection lifecycle", async ({ page: staff, browser }) => {
  const options = { baseURL: setting("BASE_M27_BROWSER_ORIGIN"), ignoreHTTPSErrors: true, viewport: { width: 1280, height: 900 } };
  const student = await browser.newPage(options);
  const nextSession = await browser.newPage(options);
  const errors: string[] = [];
  for (const page of [staff, student, nextSession]) page.on("pageerror", error => errors.push(error.name));

  try {
    expect((await student.request.get(staffApi + "/courses")).status()).toBe(401);
    await activateStaff(staff);
    await signIn(staff);
    await expect(staff.getByRole("navigation", { name: "Student navigation" })).toHaveCount(0);
    const { id: staffActorId } = await data<{ id: string }>(await staff.request.get(api + "/users/me"));
    const catalog = await createCatalog(staff);
    const coursePath = staffApi + "/courses/" + catalog.courseId;
    const noCsrf = await staff.request.patch(coursePath, {
      headers: { "If-Match": '"1"' }, data: { slug: "m28-exact-course", title: "Rejected", description: null, displayOrder: 1 },
    });
    expect(noCsrf.status()).toBe(403);
    await capture(staff, "staff-catalog");

    await registerPending(student);
    const baselineCookies = await pendingCookies(student);
    expect((await student.request.get(staffApi + "/courses")).status()).toBe(401);

    const draft = await createPassage(staff);
    const placement = await placePassage(staff, draft, catalog.lessonId);
    await projection(student, publicPath("reading", draft.stableId), 404);
    await studentBrowse(student);
    await expect(student.getByText("No passages are available in this lesson.")).toBeVisible();
    await expect(student.getByRole("link", { name: title.passage, exact: true })).toHaveCount(0);
    expect((await student.request.get(draftPath("reading", draft) + "/preview")).status()).toBe(401);
    const firstReceipt = await publish(staff, "reading", draft);
    await reading(student, draft.stableId, [original.second, original.first]);
    await student.reload();
    await student.getByRole("link", { name: title.passage, exact: true }).click();
    await assertBrowserReading(student, [original.second, original.first]);

    const single = (await createExercise(staff, draft, "exercise", true)).dto;
    await projection(student, publicPath("exercises", single.stableId), 404);
    expect((await student.request.get(draftPath("exercises", single) + "/preview")).status()).toBe(401);
    const singleReceipt = await publish(staff, "exercises", single);
    await exercise(student, single, title.exercise);
    await student.getByRole("button", { name: "Exercises for this passage" }).click();
    await student.getByRole("link", { name: title.exercise, exact: true }).click();
    await expect(student.getByRole("heading", { name: title.exercise, exact: true, level: 1 })).toBeVisible();
    await expect(student.getByText("Learning, Exam", { exact: true })).toBeVisible();
    await expect(student.getByText("150 seconds", { exact: true })).toBeVisible();
    await expect(student.getByRole("button", { name: /start|submit/i })).toHaveCount(0);
    await expect(student.getByText(/m28-private-/)).toHaveCount(0);
    await browserWidths(student, "exercise");

    const revised = await clonePassage(staff, draft);
    const first = (await createExercise(staff, revised, "first")).dto;
    const second = (await createExercise(staff, revised, "second")).dto;
    await reading(student, draft.stableId, [original.second, original.first]);
    await projection(student, publicPath("exercises", first.stableId), 404);
    await projection(student, publicPath("exercises", second.stableId), 404);
    const bundled = await loseAndReconcile(staff, revised, first, second, student);
    await exercise(student, first, title.first);
    await exercise(student, second, title.second);
    await projection(student, publicPath("exercises", single.stableId), 404);
    const related = (await projection(student, publicPath("reading", draft.stableId) + "/exercises")).data as { id: string }[];
    expect(related.map(row => row.id).sort()).toEqual([first.stableId, second.stableId].sort());

    await student.goto("/student/reading/" + draft.stableId);
    await assertBrowserReading(student, [original.revised, original.first], original.second);
    await browserWidths(student, "revised-reading");
    await student.getByRole("button", { name: "Exercises for this passage" }).click();
    await student.getByRole("link", { name: title.second, exact: true }).click();
    await expect(student.getByRole("heading", { name: title.second, exact: true, level: 1 })).toBeVisible();
    await expect(student.getByText("Learning", { exact: true })).toBeVisible();
    await expect(student.getByText("Exam duration", { exact: true })).toHaveCount(0);

    await mutateVisibility(staff, "exercises", first.stableId, "withdraw");
    await projection(student, publicPath("exercises", first.stableId), 404);
    await exercise(student, second, title.second);
    await mutateVisibility(staff, "reading", draft.stableId, "archive");
    await projection(student, publicPath("reading", draft.stableId), 404);
    await projection(student, publicPath("exercises", second.stableId), 404);
    await student.goto("/student/reading/" + draft.stableId);
    const concealment = student.getByRole("alert").filter({
      has: student.getByRole("heading", { name: "This item is unavailable", exact: true }),
    });
    await expect(concealment).toBeVisible();
    await expect(student.getByText(original.revised, { exact: true })).toHaveCount(0);
    const anonymous = await browser.newPage(options);
    try {
      const absent = await projection(anonymous, publicPath("reading", draft.stableId), 404);
      const pending = await projection(student, publicPath("reading", draft.stableId), 404);
      expect(pending.error.code).toBe(absent.error.code);
      expect(pending.error.message).toBe(absent.error.message);
    } finally { await anonymous.close(); }
    expect(await pendingCookies(student)).toEqual(baselineCookies);
    expect((await student.request.get(api + "/users/me")).status()).toBe(401);

    await signIn(nextSession);
    expect((await staff.request.get(coursePath)).status()).toBe(401);
    await nextSession.locator("summary").filter({ hasText: "Staff Fixture" }).click();
    const logout = nextResponse(nextSession, "POST", api + "/auth/logout");
    await nextSession.getByRole("button", { name: "Sign out", exact: true }).click();
    expect((await logout).status()).toBe(204);
    expect((await nextSession.request.get(coursePath)).status()).toBe(401);
    expect(errors).toEqual([]);

    await writeFile(join(setting("BASE_M27_ARTIFACTS"), "m28-browser-lifecycle.json"), JSON.stringify({
      staffActorId, ...catalog, placement,
      passage: {
        id: draft.stableId, firstEditionId: draft.editionId, secondEditionId: revised.editionId,
        firstParagraphIds: draft.paragraphs.map(paragraph => paragraph.paragraphId),
        secondParagraphIds: revised.paragraphs.map(paragraph => paragraph.paragraphId),
        firstOperationId: firstReceipt.operationId, bundleOperationId: bundled.operationId,
      },
      singleExercise: { id: single.stableId, editionId: single.editionId, operationId: singleReceipt.operationId },
      bundleMembers: bundled.bundle!.map(member => ({ id: member.stableId, editionId: member.editionId, revision: member.revision })),
      withdrawnExerciseId: first.stableId, archivedPassageId: draft.stableId, pendingEmail,
    }) + "\n", { flag: "wx" });
  } finally {
    await nextSession.close();
    await student.close();
  }
});
