import { createBff } from "./bff.mjs";
import { readKey } from "./gateway.mjs";
import { demoBrowserContext, demoTransport } from "./origin.mjs";

function rejected(status) {
  return new Response(null, {
    status,
    headers: { "cache-control": "no-store", "x-content-type-options": "nosniff" },
  });
}

export async function signedDemoRequest(request, env = process.env, fetcher = fetch) {
  const browser = demoBrowserContext(request.headers.get("host"), env);
  if (!browser) return rejected(404);
  const transport = demoTransport(env);
  if (!transport) return rejected(503);

  try {
    return await createBff({
      upstreamOrigin: transport.upstreamOrigin,
      audience: transport.audience,
      browserOrigin: browser.origin,
      key: readKey(transport.keyId, transport.keyHex),
      allowLoopback: true,
      publicProjectionFixture: true,
      restrictPublicAccountCreation: !browser.allowAccountProvisioning,
      fetcher,
    })(request);
  } catch {
    return rejected(503);
  }
}
