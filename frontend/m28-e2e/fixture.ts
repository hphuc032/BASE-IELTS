import { expect, type APIResponse, type Page, type Response } from "@playwright/test";
import { join } from "node:path";

export const api = "/api/v1";
export const staffApi = api + "/teacher";
export const title = {
  course: "M2.8 exact lifecycle course", level: "M2.8 exact lifecycle level", lesson: "M2.8 exact lifecycle lesson",
  passage: "M2.8 original text passage", exercise: "M2.8 single exercise", first: "M2.8 bundle first exercise", second: "M2.8 bundle second exercise",
};
export const original = {
  first: "The first edition begins with its own original paragraph.",
  second: "The first edition ends with a different original paragraph.",
  revised: "The second edition has a distinctly revised original paragraph.",
};
export const confidential = {
  translation: "m28-private-translation-sentinel",
  explanation: "m28-private-explanation-sentinel",
  locator: "m28-private-evidence-locator-sentinel",
  answer: "m28-private-answer-sentinel",
};
export const pendingEmail = "student-m28-pending@identity-test.invalid";

export type Owner = { stableId: string; editionId: string; revision: number };
export type Passage = Owner & {
  paragraphs: { paragraphId: string; content: string; translations: { language: string; text: string }[] }[];
};
export type Exercise = Owner & {
  passageVersionId: string; availableModes: string[]; examDurationSeconds: number | null;
  groups: { questions: { type: string; prompt: string; points: number; marking: unknown; explanation: string; evidence: { paragraphId: string; locator: string }[] }[] }[];
};
export type Published = Owner & {
  operationId: string; frozenAt: string; bundle?: { stableId: string; editionId: string; revision: number }[];
};
type KnownResponse = APIResponse | Response;

export function setting(name: string) {
  const result = process.env[name];
  if (!result) throw new Error("Missing fixture setting " + name);
  return result;
}

export async function data<T>(response: KnownResponse, status = 200): Promise<T> {
  expect(response.status()).toBe(status);
  return (await response.json()).data as T;
}

export function strongTag(response: KnownResponse) {
  const tag = response.headers().etag;
  expect(tag).toMatch(/^"\d+"$/);
  return tag!;
}

export function nextResponse(page: Page, method: string, path: string, query?: { operationId: string }) {
  return page.waitForResponse(response => {
    const url = new URL(response.url());
    return response.request().method() === method && url.pathname === path
      && (!query || url.searchParams.get("operationId") === query.operationId);
  });
}

export async function authCsrf(page: Page) {
  return (await data<{ token: string }>(await page.request.get(api + "/auth/csrf?scope=AUTH"))).token;
}

export async function activateStaff(page: Page) {
  const token = await data<{ token: string }>(await page.request.get(api + "/auth/csrf?scope=PREAUTH"));
  const response = await page.request.post(api + "/auth/verify-email", {
    headers: { "X-CSRF-TOKEN": token.token },
    data: { token: setting("BASE_M26_STAFF_TOKEN"), newPassword: setting("BASE_M26_BROWSER_PASSWORD") },
  });
  expect(response.status()).toBe(204);
}

export async function signIn(page: Page) {
  await page.goto("/teacher");
  await page.getByRole("link", { name: "Staff sign-in" }).click();
  await page.getByLabel("Email address").fill(setting("BASE_M26_STAFF_EMAIL"));
  await page.getByLabel("Password", { exact: true }).fill(setting("BASE_M26_BROWSER_PASSWORD"));
  await page.getByRole("button", { name: "Sign in", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Staff dashboard", exact: true })).toBeVisible();
  const cookie = (await page.context().cookies()).find(item => item.name === "__Secure-BASEIELTS-AUTH");
  expect(Boolean(cookie?.secure && cookie.httpOnly && cookie.sameSite === "Lax" && cookie.path === "/api/v1")).toBe(true);
}

export async function registerPending(page: Page) {
  await page.goto("/account/register");
  const response = await page.evaluate(async email => {
    const csrf = await fetch("/api/v1/auth/csrf?scope=PREAUTH", { cache: "no-store" });
    if (!csrf.ok) return csrf.status;
    const { data } = await csrf.json();
    return (await fetch("/api/v1/auth/register", {
      method: "POST",
      headers: { "X-CSRF-TOKEN": data.token, "Content-Type": "application/json" },
      body: JSON.stringify({ email, displayName: "M2.8 Pending Student" }),
    })).status;
  }, pendingEmail);
  expect(response).toBe(202);
  await pendingCookies(page);
}

export async function pendingCookies(page: Page) {
  const cookieNames = (await page.context().cookies()).map(cookie => cookie.name).sort();
  expect(cookieNames).toContain("__Secure-BASEIELTS-PREAUTH");
  expect(cookieNames).not.toContain("__Secure-BASEIELTS-AUTH");
  return cookieNames;
}

export async function capture(page: Page, name: string) {
  await page.screenshot({ path: join(setting("BASE_M27_ARTIFACTS"), "m28-" + name + ".png"), fullPage: true });
}

export function draftPath(kind: "reading" | "exercises", item: Owner) {
  return staffApi + "/" + kind + "/" + item.stableId + "/drafts/" + item.editionId;
}

export function staffPage(path: string) {
  return path.slice(api.length);
}

export async function browserWidths(page: Page, name: string) {
  for (const width of [1280, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
    await capture(page, name + "-" + width);
  }
  await page.setViewportSize({ width: 1280, height: 900 });
}

export function forbidPrivate(value: unknown) {
  const json = JSON.stringify(value);
  for (const sentinel of Object.values(confidential)) expect(json).not.toContain(sentinel);
  for (const key of ["translations", "paragraphId", "editionId", "passageVersionId", "questions", "groups", "sampleQuestions",
    "marking", "explanation", "evidence", "points", "options", "acceptedAnswers", "audit", "receipt"]) {
    expect(json).not.toContain('"' + key + '":');
  }
}
