import { createServer } from "node:https";
import { request } from "node:http";
import { readFileSync } from "node:fs";
import { join } from "node:path";

const artifacts = process.env.BASE_M27_ARTIFACTS;
const publicOrigin = process.env.BASE_STUDENT_FIXTURE_ORIGIN;
const identityOrigin = process.env.BASE_M27_IDENTITY_ORIGIN;

function fixturePort(origin) {
  if (!/^http:\/\/127\.0\.0\.1:[1-9]\d{3,4}$/.test(origin ?? "")) return 0;
  return Number(origin.slice(origin.lastIndexOf(":") + 1));
}

const publicPort = fixturePort(publicOrigin);
const identityPort = fixturePort(identityOrigin);
const tlsPort = Number(process.env.BASE_M27_TLS_PORT);
const nextPort = Number(process.env.BASE_M27_NEXT_PORT);
const ports = [publicPort, tlsPort, nextPort, ...(identityOrigin ? [identityPort] : [])];
if (process.env.BASE_M27_PUBLIC_FIXTURE !== "true" || !artifacts
    || !ports.every(port => Number.isInteger(port) && port >= 1024 && port <= 65535)
    || new Set(ports).size !== ports.length) {
  throw new Error("Dedicated loopback Student fixture settings required");
}

const authority = "127.0.0.1:" + tlsPort;
const publicPaths = [
  /^\/api\/v1\/public\/courses(?:\/[^/]+\/levels)?$/,
  /^\/api\/v1\/public\/levels\/[^/]+\/lessons$/,
  /^\/api\/v1\/public\/lessons\/[^/]+$/,
  /^\/api\/v1\/reading(?:\/[^/]+(?:\/exercises)?|\/slug\/[^/]+)?$/,
  /^\/api\/v1\/exercises(?:\/[^/]+|\/slug\/[^/]+)?$/,
];
const identityPaths = new Map([
  ["/api/v1/auth/csrf", ["GET"]],
  ["/api/v1/auth/register", ["POST"]],
  ["/api/v1/auth/resend-verification", ["POST"]],
  ["/api/v1/auth/verify-email", ["POST"]],
  ["/api/v1/auth/login", ["POST"]],
  ["/api/v1/auth/logout", ["POST"]],
  ["/api/v1/users/me", ["GET", "PATCH"]],
]);

const server = createServer({
  cert: readFileSync(join(artifacts, "certificate.pem")),
  key: readFileSync(join(artifacts, "private.key")),
}, (incoming, outgoing) => {
  const target = incoming.url;
  if (incoming.headers.host !== authority || !target?.startsWith("/") || target.startsWith("//")) {
    outgoing.writeHead(421, { "Cache-Control": "no-store" }).end();
    return;
  }

  const pathname = target.split("?", 1)[0];
  if (/[%](?:2e|2f|5c)|\\|\/\.{1,2}(?:\/|$)/i.test(pathname)) {
    outgoing.writeHead(404, { "Cache-Control": "no-store" }).end();
    return;
  }
  const isPublic = incoming.method === "GET" && publicPaths.some(pattern => pattern.test(pathname));
  const isIdentity = identityPort && identityPaths.get(pathname)?.includes(incoming.method);
  const isBrowserPage = pathname === "/" || pathname === "/student" || pathname.startsWith("/student/")
    || pathname.startsWith("/_next/static/") || pathname === "/favicon.ico"
    || (identityPort && (pathname === "/account" || pathname.startsWith("/account/") || pathname === "/auth/verify-email"));
  if (!isPublic && !isIdentity && !(isBrowserPage && incoming.method === "GET")) {
    outgoing.writeHead(404, { "Cache-Control": "no-store" }).end();
    return;
  }

  const headers = isPublic ? { accept: "application/json" } : { ...incoming.headers };
  if (!isPublic) {
    for (const key of Object.keys(headers)) {
      if (key === "forwarded" || key.startsWith("x-forwarded-")) delete headers[key];
    }
    headers["x-forwarded-proto"] = "https";
    headers["x-forwarded-host"] = authority;
  }

  const upstream = request({
    hostname: "127.0.0.1",
    port: isPublic ? publicPort : isIdentity ? identityPort : nextPort,
    path: target,
    method: incoming.method,
    headers,
  }, response => {
    if (isPublic && response.headers["set-cookie"]) {
      response.resume();
      outgoing.writeHead(502, { "Cache-Control": "no-store" }).end();
      return;
    }
    outgoing.writeHead(response.statusCode, response.headers);
    response.pipe(outgoing);
  });
  upstream.setTimeout(10_000, () => upstream.destroy());
  upstream.on("error", () => {
    if (outgoing.destroyed) return;
    if (outgoing.headersSent) outgoing.destroy();
    else outgoing.writeHead(502, { "Cache-Control": "no-store" }).end();
  });
  outgoing.on("close", () => {
    if (!outgoing.writableEnded) upstream.destroy();
  });
  if (isPublic) upstream.end();
  else incoming.pipe(upstream);
});
server.listen(tlsPort, "127.0.0.1");
