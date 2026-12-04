import { createHash, createHmac, randomBytes, timingSafeEqual } from "node:crypto";

const keyIdPattern = /^[a-z0-9][a-z0-9_-]{0,31}$/u;
const noncePattern = /^[a-f0-9]{32}$/u;
const signaturePattern = /^[a-f0-9]{64}$/u;
const timestampPattern = /^[0-9]{10}$/u;
export const signedHeaders = ["accept", "content-type", "cookie", "if-match", "origin",
  "publication-operation-id", "x-csrf-token"];
const fields = {
  key: "x-base-gateway-key", timestamp: "x-base-gateway-time",
  nonce: "x-base-gateway-nonce", signature: "x-base-gateway-signature",
  bodyDigest: "x-base-gateway-body-sha256",
};

export function readKey(id, hex) {
  if (typeof id !== "string" || !keyIdPattern.test(id) ||
      typeof hex !== "string" || !signaturePattern.test(hex)) throw new Error("Invalid gateway key configuration");
  return { id, secret: Buffer.from(hex, "hex") };
}

function authenticatedPayload(audience, method, target, headers, bodyDigest, key, timestamp, nonce) {
  return JSON.stringify(["base-ielts-g02-bff-v1", audience, method, target, key, timestamp, nonce,
    bodyDigest, signedHeaders.map(name => headers.get(name))]);
}

function signature(secret, audience, method, target, headers, bodyDigest, key, timestamp, nonce) {
  const payload = authenticatedPayload(audience, method, target, headers, bodyDigest, key, timestamp, nonce);
  return createHmac("sha256", secret).update(payload).digest();
}

export function signRequest(headers, { key, audience, method, target, bytes }, now = Date.now) {
  const nonce = randomBytes(16).toString("hex");
  const timestamp = String(Math.floor(now() / 1000));
  headers.set(fields.key, key.id);
  headers.set(fields.timestamp, timestamp);
  headers.set(fields.nonce, nonce);
  const bodyDigest = createHash("sha256").update(bytes).digest("hex");
  headers.set(fields.bodyDigest, bodyDigest);
  headers.set(fields.signature, signature(key.secret, audience, method, target, headers,
    bodyDigest, key.id, timestamp, nonce).toString("hex"));
}

// Prototype for a single test process. A deployed verifier needs a shared atomic replay store.
export function mockGateway({ keys, audience, now = Date.now, skewSeconds = 30, limit = 4096 }) {
  const seen = new Map();
  return ({ headers, method, target, bytes }) => {
    const id = headers.get(fields.key) ?? "";
    const timestamp = headers.get(fields.timestamp) ?? "";
    const nonce = headers.get(fields.nonce) ?? "";
    const supplied = headers.get(fields.signature) ?? "";
    const bodyDigest = headers.get(fields.bodyDigest) ?? "";
    const key = keys.find(candidate => candidate.id === id);
    if (!key || !timestampPattern.test(timestamp) || !noncePattern.test(nonce) ||
        !signaturePattern.test(supplied) || !signaturePattern.test(bodyDigest)) return false;

    const current = Math.floor(now() / 1000);
    const signedAt = Number(timestamp);
    if (Math.abs(current - signedAt) > skewSeconds) return false;

    const expected = signature(key.secret, audience, method, target, headers, bodyDigest, id, timestamp, nonce);
    if (!timingSafeEqual(expected, Buffer.from(supplied, "hex")) ||
        !timingSafeEqual(createHash("sha256").update(bytes).digest(), Buffer.from(bodyDigest, "hex"))) return false;

    for (const [value, expiry] of seen) if (expiry < current) seen.delete(value);
    const replayKey = id + ":" + nonce;
    if (seen.has(replayKey) || seen.size >= limit) return false;
    seen.set(replayKey, signedAt + skewSeconds);
    return true;
  };
}
