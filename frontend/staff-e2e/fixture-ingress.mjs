import { createServer } from "node:https";
import { request } from "node:http";
import { existsSync, readFileSync, unlinkSync } from "node:fs";
import { join } from "node:path";

const directory = process.env.BASE_M26_ARTIFACTS;
const tlsPort = Number(process.env.BASE_M26_TLS_PORT);
const nextPort = Number(process.env.BASE_M26_NEXT_PORT);
const backendPort = Number(process.env.BASE_M26_SERVER_PORT);
const ports = [tlsPort, nextPort, backendPort];
if (process.env.BASE_M26_STAFF_FIXTURE !== "true" || !directory
    || !ports.every(port => Number.isInteger(port) && port >= 1024 && port <= 65535)
    || new Set(ports).size !== ports.length) {
  throw new Error("Dedicated fixture settings required");
}

const authority = "127.0.0.1:" + tlsPort;
const dropped = join(directory, "drop-next-publication-receipt");
const publishPath = /^\/api\/v1\/teacher\/(reading|exercises)\/[a-f0-9-]{36}\/drafts\/[a-f0-9-]{36}\/publish$/;
const server = createServer({
  cert: readFileSync(join(directory, "certificate.pem")),
  key: readFileSync(join(directory, "private.key")),
}, (incoming, outgoing) => {
  if (incoming.headers.host !== authority || !incoming.url?.startsWith("/") || incoming.url.startsWith("//")) {
    outgoing.writeHead(421, { "Cache-Control": "no-store" }).end();
    return;
  }
  const headers = { ...incoming.headers };
  for (const key of Object.keys(headers)) {
    if (key === "forwarded" || key.startsWith("x-forwarded-")) delete headers[key];
  }
  headers["x-forwarded-proto"] = "https";
  headers["x-forwarded-host"] = authority;
  const api = incoming.url.startsWith("/api/v1/");
  const upstream = request({
    hostname: "127.0.0.1",
    port: api ? backendPort : nextPort,
    path: incoming.url,
    method: incoming.method,
    headers,
  }, response => {
    const observedPath = incoming.url.split("?", 1)[0];
    if (incoming.method === "POST" && publishPath.test(observedPath)
        && response.statusCode >= 200 && response.statusCode < 300 && existsSync(dropped)) {
      unlinkSync(dropped);
      response.resume();
      response.on("end", () => {
        // Start a response so the browser cannot replay the POST after an empty socket close.
        outgoing.writeHead(response.statusCode, {
          "Cache-Control": "no-store",
          "Content-Type": "application/json",
          "Content-Length": "2",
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
    if (outgoing.headersSent) outgoing.destroy();
    else outgoing.writeHead(503, { "Cache-Control": "no-store" }).end();
  });
  incoming.pipe(upstream);
});
server.listen(tlsPort, "127.0.0.1");
