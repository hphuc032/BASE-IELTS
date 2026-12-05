import Link from "next/link";
import type { ReactNode } from "react";
import { RouteTitle } from "./route-title";
import { MAX_PAGE, rootFor, uiPath, type Collection, type Route } from "./contract";
import type { CollectionData, Exercise, Failure, PageMetadata, Passage } from "./public-api";

const sections = [
  { kind: "courses", title: "Courses", text: "Browse courses, choose a level and find the readings placed in each lesson." },
  { kind: "reading", title: "Reading", text: "Find and read published passages from the Reading library." },
  { kind: "exercises", title: "Exercises", text: "Explore published exercises, available modes and Exam durations." },
] as const;

export function StudentShell({ route, children }: { route: Route; children: ReactNode }) {
  const active = rootFor(route);
  return <div className="student">
    <div className="student-bar">
      <nav aria-label="Student navigation">
        <Link href="/student" prefetch={false} aria-current={active === "home" ? "page" : undefined}>Student home</Link>
        {sections.map(section => <Link key={section.kind} href={uiPath(section)} prefetch={false}
          aria-current={active === section.kind ? "page" : undefined}>{section.title}</Link>)}
      </nav>
      <span className="student-fixture">Isolated fixture</span>
    </div>
    {children}
  </div>;
}

export function StudentHome() {
  return <>
    <header className="student-heading student-hero">
      <RouteTitle title="Student home" />
      <p>Explore IELTS courses, read published passages and browse available exercises.</p>
    </header>
    <ul className="student-home-links">
      {sections.map(section => <li key={section.kind} className="student-card">
        <h2><Link href={uiPath(section)} prefetch={false}>{section.title}</Link></h2>
        <p>{section.text}</p>
      </li>)}
    </ul>
  </>;
}

export function Breadcrumbs({ route, title }: { route: Route; title?: string }) {
  if (route.kind === "home") return null;
  const active = sections.find(section => section.kind === rootFor(route));
  if (!active) return null;
  const topLevel = route.kind === active.kind;
  return <nav aria-label="Breadcrumb" className="student-breadcrumb"><ol>
    <li><Link href="/student" prefetch={false}>Student home</Link></li>
    {topLevel ? <li aria-current="page">{active.title}</li> : <>
      <li><Link href={uiPath(active)} prefetch={false}>{active.title}</Link></li>
      <li aria-current="page">{title}</li>
    </>}
  </ol></nav>;
}

export const collectTitle = (kind: Collection["kind"]) => ({
  courses: "Courses", levels: "Course levels", lessons: "Level lessons", lesson: "Lesson",
  reading: "Reading library", exercises: "Exercises",
})[kind];

export function Heading({ title, children }: { title: string; children?: ReactNode }) {
  return <header className="student-heading"><RouteTitle title={title} />{children}</header>;
}

export function Loading({ text = "Loading results…", announce = true }: { text?: string; announce?: boolean }) {
  return <div className="student-card student-loading" role={announce ? "status" : undefined} aria-hidden={announce ? undefined : true}>
    <span>{text}</span><span aria-hidden="true" /><span aria-hidden="true" />
  </div>;
}

export function Problem({ state, retry, href, back }: { state: Failure; retry?: () => void; href?: string; back?: string }) {
  const messages = {
    missing: ["This item is unavailable", "You can return to the collection to find other published material."],
    unavailable: ["Temporarily unavailable", "The request could not be completed. Try again in a moment."],
    invalid: ["Invalid request", "Check the page address or adjust the search and try again."],
  };
  const [title, details] = messages[state];
  return <section className="student-card student-problem" role="alert">
    <h2>{title}</h2><p>{details}</p>
    {state === "unavailable" && (retry ? <button type="button" onClick={retry}>Retry</button> : href && <a href={href}>Retry</a>)}
    {state === "missing" && back && <Link href={back} prefetch={false}>Back to collection</Link>}
  </section>;
}

export const resultCount = (total: number) => total.toLocaleString("en") + (total === 1 ? " result" : " results");

export function Pagination({ page, move }: { page: PageMetadata; move: (number: number) => void }) {
  if (!page.totalElements) return null;
  return <nav className="student-pages" aria-label="Pagination">
    <p>{resultCount(page.totalElements)} · Page {page.number + 1} of {Math.min(page.totalPages, MAX_PAGE + 1)}</p>
    <div className="student-controls">
      <button type="button" disabled={page.number === 0} onClick={() => move(page.number - 1)}>Previous page</button>
      <button type="button" disabled={page.number >= MAX_PAGE || page.number + 1 >= page.totalPages} onClick={() => move(page.number + 1)}>Next page</button>
    </div>
    {page.totalPages > MAX_PAGE + 1 && <small>The first 100 pages are available. Narrow the search where supported.</small>}
  </nav>;
}

function RecordList({ children }: { children: ReactNode }) {
  return <ul className="student-records">{children}</ul>;
}

function Record({ title, href, description, children, subheading }: { title: string; href: string; description?: string | null; children?: ReactNode; subheading?: boolean }) {
  const Title = subheading ? "h3" : "h2";
  return <li className="student-card student-record">
    <Title><Link href={href} prefetch={false}>{title}</Link></Title>
    {description && <p>{description}</p>}{children}
  </li>;
}

const empty = {
  courses: "No courses found", levels: "No levels found", lessons: "No lessons found",
  lesson: "No passages are available in this lesson", reading: "No passages found",
  exercises: "No exercises found", related: "No exercises are available for this passage",
};

export function Listing({ value, topic }: { value: CollectionData; topic?: (id: string) => void }) {
  if (!(value.kind === "lesson" ? value.data.passages.length : value.data.length)) {
    return <div className="student-card student-empty"><p>{empty[value.kind]}.</p></div>;
  }
  switch (value.kind) {
    case "courses": return <RecordList>{value.data.map(row => <Record key={row.id} title={row.title} description={row.description} href={uiPath({ kind: "levels", id: row.id })} />)}</RecordList>;
    case "levels": return <RecordList>{value.data.map(row => <Record key={row.id} title={row.name} description={row.description} href={uiPath({ kind: "lessons", id: row.id })}><small>Level code {row.code}</small></Record>)}</RecordList>;
    case "lessons": return <RecordList>{value.data.map(row => <Record key={row.id} title={row.title} description={row.description} href={uiPath({ kind: "lesson", id: row.id })} />)}</RecordList>;
    case "lesson": case "reading": {
      const rows = value.kind === "lesson" ? value.data.passages : value.data;
      return <RecordList>{rows.map(row => <Record key={row.id} title={row.title} description={row.summary} href={uiPath({ kind: "passage", id: row.id })}>
        {row.topic && (topic ? <button className="student-topic" type="button" onClick={() => topic(row.topic!.id)} aria-label={"Filter by topic " + row.topic.name}>{row.topic.name}</button> : <small>{row.topic.name}</small>)}
      </Record>)}</RecordList>;
    }
    case "exercises": case "related": return <RecordList>{value.data.map(row => <Record key={row.id} title={row.title} description={row.summary} href={uiPath({ kind: "exercise", id: row.id })} subheading={value.kind === "related"}><ExerciseFacts value={row} /></Record>)}</RecordList>;
  }
}

export function ExerciseFacts({ value }: { value: Exercise }) {
  return <dl className="student-facts">
    <div><dt>Available modes</dt><dd>{value.modes.map(mode => mode === "LEARNING" ? "Learning" : "Exam").join(", ")}</dd></div>
    {value.examDurationSeconds !== null && <div><dt>Exam duration</dt><dd>{value.examDurationSeconds.toLocaleString("en")} seconds</dd></div>}
  </dl>;
}

export function PassageText({ value }: { value: Passage }) {
  return <article className="student-passage" aria-labelledby="student-title">
    {value.paragraphs.map((paragraph, index) => <div key={index}>
      {paragraph.heading && <h2>{paragraph.heading}</h2>}<p>{paragraph.body}</p>
    </div>)}
  </article>;
}
