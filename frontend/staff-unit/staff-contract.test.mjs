import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { test } from "node:test";

const contract = new URL("../src/app/teacher/contract.ts", import.meta.url);
const client = new URL("../src/app/teacher/client.ts", import.meta.url);
registerHooks({
  resolve(specifier, context, next) {
    return next(specifier === "./contract" && context.parentURL === client.href ? contract.href : specifier, context);
  },
});
const { fixtureEnabled, validRoute, collectionUrl, passageBody, exerciseBody, confirmsReceipt } = await import(contract.href);
const { ApiError, bindStaffSession, isProvenPrecommitRejection, request } = await import(client.href);
const { clearReceiptReferences, receiptReferencePrefix } = await import("../src/app/teacher/receipt-references.ts");

const root = "10000000-0000-0000-0000-000000000001";
const edition = "10000000-0000-0000-0000-000000000002";
const paragraph = "10000000-0000-0000-0000-000000000003";
const operation = "10000000-0000-0000-0000-000000000004";
const other = "20000000-0000-0000-0000-000000000001";

test("staff fixture fails closed and only permits exact staff routes", () => {
  assert.equal(fixtureEnabled(undefined, "http://127.0.0.1:18083"), false);
  assert.equal(fixtureEnabled("true", "http://localhost:18083"), false);
  assert.equal(fixtureEnabled("true", "http://127.0.0.1:18083/internal"), false);
  assert.equal(fixtureEnabled("true", "http://127.0.0.1:18083@remote.example"), false);
  assert.equal(fixtureEnabled("true", "http://127.0.0.1:18083"), true);
  assert.equal(validRoute(["reading", root, "drafts", edition]), true);
  for (const path of [["public"], ["levels"], ["reading", "../"], ["reading", root, "publish", edition]]) {
    assert.equal(validRoute(path), false);
  }
  assert.equal(collectionUrl("lessons", root), "/teacher/levels/" + root + "/lessons");
  assert.throws(() => collectionUrl("lessons", "../"));
});

test("saved paragraph UUID survives reordering, Unicode and new identity omission", () => {
  const draft = { title: "Tên", summary: null, instructions: null, topicId: null, visibility: "PRIVATE", revision: 7, stableId: root,
    paragraphs: [{ heading: null, content: "New", translations: [] }, {
      paragraphId: paragraph, heading: null, content: "  Đọc 👩‍🏫\n", translations: [{ language: "vi", text: "Dịch", privateMeta: "ignored" }],
    }],
  };
  const body = passageBody(draft);
  assert.equal("revision" in body, false);
  assert.equal("paragraphId" in body.paragraphs[0], false);
  assert.equal(body.paragraphs[1].paragraphId, paragraph);
  assert.equal(body.paragraphs[1].content, draft.paragraphs[1].content);
  assert.deepEqual(body.paragraphs[1].translations, [{ language: "vi", text: "Dịch" }]);
});

test("wire draft preserves five question shapes, decimal points, and exact evidence", () => {
  const base = { prompt: "Read the passage.", instructions: null, explanation: null, points: 0.25, evidence: [{ paragraphId: paragraph, locator: "Line 1" }] };
  const exercise = {
    title: "Exercises", visibility: "PRIVATE", summary: null, passageVersionId: edition, passageId: root,
    availableModes: ["LEARNING"], examDurationSeconds: 99,
    groups: [{ id: other, instructions: null, questions: [
      { ...base, type: "MULTIPLE_CHOICE_SINGLE", options: [{ id: other, key: "a", content: "A" }, { key: "b", content: "B" }], marking: { correctOptionKey: "a" } },
      { ...base, type: "TRUE_FALSE_NOT_GIVEN", options: [], marking: { value: "TRUE" } },
      { ...base, type: "YES_NO_NOT_GIVEN", options: [], marking: { value: "YES" } },
      { ...base, type: "SHORT_ANSWER", maxWords: 2, options: [], marking: { acceptedAnswers: ["İSTANBUL"], caseSensitive: false } },
      { ...base, type: "SENTENCE_COMPLETION", maxWords: 1, options: [], marking: null },
    ] }],
  };
  const body = exerciseBody(exercise);
  assert.equal(body.passageVersionId, edition);
  assert.equal("passageId" in body, false);
  assert.equal(body.examDurationSeconds, null);
  assert.equal(exerciseBody({ ...exercise, availableModes: ["EXAM"] }).examDurationSeconds, 99);
  assert.equal("id" in body.groups[0], false);
  const [mcq, tfng, ynng, short, sentence] = body.groups[0].questions;
  assert.deepEqual(mcq.options[0], { key: "a", content: "A" });
  assert.deepEqual(mcq.marking, { correctOptionKey: "a" });
  assert.equal("maxWords" in mcq, false);
  assert.deepEqual(tfng.marking, { value: "TRUE" });
  assert.deepEqual(ynng.marking, { value: "YES" });
  assert.equal("options" in tfng, false);
  assert.equal(short.marking.acceptedAnswers[0], "İSTANBUL");
  assert.equal(short.points, 0.25);
  assert.deepEqual(short.evidence, [{ paragraphId: paragraph, locator: "Line 1" }]);
  assert.equal(sentence.maxWords, 1);
  assert.equal("marking" in sentence, false);
});

test("only exact committed receipt and documented first rejection status and code qualify", () => {
  const value = { operationId: operation, outcome: "COMMITTED", result: { operationId: operation, stableId: root, editionId: edition } };
  assert.equal(confirmsReceipt(value, operation, root), true);
  assert.equal(confirmsReceipt(value, operation, other), false);
  assert.equal(confirmsReceipt({ ...value, outcome: "UNKNOWN" }, operation, root), false);
  assert.equal(confirmsReceipt({ ...value, result: { ...value.result, operationId: other } }, operation, root), false);
  assert.equal(isProvenPrecommitRejection(new ApiError(412, "REVISION_MISMATCH")), true);
  for (const error of [new ApiError(408, "INVALID_INPUT"), new ApiError(404), new ApiError(404, "NOT_FOUND"), new ApiError(403, "FORBIDDEN"), new ApiError(401, "AUTH_REQUIRED"), new ApiError(409, "OPERATION_CONFLICT"), new ApiError(503), new TypeError("lost response")]) {
    assert.equal(isProvenPrecommitRejection(error), false);
  }
});

const profile = id => Response.json({ data: { id, roles: ["ADMIN"], status: "ACTIVE" } });
const csrf = token => Response.json({ data: { token, headerName: "X-CSRF-TOKEN" } });

test("bound mutations never reacquire CSRF and old commands fail before sending once revoked", async t => {
  let actor = root;
  const observations = [];
  t.mock.method(globalThis, "fetch", async (path, config) => {
    observations.push({ path, config });
    if (path.endsWith("?scope=AUTH")) return csrf(actor === root ? "session-a-test" : "session-b-test");
    if (path.endsWith("/users/me")) return profile(actor);
    return Response.json({ data: { okay: true } });
  });
  const session = await bindStaffSession(root, new AbortController().signal);
  assert.equal(observations.length, 4);
  actor = other;
  await session.request("/teacher/reading", { method: "POST", tag: '"7"', operationId: operation, body: "{}" });
  assert.equal(observations.length, 5);
  const sent = observations.at(-1);
  assert.equal(sent.path, "/api/v1/teacher/reading");
  assert.equal(sent.config.headers.get("X-CSRF-TOKEN"), "session-a-test");
  assert.equal(sent.config.headers.get("If-Match"), '"7"');
  assert.equal(sent.config.headers.get("Publication-Operation-Id"), operation);
  assert.equal(sent.config.cache, "no-store");
  assert.equal(sent.config.credentials, "same-origin");
  assert.equal(sent.config.redirect, "error");
  session.revoke();
  await assert.rejects(() => session.request("/teacher/reading", { method: "POST", body: "{}" }), { status: 401 });
  await assert.rejects(() => request("/teacher/reading", { method: "POST", body: "{}" }), { status: 401 });
  assert.equal(observations.length, 5);
});

test("changed actor or changed session binding during acquisition fails closed", async t => {
  let values = [csrf("session-a-test"), profile(other)];
  t.mock.method(globalThis, "fetch", async () => {
    assert.ok(values.length);
    return values.shift();
  });
  await assert.rejects(() => bindStaffSession(root, new AbortController().signal), { status: 401 });
  assert.equal(values.length, 0);
  values = [csrf("session-a-test"), profile(root), csrf("session-a-replaced-test"), profile(root)];
  await assert.rejects(() => bindStaffSession(root, new AbortController().signal), { status: 401 });
  assert.equal(values.length, 0);
});

test("revocation after dispatch never misclassifies an accepted write as precommit", async t => {
  let complete;
  const pending = new Promise(resolve => { complete = resolve; });
  t.mock.method(globalThis, "fetch", async path => {
    if (path.endsWith("?scope=AUTH")) return csrf("session-a-test");
    if (path.endsWith("/users/me")) return profile(root);
    return pending;
  });
  const session = await bindStaffSession(root, new AbortController().signal);
  const sent = session.request("/teacher/reading", { method: "POST", body: "{}", operationId: operation });
  session.revoke();
  complete(Response.json({ data: { operationId: operation } }));
  await assert.rejects(sent, error => error.status === 503 && !isProvenPrecommitRejection(error));
});

test("receipt cleanup keeps only the authoritatively observed actor and leaves unrelated storage intact", t => {
  const same = receiptReferencePrefix + root + ":reading:" + edition;
  const previous = receiptReferencePrefix + other + ":exercises:" + edition;
  const state = { [same]: operation, [previous]: operation, otherPreference: "retained" };
  Object.defineProperty(state, "removeItem", { value: key => delete state[key] });
  const old = Object.getOwnPropertyDescriptor(globalThis, "sessionStorage");
  Object.defineProperty(globalThis, "sessionStorage", { value: state, configurable: true });
  t.after(() => old ? Object.defineProperty(globalThis, "sessionStorage", old) : delete globalThis.sessionStorage);
  clearReceiptReferences(root);
  assert.equal(state[same], operation);
  assert.equal(previous in state, false);
  clearReceiptReferences();
  assert.equal(same in state, false);
  assert.equal(state.otherPreference, "retained");
});
