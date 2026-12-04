import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { randomBytes } from "node:crypto";
import { demoBrowserOrigin, localOrigin } from "../src/server/demo/origin.mjs";
import { signedDemoRequest } from "../src/server/demo/request.mjs";
import { mockGateway, readKey } from "../src/server/demo/gateway.mjs";

const browser = "https://literal-fixture.trycloudflare.com";
const local = "http://127.0.0.1:13000";
const backend = "http://127.0.0.1:18090";
const auth = "__Secure-BASEIELTS-AUTH=fixture";
const preauth = "__Secure-BASEIELTS-PREAUTH=fixture";
const cookieOptions = "; Secure; HttpOnly; SameSite=Lax; Path=/api/v1";
const env = {
  BASE_G02_LOCAL_TUNNEL: "true",
  BASE_G02_FRONTEND_ORIGIN: local,
  BASE_BACKEND_ORIGIN: backend,
  BASE_GATEWAY_KEY_ID: "demo-test",
  BASE_GATEWAY_KEY_HEX: randomBytes(32).toString("hex"),
};

function request(path, { host = new URL(browser).host, ...init } = {}) {
  return new Request(local + path, { ...init, headers: { host, ...init.headers } });
}

test("demo mode starts closed for public Host and accepts only the pinned TryCloudflare authority", () => {
  assert.equal(demoBrowserOrigin(new URL(local).host, env), local);
  assert.equal(demoBrowserOrigin(new URL(browser).host, env), null);
  assert.equal(demoBrowserOrigin(new URL(local).host, {}), null);
  assert.equal(localOrigin("http://127.0.0.1:018090"), null);
  assert.equal(localOrigin("http://127.0.0.1:18090/"), null);
  assert.equal(localOrigin("http://localhost:18090"), null);

  const file = join(mkdtempSync(join(tmpdir(), "base-ielts-origin-test-")), "public-origin.txt");
  writeFileSync(file, browser + "\n");
  const externalEnv = { ...env, BASE_G02_TUNNEL_ORIGIN_FILE: file };
  assert.equal(demoBrowserOrigin(new URL(browser).host, externalEnv), browser);
  assert.equal(demoBrowserOrigin(new URL(browser).host + ", other.invalid", externalEnv), null);
  assert.equal(demoBrowserOrigin("unrelated.trycloudflare.com", externalEnv), null);
  for (const candidate of [browser + ".invalid", browser + "/student", "http://" + new URL(browser).host]) {
    writeFileSync(file, candidate);
    assert.equal(demoBrowserOrigin(new URL(browser).host, externalEnv), null);
  }
});

test("allowlisted GET uses signed fixed backend and strips public cookies and all forwarded metadata", async () => {
  const file = join(mkdtempSync(join(tmpdir(), "base-ielts-origin-test-")), "public-origin.txt");
  writeFileSync(file, browser);
  const externalEnv = { ...env, BASE_G02_TUNNEL_ORIGIN_FILE: file };
  const key = readKey(env.BASE_GATEWAY_KEY_ID, env.BASE_GATEWAY_KEY_HEX);
  const verify = mockGateway({ keys: [key], audience: "https://base-ielts-demo.local" });
  const target = "/api/v1/public/courses?q=%25_&page=0";
  const response = await signedDemoRequest(request(target, { headers: {
    cookie: auth + "; " + preauth, forwarded: "host=elsewhere.invalid",
    "x-forwarded-host": "elsewhere.invalid", "x-forwarded-proto": "http",
    "cf-connecting-ip": "192.0.2.9", "x-base-gateway-signature": "invalid",
  } }), externalEnv, async (url, init) => {
    assert.equal(url, backend + target);
    assert.equal(init.headers.get("cookie"), null);
    for (const header of ["forwarded", "x-forwarded-host", "x-forwarded-proto", "cf-connecting-ip", "host"]) {
      assert.equal(init.headers.get(header), null);
    }
    assert.equal(verify({ target, ...init, bytes: Buffer.alloc(0) }), true);
    return Response.json({ data: [] });
  });
  assert.equal(response.status, 200);
  assert.deepEqual(await response.json(), { data: [] });
});

test("denies nonlocal targets, unknown Host, cross-origin mutation and public account registration", async () => {
  const file = join(mkdtempSync(join(tmpdir(), "base-ielts-origin-test-")), "public-origin.txt");
  writeFileSync(file, browser);
  const externalEnv = { ...env, BASE_G02_TUNNEL_ORIGIN_FILE: file };
  let upstreamCalls = 0;
  const unexpected = async () => { upstreamCalls++; return Response.json({}); };
  assert.equal((await signedDemoRequest(request("/api/v1/auth/csrf"), env, unexpected)).status, 404);
  assert.equal((await signedDemoRequest(request("/api/v1/auth/csrf"),
    { ...externalEnv, BASE_BACKEND_ORIGIN: "https://remote.invalid" }, unexpected)).status, 503);
  assert.equal((await signedDemoRequest(request("/api/v1/auth/login", {
    method: "POST", headers: { origin: "https://elsewhere.invalid", "x-forwarded-proto": "https" },
  }), externalEnv, unexpected)).status, 403);
  assert.equal(upstreamCalls, 0);
});

test("account provisioning works only on loopback before publication", async () => {
  const file = join(mkdtempSync(join(tmpdir(), "base-ielts-origin-test-")), "public-origin.txt");
  const pinnedEnv = { ...env, BASE_G02_TUNNEL_ORIGIN_FILE: file };
  const endpoints = ["register", "resend-verification", "verify-email"];
  let upstreamCalls = 0;
  const upstream = async () => { upstreamCalls++; return Response.json({ data: [] }); };

  const provision = (endpoint, origin) => signedDemoRequest(request("/api/v1/auth/" + endpoint, {
    host: new URL(origin).host, method: "POST", headers: { origin },
  }), pinnedEnv, upstream);

  for (const endpoint of endpoints) {
    assert.equal((await provision(endpoint, local)).status, 200, endpoint);
    assert.equal((await provision(endpoint, browser)).status, 404, endpoint);
  }
  assert.equal(upstreamCalls, endpoints.length);

  writeFileSync(file, browser);
  for (const endpoint of endpoints) {
    assert.equal((await provision(endpoint, local)).status, 404, endpoint);
    assert.equal((await provision(endpoint, browser)).status, 404, endpoint);
  }
  writeFileSync(file, "invalid pin");
  assert.equal((await provision("register", local)).status, 404);
  assert.equal(upstreamCalls, endpoints.length);
});

test("signed protected mutation retains application CSRF, request bytes and two separate Secure cookies", async () => {
  const file = join(mkdtempSync(join(tmpdir(), "base-ielts-origin-test-")), "public-origin.txt");
  writeFileSync(file, browser);
  const externalEnv = { ...env, BASE_G02_TUNNEL_ORIGIN_FILE: file };
  const target = "/api/v1/auth/login?example=%27";
  const payload = JSON.stringify({ email: "fixture@identity-test.invalid" });
  const key = readKey(env.BASE_GATEWAY_KEY_ID, env.BASE_GATEWAY_KEY_HEX);
  const verify = mockGateway({ keys: [key], audience: "https://base-ielts-demo.local" });
  const response = await signedDemoRequest(request(target, { method: "POST", body: payload, headers: {
    origin: browser, "content-type": "application/json", cookie: preauth + "; discard=1", "x-csrf-token": "fixture-csrf",
  } }), externalEnv, async (url, init) => {
    assert.equal(url, backend + target);
    assert.equal(init.method, "POST");
    assert.equal(init.headers.get("origin"), browser);
    assert.equal(init.headers.get("cookie"), preauth);
    assert.equal(init.headers.get("x-csrf-token"), "fixture-csrf");
    assert.equal(init.body.toString(), payload);
    assert.equal(verify({ target, ...init, bytes: init.body }), true);
    const headers = new Headers();
    headers.append("set-cookie", auth + cookieOptions);
    headers.append("set-cookie", preauth + cookieOptions + "; Max-Age=0");
    return Response.json({ user: "fixture" }, { headers });
  });
  assert.equal(response.status, 200);
  assert.deepEqual(response.headers.getSetCookie(), [auth + cookieOptions, preauth + cookieOptions + "; Max-Age=0"]);
  assert.deepEqual(await response.json(), { user: "fixture" });
});
