import { expect, type Page } from "@playwright/test";
import { authCsrf, confidential, data, draftPath, nextResponse, original, staffApi, staffPage, strongTag, title, type Exercise, type Passage, type Published } from "./fixture";

export async function createCatalog(page: Page) {
  await page.getByRole("navigation", { name: "Staff navigation" }).getByRole("link", { name: "Courses", exact: true }).click();
  const create = async (kind: "course" | "level" | "lesson", path: string) => {
    await page.getByRole("button", { name: "New " + kind, exact: true }).click();
    await page.getByLabel(kind === "level" ? "Name" : "Title", { exact: true }).fill(title[kind]);
    await page.getByLabel(kind === "level" ? "Code" : "Slug", { exact: true }).fill("m28-exact-" + kind);
    const created = nextResponse(page, "POST", path);
    await page.getByRole("button", { name: "Create " + kind, exact: true }).click();
    const dto = await data<{ id: string; parentId?: string }>(await created, 201);
    await expect(page.getByRole("heading", { name: title[kind], exact: true, level: 1 })).toBeVisible();
    return dto;
  };
  const course = await create("course", staffApi + "/courses");
  const level = await create("level", staffApi + "/courses/" + course.id + "/levels");
  const lesson = await create("lesson", staffApi + "/levels/" + level.id + "/lessons");
  expect(level.parentId).toBe(course.id);
  expect(lesson.parentId).toBe(level.id);
  return { courseId: course.id, levelId: level.id, lessonId: lesson.id };
}

export async function createPassage(page: Page) {
  await page.getByRole("navigation", { name: "Staff navigation" }).getByRole("link", { name: "Reading", exact: true }).click();
  await page.getByRole("button", { name: "New passage", exact: true }).click();
  await page.getByLabel("Slug", { exact: true }).fill("m28-original-passage");
  await page.getByLabel("Title", { exact: true }).fill(title.passage);
  const response = nextResponse(page, "POST", staffApi + "/reading");
  await page.getByRole("button", { name: "Create passage", exact: true }).click();
  const draft = await data<Passage>(await response, 201);
  const path = draftPath("reading", draft);
  await page.getByLabel("Visibility").selectOption("PUBLIC");
  const add = page.getByRole("button", { name: "Add paragraph", exact: true });
  await add.click();
  await add.click();
  await page.getByLabel("Paragraph 1 text").fill(original.first);
  await page.getByLabel("Paragraph 2 text").fill(original.second);
  await page.getByRole("button", { name: "Add translation", exact: true }).first().click();
  await page.getByLabel("Translation 1 language").fill("vi");
  await page.getByLabel("Translation 1 text").fill(confidential.translation);
  const save = page.getByRole("button", { name: "Save draft", exact: true });
  const first = nextResponse(page, "PUT", path);
  await save.click();
  const initial = await first;
  const saved = await data<Passage>(initial);
  expect(saved.paragraphs.map(paragraph => paragraph.content)).toEqual([original.first, original.second]);

  await page.getByRole("button", { name: "Move paragraph 1 down" }).click();
  const second = nextResponse(page, "PUT", path);
  await save.click();
  const reordered = await second;
  const changed = await data<Passage>(reordered);
  expect(strongTag(reordered)).not.toBe(strongTag(initial));
  expect(changed.revision).toBe(saved.revision + 1);
  expect(changed.paragraphs.map(paragraph => paragraph.paragraphId)).toEqual(saved.paragraphs.map(paragraph => paragraph.paragraphId).reverse());
  expect(changed.paragraphs.map(paragraph => paragraph.content)).toEqual([original.second, original.first]);

  const preview = nextResponse(page, "GET", path + "/preview");
  await page.getByRole("button", { name: "Open preview", exact: true }).click();
  const read = await data<{ paragraphs: { body: string }[]; draft: boolean }>(await preview);
  expect(read.draft).toBe(true);
  expect(read.paragraphs.map(paragraph => paragraph.body)).toEqual([original.second, original.first]);
  await expect(page.getByRole("heading", { name: "Passage preview" })).toBeVisible();
  return changed;
}

export async function placePassage(page: Page, passage: Passage, lessonId: string) {
  await page.getByRole("button", { name: "Manage placement", exact: true }).click();
  await page.getByLabel("Placement course").selectOption({ label: title.course });
  await page.getByLabel("Placement level").selectOption({ label: title.level });
  await page.getByLabel("Placement lesson").selectOption({ label: title.lesson });
  const path = staffApi + "/reading/" + passage.stableId + "/placement";
  const assigned = nextResponse(page, "PUT", path);
  await page.getByRole("button", { name: "Assign first placement", exact: true }).click();
  const first = await assigned;
  const initial = await data<{ lessonId: string; position: number; revision: number }>(first);
  expect(initial).toEqual({ lessonId, position: 1, revision: 1 });
  const csrf = await authCsrf(page);
  const headers = { "X-CSRF-TOKEN": csrf, "If-Match": strongTag(first) };
  const outcomes = await Promise.all([2, 3].map(position => page.request.put(path, { headers, data: { lessonId, position } })));
  expect(outcomes.map(response => response.status()).sort()).toEqual([200, 412]);
  const won = await data<typeof initial>(outcomes.find(response => response.ok())!);
  expect(won).toMatchObject({ lessonId, revision: 2 });
  expect([2, 3]).toContain(won.position);
  return won;
}

export async function clonePassage(page: Page, prior: Passage) {
  const base = staffApi + "/reading/" + prior.stableId;
  await page.goto(staffPage(base));
  await page.getByRole("button", { name: "Select edition", exact: true }).click();
  const clonedResponse = nextResponse(page, "POST", base + "/drafts");
  await page.getByRole("button", { name: "Clone to draft", exact: true }).click();
  const clone = await data<Passage>(await clonedResponse, 201);
  expect(clone.stableId).toBe(prior.stableId);
  expect(clone.editionId).not.toBe(prior.editionId);
  expect(clone.paragraphs.map(paragraph => paragraph.content)).toEqual(prior.paragraphs.map(paragraph => paragraph.content));
  const priorIds = new Set(prior.paragraphs.map(paragraph => paragraph.paragraphId));
  expect(clone.paragraphs.every(paragraph => !priorIds.has(paragraph.paragraphId))).toBe(true);
  const path = draftPath("reading", clone);
  await page.getByLabel("Paragraph 1 text").fill(original.revised);
  const saved = nextResponse(page, "PUT", path);
  await page.getByRole("button", { name: "Save draft", exact: true }).click();
  const revised = await data<Passage>(await saved);
  expect(revised.revision).toBe(clone.revision + 1);
  expect(revised.paragraphs.map(paragraph => paragraph.paragraphId)).toEqual(clone.paragraphs.map(paragraph => paragraph.paragraphId));
  return revised;
}

const questionTypes = ["MULTIPLE_CHOICE_SINGLE", "TRUE_FALSE_NOT_GIVEN", "YES_NO_NOT_GIVEN", "SHORT_ANSWER", "SENTENCE_COMPLETION"] as const;

export async function createExercise(page: Page, passage: Passage, variant: "exercise" | "first" | "second", all = false) {
  await page.getByRole("navigation", { name: "Staff navigation" }).getByRole("link", { name: "Exercises", exact: true }).click();
  await page.getByRole("button", { name: "New exercise", exact: true }).click();
  await page.getByLabel("Slug", { exact: true }).fill("m28-" + variant + "-exercise");
  await page.getByLabel("Title", { exact: true }).fill(title[variant]);
  await page.getByRole("combobox", { name: "Passage", exact: true }).selectOption(passage.stableId);
  await page.getByRole("combobox", { name: "Passage edition", exact: true }).selectOption(passage.editionId);
  if (variant !== "second") {
    await page.getByLabel("Exam", { exact: true }).check();
    await page.getByLabel("Exam duration (seconds)").fill(variant === "exercise" ? "150" : "240");
  }
  const creation = nextResponse(page, "POST", staffApi + "/exercises");
  await page.getByRole("button", { name: "Create exercise", exact: true }).click();
  const made = await data<Exercise>(await creation, 201);
  expect(made.passageVersionId).toBe(passage.editionId);
  const path = draftPath("exercises", made);
  await page.getByLabel("Visibility").selectOption("PUBLIC");
  await page.getByRole("button", { name: "Add group", exact: true }).click();
  const types = all ? questionTypes : [questionTypes[0]];
  for (const [index, type] of types.entries()) {
    const name = "Question " + (index + 1);
    await page.getByRole("button", { name: "Add question", exact: true }).click();
    const group = page.getByRole("group", { name, exact: true });
    await group.getByLabel(name + " type").selectOption(type);
    await group.getByLabel(name + " prompt").fill(type === "SENTENCE_COMPLETION" ? "The passage has ___ ." : "M2.8 protected item " + (index + 1));
    await group.getByLabel(name + " points").fill("1.25");
    await group.getByLabel("Private explanation").fill(confidential.explanation);
    if (type === "MULTIPLE_CHOICE_SINGLE") {
      await group.getByLabel("Option 1", { exact: true }).fill("First choice");
      await group.getByLabel("Option 2", { exact: true }).fill("Second choice");
      await group.getByLabel("Correct option").selectOption("a");
    } else if (type === "TRUE_FALSE_NOT_GIVEN" || type === "YES_NO_NOT_GIVEN") {
      await group.getByLabel("Correct classification").selectOption(type === "TRUE_FALSE_NOT_GIVEN" ? "TRUE" : "NO");
    } else {
      await group.getByLabel("Maximum words").fill("2");
      await group.getByLabel("Accepted answers (one per line)").fill("  " + confidential.answer + "  ");
    }
    await group.getByRole("button", { name: "Add Evidence", exact: true }).click();
    await group.getByRole("combobox", { name: "Evidence 1 paragraph", exact: true }).selectOption(passage.paragraphs[0].paragraphId);
    await group.getByLabel("Evidence 1 locator (optional)", { exact: true }).fill(confidential.locator);
  }
  const response = nextResponse(page, "PUT", path);
  await page.getByRole("button", { name: "Save draft", exact: true }).click();
  const saved = await response;
  const dto = await data<Exercise>(saved);
  expect(dto.passageVersionId).toBe(passage.editionId);
  expect(dto.availableModes).toEqual(variant === "second" ? ["LEARNING"] : ["LEARNING", "EXAM"]);
  expect(dto.examDurationSeconds).toBe(variant === "second" ? null : variant === "exercise" ? 150 : 240);
  const questions = dto.groups[0].questions;
  expect(questions.map(question => question.type)).toEqual([...types]);
  expect(questions.map(question => question.points)).toEqual(types.map(() => 1.25));
  for (const question of questions) {
    expect(question.evidence).toEqual([{ paragraphId: passage.paragraphs[0].paragraphId, locator: confidential.locator }]);
  }
  if (all) {
    expect(questions[3].marking).toMatchObject({ acceptedAnswers: [confidential.answer], caseSensitive: false });
    const preview = nextResponse(page, "GET", path + "/preview");
    await page.getByRole("button", { name: "Open preview", exact: true }).click();
    const clean = await data<{ groups: { questions: Record<string, unknown>[] }[] }>(await preview);
    expect(clean.groups[0].questions.map(question => question.type)).toEqual([...types]);
    for (const question of clean.groups[0].questions) {
      for (const key of ["points", "marking", "evidence", "explanation"]) expect(question).not.toHaveProperty(key);
    }
    await expect(page.getByRole("heading", { name: "Exercise preview" })).toBeVisible();
    const headers = { "X-CSRF-TOKEN": await authCsrf(page), "If-Match": strongTag(saved) };
    const invalidDuration = await page.request.put(path, { headers, data: { ...saved.request().postDataJSON(), examDurationSeconds: 0 } });
    expect(invalidDuration.status()).toBe(400);
    expect((await invalidDuration.json()).error.code).toBe("INVALID_EXAM_DURATION");
    expect(strongTag(await page.request.get(path))).toBe(headers["If-Match"]);
  }
  return { dto, tag: strongTag(saved), payload: saved.request().postDataJSON() };
}

export async function publish(page: Page, kind: "reading" | "exercises", item: Passage | Exercise) {
  const done = nextResponse(page, "POST", draftPath(kind, item) + "/publish");
  await page.getByRole("button", { name: "Publish draft", exact: true }).click();
  await page.getByRole("button", { name: "Confirm publish", exact: true }).click();
  const receipt = await data<Published>(await done);
  expect(receipt.stableId).toBe(item.stableId);
  expect(receipt.editionId).toBe(item.editionId);
  await expect(page.getByText(/Publication committed/)).toBeVisible();
  await page.getByRole("button", { name: "Clear receipt reference", exact: true }).click();
  await expect(page.getByLabel("Publication operation ID")).toHaveValue("");
  return receipt;
}
