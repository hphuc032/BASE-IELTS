import { demoBrowserOrigin, localOrigin } from "../../../server/demo/origin.mjs";

export const dynamic = "force-dynamic";
export const runtime = "nodejs";

export function GET(request: Request) {
  const local = localOrigin(process.env.BASE_G02_FRONTEND_ORIGIN);
  const headers = { "cache-control": "no-store", "content-type": "text/plain; charset=utf-8" };
  if (!local || demoBrowserOrigin(request.headers.get("host")) !== local) {
    return new Response(null, { status: 404, headers });
  }
  return new Response("base-ielts-local-tunnel-ready", { headers });
}
