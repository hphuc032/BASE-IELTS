import { createServer } from "node:https";
import { createServer as createHttpServer, request } from "node:http";
import { existsSync, readFileSync, unlinkSync } from "node:fs";
import { join } from "node:path";

const artifacts = process.env.BASE_M27_ARTIFACTS;
const [tlsPort, nextPort, staffPort, publicPort] = [
  "BASE_M28_TLS_PORT", "BASE_M28_NEXT_PORT", "BASE_M28_SERVER_PORT", "BASE_M28_PUBLIC_PORT",
].map(key => Number(process.env[key]));
const ports = [tlsPort, nextPort, staffPort, publicPort];
if (process.env.BASE_M28_FIXTURE !== "true" || !artifacts
    || !ports.every(port => Number.isInteger(port) && port >= 1024 && port <= 65535)
    || new Set(ports).size !== ports.length) {
  throw new Error("Dedicated M2.8 loopback fixture settings required");
}

const authority = "127.0.0.1:" + tlsPort;
const manual = process.env.BASE_M28_MANUAL_PUBLIC === "true";
const lostReceipt = join(artifacts, "drop-next-publication-receipt");
const publish = /^\/api\/v1\/teacher\/(reading|exercises)\/[a-f0-9-]{36}\/drafts\/[a-f0-9-]{36}\/publish$/;
const publicRoutes = [
  /^\/api\/v1\/public\/courses(?:\/[^/]+\/levels)?$/,
  /^\/api\/v1\/public\/levels\/[^/]+\/lessons$/,
  /^\/api\/v1\/public\/lessons\/[^/]+$/,
  /^\/api\/v1\/reading(?:\/[^/]+(?:\/exercises)?|\/slug\/[^/]+)?$/,
  /^\/api\/v1\/exercises(?:\/[^/]+|\/slug\/[^/]+)?$/,
];
const accountRoutes = new Map([
  ["/api/v1/auth/csrf", ["GET"]],
  ["/api/v1/auth/register", ["POST"]],
  ["/api/v1/auth/resend-verification", ["POST"]],
  ["/api/v1/auth/verify-email", ["POST"]],
  ["/api/v1/auth/login", ["POST"]],
  ["/api/v1/auth/logout", ["POST"]],
  ["/api/v1/users/me", ["GET", "PATCH"]],
]);
const actions = ["GET", "POST", "PUT", "PATCH", "DELETE"];

function handle(incoming, outgoing) {
  const target = incoming.url;
  if (incoming.headers.host !== authority || !target?.startsWith("/") || target.startsWith("//")) {
    outgoing.writeHead(421, { "Cache-Control": "no-store" }).end();
    return;
  }
  const path = target.split("?", 1)[0];
  if (/%(?:2e|2f|5c)|\\|\/\.{1,2}(?:\/|$)/i.test(path)) {
    outgoing.writeHead(404, { "Cache-Control": "no-store" }).end();
    return;
  }

  const project = incoming.method === "GET" && publicRoutes.some(pattern => pattern.test(path));
  const staff = !manual && path.startsWith("/api/v1/teacher/") && actions.includes(incoming.method);
  const account = !manual && accountRoutes.get(path)?.includes(incoming.method);
  const pages = manual
    ? /^\/(?:favicon\.ico$|_next\/static\/|student(?:\/|$))/
    : /^\/(?:$|favicon\.ico$|_next\/static\/|auth\/verify-email$|(?:teacher|student|account)(?:\/|$))/;
  const page = incoming.method === "GET" && pages.test(path);
  if (!project && !staff && !account && !page) {
    outgoing.writeHead(404, { "Cache-Control": "no-store" }).end();
    return;
  }

  const headers = project ? { accept: "application/json" } : manual ? { host: authority } : { ...incoming.headers };
  if (!project && !manual) {
    for (const key of Object.keys(headers)) {
      if (key === "forwarded" || key.startsWith("x-forwarded-")) delete headers[key];
    }
    headers["x-forwarded-proto"] = "https";
    headers["x-forwarded-host"] = authority;
  }

  const upstream = request({
    hostname: "127.0.0.1",
    port: project ? publicPort : staff || account ? staffPort : nextPort,
    path: target,
    method: incoming.method,
    headers,
  }, response => {
    if ((project || manual) && response.headers["set-cookie"]) {
      response.resume();
      outgoing.writeHead(502, { "Cache-Control": "no-store" }).end();
      return;
    }
    if (staff && incoming.method === "POST" && publish.test(path)
        && response.statusCode >= 200 && response.statusCode < 300 && existsSync(lostReceipt)) {
      unlinkSync(lostReceipt);
      response.resume();
      response.on("end", () => {
        // Hide a successfully committed receipt without an automatic HTTP replay.
        outgoing.writeHead(response.statusCode, {
          "Cache-Control": "no-store", "Content-Type": "application/json", "Content-Length": "2",
        });
        outgoing.write("{", () => outgoing.destroy());
      });
      return;
    }
    outgoing.writeHead(response.statusCode, response.headers);
    response.pipe(outgoing);
  });
  upstream.setTimeout(10_000, () => upstream.destroy());
  upstream.on("error", () => {
    if (outgoing.destroyed) return;
    if (outgoing.headersSent) outgoing.destroy();
    else outgoing.writeHead(503, { "Cache-Control": "no-store" }).end();
  });
  outgoing.on("close", () => {
    if (!outgoing.writableEnded) upstream.destroy();
  });
  if (project) upstream.end();
  else incoming.pipe(upstream);
}

const server = manual ? createHttpServer(handle) : createServer({
  cert: readFileSync(join(artifacts, "certificate.pem")),
  key: readFileSync(join(artifacts, "private.key")),
}, handle);

server.listen(tlsPort, "127.0.0.1");
