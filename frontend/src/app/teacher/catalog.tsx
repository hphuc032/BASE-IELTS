"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import { ApiError, json, useStaffRequest, type Item } from "./client";
import { collectionUrl, type CatalogKind, type CatalogRow, type CatalogStatus, type Page } from "./contract";
import { Badge, Breadcrumbs, Card, Confirm, Empty, Failure, Heading, Loading, Pagination, QueryBar, pageUrl, useLoad, useWork } from "./ui";

const names = { courses: "course", levels: "level", lessons: "lesson" } as const;
const capitals = { courses: "Courses", levels: "Levels", lessons: "Lessons" } as const;
const statuses = ["ACTIVE", "INACTIVE", "ARCHIVED"];
const label = (row: CatalogRow) => row.title ?? row.name ?? "Untitled";

export default function Catalog({ kind, id }: { kind: CatalogKind; id?: string }) {
  return id ? <Detail kind={kind} id={id} /> : <>
    <Breadcrumbs items={[{ label: "Workspace", href: "/teacher" }, { label: "Courses" }]} />
    <Heading eyebrow="Catalog" title="Courses" description="Organize your curriculum into courses, levels and lessons." />
    <CatalogList kind="courses" />
  </>;
}

function CatalogList({ kind, parentId }: { kind: CatalogKind; parentId?: string }) {
  const [index, setIndex] = useState(0);
  const [filter, setFilter] = useState({ q: "", status: "" });
  const [show, setShow] = useState(false);
  const router = useRouter();
  const path = collectionUrl(kind, parentId);
  const list = useLoad<Page<CatalogRow>>(pageUrl(path, index, filter));
  return <Card>
    <div className="staff-section-head"><h2>{capitals[kind]}</h2>
      <button className="staff-primary" type="button" aria-expanded={show} onClick={() => setShow(!show)}>{show ? "Close form" : "New " + names[kind]}</button>
    </div>
    {show && <CatalogForm kind={kind} path={path} done={row => router.push("/teacher/" + kind + "/" + row.id)} />}
    <QueryBar filters={statuses} onChange={value => { setFilter(value); setIndex(0); }} />
    {list.loading && <Loading />}
    <Failure error={list.error} reload={list.reload} />
    {list.value && (list.value.data.length ? <>
      <div className="staff-table"><table><thead><tr><th scope="col">Name</th><th scope="col">Status</th><th scope="col">Order</th></tr></thead><tbody>
        {list.value.data.map(row => <tr key={row.id}>
          <td data-label="Name"><Link href={"/teacher/" + kind + "/" + row.id}>{label(row)}</Link><small>{row.slug ?? row.code}</small></td>
          <td data-label="Status"><Badge value={row.status} /></td>
          <td data-label="Order">{row.displayOrder}</td>
        </tr>)}
      </tbody></table></div>
      <Pagination page={list.value.page} move={setIndex} />
    </> : <><Empty title={"No " + kind + " found"}>Try a different filter or create a {names[kind]}.</Empty><Pagination page={list.value.page} move={setIndex} /></>)}
  </Card>;
}

function Detail({ kind, id }: { kind: CatalogKind; id: string }) {
  const path = "/teacher/" + kind + "/" + id;
  const detail = useLoad<Item<CatalogRow>>(path);
  const [message, setMessage] = useState("");
  if (detail.loading) return <Loading />;
  if (!detail.value) return <Failure error={detail.error} reload={detail.reload} />;
  const row = detail.value.data;
  const saved = (description: string) => { setMessage(description); detail.reload(); };
  return <>
    <CatalogCrumbs kind={kind} row={row} />
    <Heading eyebrow="Catalog" title={label(row)} description={row.description} actions={<Badge value={row.status} />} />
    {message && <p role="status" className="staff-success">{message}</p>}
    <Card>
      <div className="staff-section-head"><h2>{kind === "courses" ? "Course" : kind === "levels" ? "Level" : "Lesson"} details</h2><small>Revision {detail.tag?.slice(1, -1) ?? row.revision}</small></div>
      {row.status !== "ARCHIVED" ? <>
        <CatalogForm key={detail.tag} kind={kind} path={path} row={row} tag={detail.tag} done={() => saved("Changes saved.")} reload={detail.reload} />
        <CatalogStatusAction row={row} path={path} tag={detail.tag} saved={saved} reload={detail.reload} />
      </> : <p>This record is archived.</p>}
    </Card>
    {kind !== "lessons" && <CatalogList kind={kind === "courses" ? "levels" : "lessons"} parentId={id} />}
    {kind === "lessons" && <Card><h2>Reading placement</h2><p>Open a Passage draft to assign it to this lesson. The Passage editor uses the Catalog hierarchy and the existing placement guard.</p>
      <Link href="/teacher/reading">Open Reading</Link></Card>}
  </>;
}

function CatalogCrumbs({ kind, row }: { kind: CatalogKind; row: CatalogRow }) {
  const base = [{ label: "Workspace", href: "/teacher" }, { label: "Courses", href: "/teacher/courses" }];
  if (kind === "courses" || !row.parentId) return <Breadcrumbs items={[...base, { label: label(row) }]} />;
  return <ParentCrumbs kind={kind} row={row} parentId={row.parentId} base={base} />;
}

function ParentCrumbs({ kind, row, parentId, base }: { kind: "levels" | "lessons"; row: CatalogRow; parentId: string; base: { label: string; href: string }[] }) {
  const parentKind = kind === "levels" ? "courses" : "levels";
  const parentHref = "/teacher/" + parentKind + "/" + parentId;
  const parent = useLoad<Item<CatalogRow>>(parentHref);
  const resolved = parent.value?.data;
  const entries = [...base, { label: resolved ? label(resolved) : parentKind === "courses" ? "Course" : "Level", href: parentHref }, { label: label(row) }];
  if (parentKind === "levels" && resolved?.parentId) return <CourseCrumb courseId={resolved.parentId} entries={entries} />;
  return <Breadcrumbs items={entries} />;
}

function CourseCrumb({ courseId, entries }: { courseId: string; entries: { label: string; href?: string }[] }) {
  const href = "/teacher/courses/" + courseId;
  const course = useLoad<Item<CatalogRow>>(href);
  return <Breadcrumbs items={[...entries.slice(0, 2), { label: course.value ? label(course.value.data) : "Course", href }, ...entries.slice(2)]} />;
}

function CatalogForm({ kind, path, row, tag, done, reload }: {
  kind: CatalogKind; path: string; row?: CatalogRow; tag?: string | null; done: (row: CatalogRow) => void; reload?: () => void;
}) {
  const job = useWork();
  const request = useStaffRequest();
  const key = kind === "levels" ? "code" : "slug";
  const title = kind === "levels" ? "name" : "title";
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    void job.run(async () => {
      if (row && !tag) throw new ApiError(428, "PRECONDITION_REQUIRED");
      const result = await request<Item<CatalogRow>>(path, { method: row ? "PATCH" : "POST", tag: tag ?? undefined,
        body: json({ [key]: values.get(key), [title]: values.get(title),
          description: values.get("description") || null, displayOrder: Number(values.get("displayOrder")) }) });
      done(result.data.data);
    });
  }
  return <form className="staff-form" onSubmit={submit}>
    <div className="staff-fields">
      <label>{kind === "levels" ? "Name" : "Title"}<input name={title} defaultValue={row?.[title]} required maxLength={160} /></label>
      <label>{kind === "levels" ? "Code" : "Slug"}<input name={key} defaultValue={row?.[key]} required maxLength={kind === "levels" ? 32 : 80} pattern="[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)*" /></label>
      <label>Display order<input name="displayOrder" type="number" defaultValue={row?.displayOrder ?? 1} min={1} max={2147483647} required /></label>
    </div>
    <label>Description<textarea name="description" defaultValue={row?.description} rows={3} maxLength={2000} /></label>
    <Failure error={job.error} reload={job.error instanceof ApiError && job.error.status === 412 ? reload : undefined} />
    <button className="staff-primary" disabled={job.busy}>{job.busy ? "Saving…" : row ? "Save changes" : "Create " + names[kind]}</button>
  </form>;
}

function CatalogStatusAction({ row, path, tag, saved, reload }: {
  row: CatalogRow; path: string; tag?: string | null; saved: (message: string) => void; reload: () => void;
}) {
  const job = useWork();
  const request = useStaffRequest();
  const [next, setNext] = useState<CatalogStatus>();
  return <div className="staff-secondary">
    <div className="staff-actions">
      <button type="button" onClick={() => setNext(row.status === "ACTIVE" ? "INACTIVE" : "ACTIVE")}>{row.status === "ACTIVE" ? "Deactivate" : "Activate"}</button>
      <button type="button" onClick={() => setNext("ARCHIVED")}>Archive</button>
    </div>
    <Failure error={job.error} reload={job.error instanceof ApiError && job.error.status === 412 ? reload : undefined} />
    {next && <Confirm title="Confirm status change" confirm={next === "ARCHIVED" ? "Confirm archive" : "Confirm status"} busy={job.busy}
      cancel={() => setNext(undefined)} submit={() => {
        const status = next;
        setNext(undefined);
        void job.run(async () => {
          if (!tag) throw new ApiError(428, "PRECONDITION_REQUIRED");
          await request(path + "/status", { method: "POST", tag, body: json({ status }) });
          saved("Status updated.");
        });
      }}><p>{label(row)} will be marked {next.toLowerCase()}.</p></Confirm>}
  </div>;
}
