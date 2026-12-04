import { NextResponse } from "next/server";
import { demoBrowserOrigin, demoEnabled } from "./server/demo/origin.mjs";

export function proxy(request: Request) {
  if (!demoEnabled()) return NextResponse.next();
  if (!demoBrowserOrigin(request.headers.get("host"))) {
    return new NextResponse(null, { status: 404, headers: { "cache-control": "no-store" } });
  }
  return NextResponse.next();
}
