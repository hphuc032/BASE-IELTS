import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { test } from "node:test";

const contract = new URL("../src/app/student/contract.ts", import.meta.url);
const api = new URL("../src/app/student/public-api.ts", import.meta.url);
registerHooks({
  resolve(specifier, context, next) {
    return next(specifier === "./contract" && context.parentURL === api.href ? contract.href : specifier, context);
  },
});
const { apiPath, firstPage, fixtureOrigin, fromSearchParams, parseQuery, parseRoute, querySuffix, uiPath, validSearch } = await import(contract.href);
const { decodeProjection, readProjection } = await import(api.href);

const id = "10000000-0000-0000-0000-000000000001";
const other = "10000000-0000-0000-0000-000000000002";
const summary = { id, slug: "city-gardens", title: "City gardens", summary: null, topic: null };
const passage = { ...summary, paragraphs: [{ heading: null, body: "Original text\nSecond line" }] };
const page = { number: 0, size: 20, totalElements: 1, totalPages: 1 };

test("requires the explicit switch and rejects every nonfixture origin", () => {
  const port = "http://127.0.0.1:18527";
  assert.equal(fixtureOrigin("true", port), port);
  assert.equal(fixtureOrigin(undefined, port), null);
  assert.equal(fixtureOrigin("1", port), null);
  for (const origin of ["https://127.0.0.1:18527", "http://127.0.0.1", "http://localhost:18527",
    "http://127.0.0.1:18527/api", "http://127.0.0.1:18527@remote.example", "http://127.0.0.1:18527?x=1",
    "http://127.0.0.1:65536", "http://127.0.0.1:0"]) {
    assert.equal(fixtureOrigin("true", origin), null);
  }
});

test("maps exact Student paths to the fixed, typed fixture routes", () => {
  const paths = [
    [["courses"], "/api/v1/public/courses?page=0&size=20"],
    [["courses", id, "levels"], "/api/v1/public/courses/" + id + "/levels?page=0&size=20"],
    [["levels", id, "lessons"], "/api/v1/public/levels/" + id + "/lessons?page=0&size=20"],
    [["lessons", id], "/api/v1/public/lessons/" + id + "?page=0&size=20"],
    [["reading"], "/api/v1/reading?page=0&size=20"],
    [["reading", id], "/api/v1/reading/" + id],
    [["exercises"], "/api/v1/exercises?page=0&size=20"],
    [["exercises", id], "/api/v1/exercises/" + id],
  ];
  for (const [parts, target] of paths) {
    const route = parseRoute(parts);
    assert.ok(route);
    assert.equal(uiPath(route), "/student/" + parts.join("/"));
    assert.equal(apiPath(route, firstPage), target);
  }
  for (const parts of [["teacher"], ["reading", ".."], ["reading", id, "drafts"], ["levels", id], ["courses", id]]) {
    assert.equal(parseRoute(parts), null);
  }
  assert.equal(apiPath({ kind: "related", id }, firstPage), "/api/v1/reading/" + id + "/exercises?page=0&size=20");
});

test("preserves literal search whitespace and bounds Unicode, filters and paging", () => {
  const reading = { kind: "reading" };
  const term = "  a+b %_ É 📝  ";
  const input = parseQuery(reading, { q: term, page: "99", size: "50", topicId: id });
  const params = new URLSearchParams(querySuffix(input));
  assert.equal(params.get("q"), term);
  assert.deepEqual(parseQuery(reading, fromSearchParams(params)), input);
  for (const invalid of [{ q: ["x", "x"] }, { q: "📝".repeat(101) }, { page: "100" }, { size: "0" }, { size: "51" },
    { status: "DRAFT" }, { topicId: "<invalid>" }]) {
    assert.equal(parseQuery(reading, invalid), null);
  }
  assert.equal(parseQuery(reading, fromSearchParams(new URLSearchParams("q=a&q=b"))), null);
  assert.equal(parseQuery({ kind: "lesson", id }, { q: term }), null);
  assert.equal(parseQuery({ kind: "passage", id }, { page: "1" }), null);
  assert.equal(validSearch("📝".repeat(100)), true);
  assert.equal(validSearch("\ud800"), false);
  assert.equal(validSearch("a\u0000"), false);
});

test("keeps the exact ordered original paragraphs and drops unknown and private wire fields", () => {
  const input = { data: { ...passage, translations: ["omit"], sourceEdition: "omit",
    topic: { id: other, slug: "habitats", name: "Habitats", protected: "omit" },
    paragraphs: [{ heading: "First", body: "α\nβ", paragraphId: "omit", translations: ["omit"] }, { heading: null, body: "Second" }],
  } };
  const result = decodeProjection({ kind: "passage", id }, firstPage, input);
  assert.deepEqual(result.data.paragraphs, [{ heading: "First", body: "α\nβ" }, { heading: null, body: "Second" }]);
  assert.deepEqual(result.data.topic, { id: other, slug: "habitats", name: "Habitats" });
  assert.equal(JSON.stringify(result).includes("omit"), false);
  assert.throws(() => decodeProjection({ kind: "passage", id: other }, firstPage, input));
});

test("validates Lesson placement envelope, paged empty shape, modes and duration", () => {
  const lesson = { id, slug: "lesson", title: "Lesson", description: null, displayOrder: 1 };
  const placed = decodeProjection({ kind: "lesson", id }, firstPage, { data: { lesson, passages: [{ ...summary, id: other }] }, page });
  assert.equal(placed.data.passages[0].id, other);
  assert.throws(() => decodeProjection({ kind: "lesson", id: other }, firstPage, { data: { lesson, passages: [] }, page }));
  assert.deepEqual(decodeProjection({ kind: "reading" }, firstPage, { data: [], page: { ...page, totalElements: 0, totalPages: 0 } }).data, []);
  assert.throws(() => decodeProjection({ kind: "reading" }, firstPage, { data: [], page }));
  const exercise = { id, slug: "practice", title: "Practice", summary: null, modes: ["LEARNING"], examDurationSeconds: null, marking: "private", groups: [] };
  const result = decodeProjection({ kind: "exercise", id }, firstPage, { data: exercise });
  assert.deepEqual(Object.keys(result.data), ["id", "slug", "title", "summary", "modes", "examDurationSeconds"]);
  assert.equal(result.data.examDurationSeconds, null);
  assert.throws(() => decodeProjection({ kind: "exercise", id }, firstPage, { data: { ...exercise, modes: ["EXAM"] } }));
  assert.equal(decodeProjection({ kind: "exercise", id }, firstPage, { data: {
    ...exercise, modes: ["LEARNING", "EXAM"], examDurationSeconds: 86400,
  } }).data.examDurationSeconds, 86400);
});

test("both server and browser projection reads send GET with no credentials, redirects or storage", async t => {
  const paths = [];
  t.mock.method(globalThis, "fetch", async (path, options) => {
    paths.push(path);
    assert.equal(options.method, "GET");
    assert.equal(options.credentials, "omit");
    assert.equal(options.cache, "no-store");
    assert.equal(options.redirect, "error");
    assert.deepEqual(options.headers, { Accept: "application/json" });
    return Response.json({ data: passage });
  });
  const route = { kind: "passage", id };
  const origin = "http://127.0.0.1:18527";
  assert.equal((await readProjection(route, firstPage, { origin })).status, "ready");
  assert.equal((await readProjection(route, firstPage)).status, "ready");
  assert.deepEqual(paths, [origin + "/api/v1/reading/" + id, "/api/v1/reading/" + id]);
});

test("opaque errors and malformed or oversized JSON stay fixed and generic", async t => {
  const route = { kind: "passage", id };
  const responses = [
    new Response("private diagnostics", { status: 400 }),
    new Response("private diagnostics", { status: 404 }),
    new Response("private diagnostics", { status: 503 }),
    Response.json({ data: { ...passage, paragraphs: [null] } }),
    Response.json({ data: { ...passage, summary: "x".repeat(768 * 1024) } }),
  ];
  t.mock.method(globalThis, "fetch", async () => responses.shift());
  for (const status of ["invalid", "missing", "unavailable", "unavailable", "unavailable"]) {
    assert.deepEqual(await readProjection(route, firstPage), { status });
  }
});

test("aborts superseded network reads without showing an availability error", async t => {
  const controller = new AbortController();
  t.mock.method(globalThis, "fetch", async (_path, { signal }) =>
    new Promise((_, reject) => signal.addEventListener("abort", () => reject(signal.reason), { once: true })));
  const pending = readProjection({ kind: "reading" }, firstPage, { signal: controller.signal });
  controller.abort();
  await assert.rejects(pending, { name: "AbortError" });
});
