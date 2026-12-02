import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire, registerHooks } from "node:module";
import { test } from "node:test";
import { compileFunction } from "node:vm";
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import ts from "typescript";

const require = createRequire(import.meta.url);
const clientUrl = new URL("../src/app/teacher/client.ts", import.meta.url);
const contractUrl = new URL("../src/app/teacher/contract.ts", import.meta.url);
registerHooks({
  resolve(specifier, context, next) {
    return next(specifier === "./contract" && context.parentURL === clientUrl.href ? contractUrl.href : specifier, context);
  },
});
const client = await import(clientUrl.href);
function loadComponent(file) {
  const url = new URL("../src/app/teacher/" + file, import.meta.url);
  const compiled = ts.transpileModule(readFileSync(url, "utf8"), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.ReactJSX, esModuleInterop: true },
  }).outputText;
  const local = {};
  compileFunction(compiled, ["exports", "require"], { filename: url.pathname })(
    local, name => name === "./client" ? client : require(name),
  );
  return local;
}

const ui = loadComponent("ui.tsx");
const previews = loadComponent("preview-content.tsx");

test("revision conflict announces the safe message with an explicit recovery control", () => {
  const view = renderToStaticMarkup(createElement(ui.Failure, {
    error: new client.ApiError(412, "REVISION_MISMATCH"), reload() {},
  }));
  assert.match(view, /role="alert"/);
  assert.match(view, /Revision conflict/);
  assert.match(view, /newer revision exists/);
  assert.match(view, /<button type="button">Reload<\/button>/);
});

test("an unexpected private error is never rendered as raw exception content", () => {
  const sentinel = "private-password-placeholder";
  const view = renderToStaticMarkup(createElement(ui.Failure, { error: new Error(sentinel) }));
  assert.match(view, /The request could not be completed/);
  assert.doesNotMatch(view, new RegExp(sentinel));
});

test("loading and confirmation expose accessible names and pending controls", () => {
  const loading = renderToStaticMarkup(createElement(ui.Loading));
  assert.match(loading, /role="status"/);
  assert.match(loading, /aria-label="Loading"/);
  const dialog = renderToStaticMarkup(createElement(ui.Confirm, {
    title: "Publish this draft?", confirm: "Confirm publish", submit() {}, cancel() {}, busy: true,
  }, "The saved draft will become a frozen edition."));
  assert.match(dialog, /<dialog[^>]+aria-label="Publish this draft\?"/);
  assert.match(dialog, /disabled="">Cancel<\/button>/);
  assert.match(dialog, /disabled="">Confirm publish<\/button>/);
});

test("Reading preview renders the direct data envelope returned by HTTP and escapes authored text", () => {
  const response = { data: { draft: true, title: "Passage", summary: null, paragraphs: [{
    heading: "Heading", body: "<img src=x>", translations: [{ language: "vi", text: "Đọc" }],
  }] } };
  const view = renderToStaticMarkup(createElement(previews.ReadingPreviewContent, { value: response.data }));
  assert.match(view, /&lt;img src=x&gt;/);
  assert.match(view, /lang="vi">Đọc/);
  assert.doesNotMatch(view, /<img/);
});

test("Exercise preview renders the direct HTTP data and omits private authoring fields", () => {
  const response = { data: {
    draft: true, title: "Exercise", summary: null, availableModes: ["LEARNING", "EXAM"], examDurationSeconds: 60,
    groups: [{ instructions: null, questions: [{
      prompt: "Pick a route", instructions: null, options: [{ content: "North" }, { content: "South" }],
      explanation: "private-explanation-sentinel", marking: { correctOptionKey: "private-marking-sentinel" },
      evidence: [{ locator: "private-evidence-sentinel" }],
    }] }],
  } };
  const view = renderToStaticMarkup(createElement(previews.ExercisePreviewContent, { value: response.data }));
  assert.match(view, /Pick a route/);
  assert.match(view, /North/);
  assert.match(view, /60 seconds/);
  assert.doesNotMatch(view, /private-.*-sentinel/);
});
