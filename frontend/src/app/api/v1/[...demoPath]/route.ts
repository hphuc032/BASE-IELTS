import { signedDemoRequest } from "../../../../server/demo/request.mjs";

export const dynamic = "force-dynamic";
export const runtime = "nodejs";

function handle(request: Request) {
  return signedDemoRequest(request);
}

export { handle as GET, handle as HEAD, handle as POST, handle as PUT, handle as PATCH, handle as DELETE, handle as OPTIONS };
