import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { test } from "node:test";
import { compileFunction } from "node:vm";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ts from "typescript";

const require = createRequire(import.meta.url);
const contract = await import("../src/app/student/contract.ts");

function loadComponent(file, dependencies = {}) {
  const url = new URL("../src/app/student/" + file, import.meta.url);
  const compiled = ts.transpileModule(readFileSync(url, "utf8"), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText;
  const exposed = {};
  compileFunction(compiled, ["exports", "require"], { filename: url.pathname })(
    exposed, name => dependencies[name] ?? require(name),
  );
  return exposed;
}

const header = loadComponent("route-title.tsx");
const views = loadComponent("views.tsx", { "./contract": contract, "./route-title": header });
const id = "10000000-0000-0000-0000-000000000001";
const render = (component, props, children) => renderToStaticMarkup(createElement(component, props, children));

test("Student shell exposes real navigation landmarks with one primary heading", () => {
  const view = render(views.StudentShell, { route: { kind: "home" } }, createElement(views.StudentHome));
  assert.match(view, /aria-label="Student navigation"/);
  assert.match(view, /href="\/student" aria-current="page"|aria-current="page" href="\/student"/);
  assert.equal((view.match(/<h1\b/g) ?? []).length, 1);
  assert.ok(view.indexOf("/student/courses") < view.indexOf("/student/reading"));
  assert.doesNotMatch(view, /\/teacher|\/api\/v1|Account login required/);
});

test("Reading preserves paragraphs and escapes text, and has no Translation controls", () => {
  const view = render(views.PassageText, { value: { id, title: "Habitat", paragraphs: [
    { heading: "First", body: "<b>Original</b>\nLine two", translations: ["PRIVATE"] },
    { heading: null, body: "Final thought" },
  ] } });
  assert.match(view, /<article[^>]+aria-labelledby="student-title"/);
  assert.match(view, /<h2>First<\/h2>/);
  assert.match(view, /&lt;b&gt;Original&lt;\/b&gt;\nLine two/);
  assert.ok(view.indexOf("Line two") < view.indexOf("Final thought"));
  assert.doesNotMatch(view, /<b>|PRIVATE|Translation/);
});

test("metadata associates modes and conditional duration without assessment controls", () => {
  const learning = render(views.ExerciseFacts, { value: { modes: ["LEARNING"], examDurationSeconds: null } });
  assert.match(learning, /<dt>Available modes<\/dt><dd>Learning<\/dd>/);
  assert.doesNotMatch(learning, /Exam duration|Submit|Start|<input/);
  const exam = render(views.ExerciseFacts, { value: { modes: ["LEARNING", "EXAM"], examDurationSeconds: 120 } });
  assert.match(exam, /<dt>Exam duration<\/dt><dd>120 seconds<\/dd>/);
  assert.doesNotMatch(exam, /Submit|Start|<input/);
});

test("eligible empty, hidden and unavailable use distinct safe states", () => {
  const page = { number: 0, size: 20, totalElements: 0, totalPages: 0 };
  const empty = render(views.Listing, { value: { kind: "lesson", data: { lesson: { title: "Empty" }, passages: [] }, page } });
  assert.match(empty, /No passages are available in this lesson/);
  assert.doesNotMatch(empty, /role="alert"/);
  const hidden = render(views.Problem, { state: "missing", back: "/student/reading" });
  assert.match(hidden, /role="alert"/);
  assert.match(hidden, /This item is unavailable/);
  assert.doesNotMatch(hidden, /Withdrawn|Draft|Private|Archived|Retry/);
  const unavailable = render(views.Problem, { state: "unavailable", href: "/student/reading?q=text" });
  assert.match(unavailable, /Temporarily unavailable/);
  assert.match(unavailable, /href="\/student\/reading\?q=text">Retry/);
  assert.match(render(views.Loading, {}), /role="status"/);
});

test("page 99 disables Next even when totalPages exceeds the accepted bound", () => {
  const page = { number: 99, size: 20, totalElements: 4000, totalPages: 200 };
  const paged = render(views.Pagination, { page, move() {} });
  assert.match(paged, /Page 100 of 100/);
  assert.match(paged, /disabled="">Next page<\/button>/);
  assert.doesNotMatch(paged, /disabled="">Previous page<\/button>/);
});


test("the collection renders one stable polite results region in ready, loading and unavailable states", () => {
  const collections = loadComponent("collection.tsx", {
    "./contract": contract, "./views": views,
    "./public-api": { readProjection() { assert.fail("Static markup must not request data"); } },
  });
  const route = { kind: "courses" };
  const initialQuery = { page: 0, size: 20, q: "" };
  const source = { id, slug: "course", title: "Course", description: null, displayOrder: 1 };
  const ready = { status: "ready", value: { kind: "courses", data: [source], page: { number: 0, size: 20, totalElements: 1, totalPages: 1 } } };
  const cases = [[ready, "1 result."], [{ status: "loading" }, "Loading results…"], [{ status: "unavailable" }, ""]];
  for (const [initial, message] of cases) {
    const markup = render(collections.CollectionPanel, { route, initialQuery, initial });
    assert.equal((markup.match(/role="status"/g) ?? []).length, 1);
    assert.ok(markup.includes('<p class="sr-only" role="status" aria-live="polite" aria-atomic="true">' + message + '</p>'));
    if (initial.status === "loading") assert.match(markup, /class="student-card student-loading" aria-hidden="true"/);
    if (initial.status === "unavailable") assert.match(markup, /role="alert"/);
  }
});
