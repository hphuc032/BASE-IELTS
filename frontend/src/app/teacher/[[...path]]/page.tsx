import { connection } from "next/server";
import { notFound } from "next/navigation";
import Workspace from "../workspace";
import { demoEnabled } from "../../../server/demo/origin.mjs";
import "../staff.css";
import "../demo-reflow.css";
import { fixtureEnabled, validRoute } from "../contract";

export const metadata = { title: "Staff workspace | BASE IELTS", robots: { index: false, follow: false } };

export default async function TeacherPage({ params }: { params: Promise<{ path?: string[] }> }) {
  await connection();
  if (!fixtureEnabled(process.env.BASE_STAFF_UI_FIXTURE, process.env.BASE_BACKEND_ORIGIN)) notFound();
  const { path = [] } = await params;
  if (!validRoute(path)) notFound();
  const workspace = <Workspace path={path} />;
  return demoEnabled() ? <div className="g02-demo-staff">{workspace}</div> : workspace;
}
