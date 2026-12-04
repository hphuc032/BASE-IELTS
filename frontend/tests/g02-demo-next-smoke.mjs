import assert from "node:assert/strict";
import { createServer, request } from "node:http";
import { randomBytes } from "node:crypto";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { mockGateway, readKey } from "../src/server/demo/gateway.mjs";

const host = "127.0.0.1";
const externalHost = "published-smoke.trycloudflare.com";
const id = "aaaaaaaa-aaaa-4aaa-aaaa-aaaaaaaaaaaa";
const key = readKey("test-local", randomBytes(32).toString("hex"));
const verify = mockGateway({ keys: [key], audience: "https://base-ielts-demo.local" });
const observations = [];
const backend = createServer(async (req, res) => {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const bytes = Buffer.concat(chunks);
  const headers = new Headers(req.headers);
  if (!verify({ method: req.method, target: req.url, bytes, headers })) return void res.writeHead(403).end();
  observations.push(req.url);
  res.setHeader("Content-Type", "application/json");
  if (req.url.startsWith("/api/v1/public/courses")) {
    assert.equal(headers.get("cookie"), null);
    return void res.end(JSON.stringify({ data: [{ id, slug: "smoke-course", title: "Signed local smoke course",
      description: null, displayOrder: 1 }], page: { number: 0, size: 20, totalElements: 1, totalPages: 1 } }));
  }
  if (req.url === "/api/v1/auth/login") {
    assert.equal(headers.get("origin"), "https://" + externalHost);
    assert.equal(headers.get("x-csrf-token"), "fixture-csrf");
    res.setHeader("Set-Cookie", ["__Secure-BASEIELTS-AUTH=opaque; Path=/api/v1; Secure; HttpOnly; SameSite=Lax",
      "__Secure-BASEIELTS-PREAUTH=; Path=/api/v1; Secure; HttpOnly; SameSite=Lax; Max-Age=0"]);
    return void res.end(JSON.stringify({ data: { name: "fixture" } }));
  }
  res.end(JSON.stringify({ data: [] }));
});
backend.listen(0, host);
await once(backend, "listening");

const portPicker = createServer().listen(0, host);
await once(portPicker, "listening");
const port = portPicker.address().port;
await new Promise((resolve, reject) => portPicker.close((error) => error ? reject(error) : resolve()));
const local = "http://" + host + ":" + port;
const pin = join(mkdtempSync(join(tmpdir(), "base-ielts-next-smoke-")), "public-origin.txt");

const next = spawn(process.execPath, ["node_modules/next/dist/bin/next", "start", "--hostname", host, "--port", String(port)], {
  windowsHide: true,
  env: { ...process.env, BASE_G02_LOCAL_TUNNEL: "true", BASE_G02_FRONTEND_ORIGIN: local,
    BASE_BACKEND_ORIGIN: "http://" + host + ":" + backend.address().port, BASE_G02_TUNNEL_ORIGIN_FILE: pin,
    BASE_GATEWAY_KEY_ID: key.id, BASE_GATEWAY_KEY_HEX: key.secret.toString("hex"),
    BASE_STAFF_UI_FIXTURE: "true", BASE_STUDENT_UI_FIXTURE: "true" },
  stdio: ["ignore", "pipe", "pipe"],
});
let logs = "";
for (const pipe of [next.stdout, next.stderr]) pipe.setEncoding("utf8").on("data", (data) => { logs += data; });

function probe(path, { browserHost = host + ":" + port, method = "GET", headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    const req = request({ hostname: host, port, path, method, timeout: 5000, headers: { host: browserHost, ...headers } }, async (res) => {
      try {
        const chunks = [];
        for await (const chunk of res) chunks.push(chunk);
        resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks).toString() });
      } catch (error) { reject(error); }
    });
    req.once("timeout", () => req.destroy(new Error("HTTP probe timed out")));
    req.once("error", reject);
    req.end(body);
  });
}

try {
  let readiness;
  for (let trial = 0; trial < 60; trial++) {
    if (next.exitCode !== null) throw new Error("Next stopped before readiness: " + logs);
    try {
      readiness = await probe("/_demo/ready");
      if (readiness.status === 200) break;
    } catch (error) {
      if (error.code !== "ECONNREFUSED") throw error;
    }
    await new Promise(resolve => setTimeout(resolve, 150));
  }
  assert.equal(readiness?.status, 200, logs);
  assert.equal(readiness?.body, "base-ielts-local-tunnel-ready");
  assert.equal(readiness?.headers["cache-control"], "no-store");
  assert.equal((await probe("/", { browserHost: externalHost })).status, 404);
  const provisioningPaths = ["register", "resend-verification", "verify-email"].map(path => "/api/v1/auth/" + path);
  for (const path of provisioningPaths) {
    const allowed = await probe(path, { method: "POST", headers: { origin: local } });
    assert.equal(allowed.status, 200, path);
  }
  writeFileSync(pin, "https://" + externalHost);
  assert.equal((await probe("/_demo/ready", { browserHost: externalHost })).status, 404);
  const teacher = await probe("/teacher", { browserHost: externalHost });
  assert.equal(teacher.status, 200);
  const student = await probe("/student/courses", { browserHost: externalHost, headers: { cookie: "must-not-forward" } });
  assert.equal(student.status, 200);
  assert.match(student.body, /Signed local smoke course/u);
  const read = await probe("/api/v1/public/courses?size=20", { browserHost: externalHost });
  assert.equal(read.status, 200);
  assert.match(read.body, /Signed local smoke course/u);
  const login = await probe("/api/v1/auth/login", { browserHost: externalHost, method: "POST", headers: {
    origin: "https://" + externalHost, "x-csrf-token": "fixture-csrf", "content-type": "application/json",
  }, body: '{"example":true}' });
  assert.equal(login.status, 200);
  assert.equal(login.headers["set-cookie"].length, 2);
  for (const path of provisioningPaths) {
    const localBlocked = await probe(path, { method: "POST", headers: { origin: local } });
    const externalBlocked = await probe(path, { browserHost: externalHost, method: "POST", headers: {
      origin: "https://" + externalHost,
    } });
    assert.equal(localBlocked.status, 404, path);
    assert.equal(externalBlocked.status, 404, path);
    assert.equal(observations.filter(url => url === path).length, 1, path);
  }
  assert.equal(observations.filter(url => url.startsWith("/api/v1/public/courses")).length, 2);
  console.log("PASS actual Next: local readiness, pinned Host and provisioning lockout on both names, signed Student SSR/browser API, Teacher route, and signed two-cookie relay");
} finally {
  if (next.exitCode === null) {
    const exit = once(next, "exit");
    next.kill();
    await exit;
  }
  backend.closeAllConnections();
  await new Promise(resolve => backend.close(resolve));
}
