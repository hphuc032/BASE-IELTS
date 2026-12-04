import { findRoute } from "./routes.mjs";
import { signedHeaders, signRequest } from "./gateway.mjs";

const MAX_BODY = 768 * 1024;
const MAX_TARGET = 8192;
const MAX_HEADER = 16384;
const responseHeaders = ["content-type", "etag", "retry-after", "content-language"];
const identityCookies = new Set(["__Secure-BASEIELTS-AUTH", "__Secure-BASEIELTS-PREAUTH"]);

function configuration(value, allowLoopback) {
  const parsed = new URL(value);
  const local = allowLoopback && parsed.protocol === "http:" && parsed.hostname === "127.0.0.1" && parsed.port;
  if (!(parsed.protocol === "https:" || local) || parsed.username || parsed.password ||
      parsed.pathname !== "/" || parsed.search || parsed.hash) throw new Error("Expected a fixed HTTPS origin");
  return parsed.origin;
}

function failure(status, code, extra = {}) {
  return Response.json({ error: { code, message: "Request could not be completed.", details: [] } },
    { status, headers: { "cache-control": "no-store", ...extra } });
}

function connectionTokens(headers) {
  return (headers.get("connection") ?? "").split(",").map(value => value.trim().toLowerCase());
}

function requestHeaders(request, projection) {
  const headers = new Headers();
  const hopNames = connectionTokens(request.headers);
  for (const name of signedHeaders) {
    if (hopNames.includes(name)) throw new Error("Invalid request header boundary");
    let value = request.headers.get(name);
    if (name === "cookie" && value) {
      value = projection ? null : value.split(";").map(part => part.trim())
        .filter(part => identityCookies.has(part.split("=", 1)[0])).join("; ");
    }
    if (value) {
      if (value.length > MAX_HEADER || /[\u0000-\u001f\u007f]/u.test(value)) throw new Error("Invalid request header value");
      headers.set(name, value);
    }
  }
  if (!headers.has("accept")) headers.set("accept", "*/*");
  return headers;
}

async function readBody(request, signal, limit = MAX_BODY) {
  if (!request.body) return Buffer.alloc(0);
  const length = request.headers.get("content-length");
  if (length !== null && (!/^[0-9]+$/u.test(length) || Number(length) > limit)) return null;
  const reader = request.body.getReader();
  const cancel = () => { void reader.cancel().catch(() => {}); };
  signal.addEventListener("abort", cancel, { once: true });
  try {
    const chunks = [];
    let size = 0;
    while (true) {
      signal.throwIfAborted();
      const { value, done } = await reader.read();
      signal.throwIfAborted();
      if (done) return Buffer.concat(chunks, size);
      size += value.byteLength;
      if (size > limit) {
        cancel();
        return null;
      }
      chunks.push(value);
    }
  } finally {
    signal.removeEventListener("abort", cancel);
    reader.releaseLock();
  }
}

function validCookie(cookie) {
  const [nameValue, ...parts] = cookie.split(";");
  const name = nameValue.split("=", 1)[0];
  if (!identityCookies.has(name) || !nameValue.includes("=")) return false;
  const attributes = new Map();
  for (const part of parts) {
    const [rawName, ...value] = part.trim().split("=");
    const attribute = rawName.toLowerCase();
    if (attributes.has(attribute) || !["secure", "httponly", "samesite", "path", "max-age", "expires"].includes(attribute)) return false;
    attributes.set(attribute, value.join("="));
  }
  return attributes.get("secure") === "" && attributes.get("httponly") === "" &&
    attributes.get("samesite")?.toLowerCase() === "lax" && attributes.get("path") === "/api/v1";
}

async function relay(upstream, projection, signal) {
  const status = upstream.status;
  if (status >= 500 || (status >= 300 && status < 400)) {
    void upstream.body?.cancel().catch(() => {});
    const retry = upstream.headers.get("retry-after");
    return failure(status >= 500 ? status : 502, "UPSTREAM_UNAVAILABLE",
      retry && /^[0-9]+$/u.test(retry) ? { "retry-after": retry } : {});
  }
  const headers = new Headers({ "cache-control": "no-store", "x-content-type-options": "nosniff" });
  const hopNames = connectionTokens(upstream.headers);
  const lineCookies = upstream.headers.getSetCookie();
  const names = lineCookies.map(value => value.split("=", 1)[0]);
  if (lineCookies.length && (projection || hopNames.includes("set-cookie") ||
      new Set(names).size !== names.length || !lineCookies.every(validCookie))) {
    void upstream.body?.cancel().catch(() => {});
    return failure(502, "UPSTREAM_UNAVAILABLE");
  }
  for (const name of responseHeaders) {
    const value = upstream.headers.get(name);
    if (value !== null && !hopNames.includes(name)) headers.set(name, value);
  }
  const type = headers.get("content-type");
  if (upstream.body && (!type || !/^(application\/(?:json|problem\+json|octet-stream))\s*(;|$)/iu.test(type) ||
      (status >= 400 && !/^application\/(?:json|problem\+json)\s*(;|$)/iu.test(type)))) {
    void upstream.body.cancel().catch(() => {});
    return failure(502, "UPSTREAM_UNAVAILABLE");
  }
  for (const cookie of lineCookies) headers.append("set-cookie", cookie);
  if (status >= 400) {
    let safe = { code: "UPSTREAM_REJECTED", details: [] };
    try {
      const bytes = await readBody(upstream, signal, 16384);
      const input = bytes && JSON.parse(bytes.toString("utf8")).error;
      if (typeof input?.code === "string" && /^[A-Z][A-Z0-9_]{0,63}$/u.test(input.code)) {
        safe = { code: input.code, details: Array.isArray(input.details) ? [] : {} };
        if (typeof input.traceId === "string" && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/iu.test(input.traceId)) {
          safe.traceId = input.traceId;
        }
      }
    } catch {
      signal.throwIfAborted();
    }
    headers.set("content-type", "application/json");
    return Response.json({ error: { ...safe, message: "Request could not be completed." } }, { status, headers });
  }
  return new Response(upstream.body, { status, headers });
}

export function createBff({ upstreamOrigin, browserOrigin, key, allowLoopback = false,
  publicProjectionFixture = false, restrictPublicAccountCreation = false, audience, timeoutMs = 10000, fetcher = fetch, now = Date.now }) {
  const upstream = configuration(upstreamOrigin, allowLoopback);
  const browser = configuration(browserOrigin, allowLoopback);
  if (publicProjectionFixture && !(allowLoopback && upstream.startsWith("http://127.0.0.1:"))) {
    throw new Error("Public projection requires the isolated loopback fixture");
  }
  return async function proxy(request) {
    const incoming = new URL(request.url);
    if (incoming.pathname.length + incoming.search.length > MAX_TARGET) {
      return failure(400, "INVALID_REQUEST");
    }
    if (restrictPublicAccountCreation && /^\/api\/v1\/auth\/(?:register|resend-verification|verify-email)$/u.test(incoming.pathname)) {
      return failure(404, "NOT_FOUND");
    }
    const route = findRoute(incoming.pathname, publicProjectionFixture);
    if (!route) return failure(404, "NOT_FOUND");
    if (!route.methods.includes(request.method)) return failure(405, "METHOD_NOT_ALLOWED", { allow: route.methods.join(", ") });
    if (request.method !== "GET" && request.headers.get("origin") !== browser) {
      return failure(403, "ORIGIN_NOT_ALLOWED");
    }
    if (request.headers.has("content-encoding")) return failure(415, "UNSUPPORTED_MEDIA");

    let headers;
    try {
      headers = requestHeaders(request, route.publicFixture);
    } catch {
      return failure(400, "INVALID_REQUEST");
    }

    const timeout = AbortSignal.timeout(timeoutMs);
    const signal = AbortSignal.any([request.signal, timeout]);
    try {
      const bytes = await readBody(request, signal);
      if (bytes === null) return failure(413, "BODY_TOO_LARGE");
      const target = incoming.pathname + incoming.search;
      signRequest(headers, { key, audience: audience ?? upstream, method: request.method, target, bytes }, now);
      const response = await fetcher(upstream + target, {
        method: request.method, headers, body: bytes.length ? bytes : undefined,
        redirect: "manual", cache: "no-store", signal,
      });
      return await relay(response, route.publicFixture, signal);
    } catch {
      if (request.signal.aborted) return failure(499, "REQUEST_CANCELLED");
      return timeout.aborted ? failure(504, "UPSTREAM_TIMEOUT") : failure(502, "UPSTREAM_UNAVAILABLE");
    }
  };
}
