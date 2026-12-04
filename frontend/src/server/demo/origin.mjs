import { readFileSync, statSync } from "node:fs";
import { isAbsolute } from "node:path";

const loopback = /^http:\/\/127\.0\.0\.1:([0-9]{1,5})$/u;
const quickTunnel = /^https:\/\/[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.trycloudflare\.com$/u;
const signingAudience = "https://base-ielts-demo.local";

export function localOrigin(value) {
  const match = typeof value === "string" && loopback.exec(value);
  const port = match && Number(match[1]);
  return port >= 1024 && port <= 65535 && value.endsWith(":" + port) ? value : null;
}

export function demoEnabled(env = process.env) {
  return env.BASE_G02_LOCAL_TUNNEL === "true";
}

function publicOrigin(env) {
  const path = env.BASE_G02_TUNNEL_ORIGIN_FILE;
  if (!path || !isAbsolute(path)) return null;
  try {
    const file = statSync(path);
    if (!file.isFile() || file.size > 128) return null;
    const value = readFileSync(path, "utf8").trim();
    return quickTunnel.test(value) ? value : null;
  } catch (error) {
    return error.code === "ENOENT" ? undefined : null;
  }
}

export function demoBrowserContext(host, env = process.env) {
  if (!demoEnabled(env) || typeof host !== "string") return null;
  const local = localOrigin(env.BASE_G02_FRONTEND_ORIGIN);
  if (!local) return null;
  const external = publicOrigin(env);
  if (host === new URL(local).host) {
    return { origin: local, allowAccountProvisioning: external === undefined };
  }
  if (external && host === new URL(external).host) {
    return { origin: external, allowAccountProvisioning: false };
  }
  return null;
}

export function demoBrowserOrigin(host, env = process.env) {
  return demoBrowserContext(host, env)?.origin ?? null;
}

export function demoTransport(env = process.env) {
  const backend = localOrigin(env.BASE_BACKEND_ORIGIN);
  if (!demoEnabled(env) || !backend) return null;
  return { upstreamOrigin: backend, audience: signingAudience, keyId: env.BASE_GATEWAY_KEY_ID, keyHex: env.BASE_GATEWAY_KEY_HEX };
}
