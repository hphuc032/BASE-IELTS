import { Suspense } from "react";
import { notFound } from "next/navigation";
import { connection } from "next/server";
import { demoEnabled, localOrigin } from "../../../server/demo/origin.mjs";
import { signedDemoRequest } from "../../../server/demo/request.mjs";
import { CollectionPanel } from "../collection";
import { fixtureOrigin, parseQuery, parseRoute, querySuffix, rootFor, uiPath, type PageQuery, type RawQuery, type Route } from "../contract";
import { readProjection } from "../public-api";
import { RelatedExercises } from "../related";
import { Breadcrumbs, collectTitle, ExerciseFacts, Heading, Loading, PassageText, Problem, StudentHome, StudentShell } from "../views";
import "../student.css";

export const metadata = { title: "Student | BASE IELTS", robots: { index: false, follow: false } };

type ContentRoute = Exclude<Route, { kind: "home" }>;

export default async function StudentPage({ params, searchParams }: {
  params: Promise<{ path?: string[] }>;
  searchParams: Promise<RawQuery>;
}) {
  await connection();
  const demo = demoEnabled();
  const origin = demo
    ? fixtureOrigin(process.env.BASE_STUDENT_UI_FIXTURE, localOrigin(process.env.BASE_G02_FRONTEND_ORIGIN) ?? undefined)
    : fixtureOrigin(process.env.BASE_STUDENT_UI_FIXTURE, process.env.BASE_STUDENT_FIXTURE_ORIGIN);
  if (!origin) notFound();
  const route = parseRoute((await params).path ?? []);
  if (!route) notFound();
  if (route.kind === "home") return <StudentShell route={route}><StudentHome /></StudentShell>;
  const query = parseQuery(route, await searchParams);
  return <StudentShell route={route}>
    {query
      ? <Suspense fallback={<Loading text="Loading student content…" />}><Content key={uiPath(route) + querySuffix(query)} route={route} query={query} origin={origin} demo={demo} /></Suspense>
      : <><Heading title={route.kind === "passage" ? "Reading passage" : route.kind === "exercise" ? "Exercise" : collectTitle(route.kind)} />
        <Problem state="invalid" /><a href={uiPath(route)}>Clear filters</a></>}
  </StudentShell>;
}

async function Content({ route, query, origin, demo }: { route: ContentRoute; query: PageQuery; origin: string; demo: boolean }) {
  const fetcher: typeof fetch | undefined = demo
    ? (input, init) => {
      const request = new Request(input, init);
      request.headers.set("host", new URL(origin).host);
      return signedDemoRequest(request);
    }
    : undefined;
  const result = await readProjection(route, query, { origin, fetcher });
  if (route.kind !== "passage" && route.kind !== "exercise") {
    return <CollectionPanel route={route} initialQuery={query} initial={result} />;
  }
  const section = rootFor(route);
  if (result.status !== "ready") {
    return <><Heading title={route.kind === "passage" ? "Reading passage" : "Exercise"} />
      <Problem state={result.status} href={uiPath(route)} back={"/student/" + section} /></>;
  }
  const item = result.value;
  if (item.kind === "passage") {
    const passage = item.data;
    return <>
      <Breadcrumbs route={route} title={passage.title} />
      <Heading title={passage.title}>{passage.topic && <span className="student-label">{passage.topic.name}</span>}
        {passage.summary && <p>{passage.summary}</p>}
      </Heading>
      <PassageText value={passage} />
      <RelatedExercises passageId={passage.id} />
    </>;
  }
  if (item.kind === "exercise") return <>
    <Breadcrumbs route={route} title={item.data.title} />
    <Heading title={item.data.title}>{item.data.summary && <p>{item.data.summary}</p>}</Heading>
    <section className="student-card student-exercise-info" aria-label="Exercise information"><ExerciseFacts value={item.data} /></section>
  </>;
  return <Problem state="unavailable" href={uiPath(route)} />;
}
