"use client";

import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { json, useStaffRequest, type Item } from "./client";
import { type Edition, type Exercise, type Page, type Passage } from "./contract";
import { Badge, Breadcrumbs, Card, Empty, Failure, Heading, Loading, Pagination, QueryBar, pageUrl, useLoad, useWork } from "./ui";
import PassageEditor from "./passage";
import ExerciseEditor, { ExerciseFoundation, type Foundation } from "./exercise";
import { Publication } from "./publication";

export default function Content({ kind, id, draftId, actor }: {
  kind: "reading" | "exercises"; id?: string; draftId?: string; actor: string;
}) {
  if (!id) return <Collection kind={kind} />;
  if (draftId) return kind === "reading" ? <ReadingDraft id={id} draftId={draftId} actor={actor} /> : <ExerciseDraft id={id} draftId={draftId} actor={actor} />;
  return <Frozen kind={kind} id={id} actor={actor} />;
}

function Collection({ kind }: { kind: "reading" | "exercises" }) {
  const router = useRouter();
  const reading = kind === "reading";
  const base = "/teacher/" + kind;
  const [adding, setAdding] = useState(false);
  const [index, setIndex] = useState(0);
  const [filter, setFilter] = useState({ q: "", status: "" });
  const list = useLoad<Page<Edition>>(pageUrl(base, index, filter));
  const [foundation, setFoundation] = useState<Foundation>({ passageId: "", passageVersionId: "", availableModes: ["LEARNING"], examDurationSeconds: null });
  const create = useWork();
  const request = useStaffRequest();

  return <>
    <Heading title={reading ? "Reading" : "Exercises"} description={reading ? "Manage passages, draft editions and lesson placement." : "Manage draft questions and their exact Passage references."}
      actions={<button className="staff-primary" type="button" onClick={() => setAdding(value => !value)}>{reading ? "New passage" : "New exercise"}</button>} />
    {adding && <Card><h2>{reading ? "Create passage" : "Create exercise"}</h2>
      <form className="staff-form" onSubmit={event => {
        event.preventDefault();
        const values = new FormData(event.currentTarget);
        void create.run(async () => {
          const data = { slug: String(values.get("slug")), title: String(values.get("title")) };
          const result = await request<Item<Edition>>(base, { method: "POST", body: json(reading ? data : { ...data, ...foundation }) });
          const { stableId, editionId } = result.data.data;
          router.push(base + "/" + stableId + "/drafts/" + editionId);
        });
      }}>
        <div className="staff-fields"><label>Slug<input required name="slug" pattern="[a-z0-9]+(?:-[a-z0-9]+)*" maxLength={80} /></label>
          <label>Title<input required name="title" maxLength={160} /></label></div>
        {!reading && <ExerciseFoundation value={foundation} change={setFoundation} />}
        <Failure error={create.error} />
        <div className="staff-actions"><button className="staff-primary" disabled={create.busy || (!reading && (!foundation.passageVersionId || !foundation.availableModes.length))}>{reading ? "Create passage" : "Create exercise"}</button>
          <button type="button" disabled={create.busy} onClick={() => setAdding(false)}>Cancel</button></div>
      </form>
    </Card>}
    <Card><QueryBar filters={["DRAFT", "FROZEN"]} onChange={next => { setFilter(next); setIndex(0); }} />
      {list.loading ? <Loading /> : list.value ? <>
        {list.value.data.length ? <ul className="staff-records">
          {list.value.data.map(item => <li key={item.stableId}>
            <div><Link href={base + "/" + item.stableId + (item.state === "DRAFT" ? "/drafts/" + item.editionId : "")}>{item.title}</Link><small>{item.slug}</small></div>
            <Badge value={item.state} />
          </li>)}
        </ul> : <Empty title={reading ? "No passages found" : "No exercises found"}>Change your filters or create a draft.</Empty>}
        <Pagination page={list.value.page} move={setIndex} />
      </> : <Failure error={list.error} reload={list.reload} />}
    </Card>
  </>;
}

function Frozen({ kind, id, actor }: { kind: "reading" | "exercises"; id: string; actor: string }) {
  const router = useRouter();
  const reading = kind === "reading";
  const base = "/teacher/" + kind + "/" + id;
  const clone = useWork();
  const request = useStaffRequest();
  const [selected, choose] = useState("");
  return <>
    <Breadcrumbs items={[{ label: reading ? "Reading" : "Exercises", href: "/teacher/" + kind }, { label: "Frozen editions" }]} />
    <Heading title={reading ? "Passage editions" : "Exercise editions"} description="Review the frozen editions and select an exact edition to clone." />
    <Publication actor={actor} base={base} kind={kind} root={id} select={choose} selected={selected} />
    {reading && selected && <FrozenPassage base={base} edition={selected} />}
    <Card><h2>Draft from frozen edition</h2><p>Cloning uses the selected exact edition.</p>
      <Failure error={clone.error} />
      <button className="staff-primary" disabled={!selected || clone.busy} onClick={() => void clone.run(async () => {
        const result = await request<Item<Edition>>(base + "/drafts", { method: "POST", body: json({ baseVersionId: selected }) });
        router.push(base + "/drafts/" + result.data.data.editionId);
      })}>Clone to draft</button>
    </Card>
  </>;
}

function FrozenPassage({ base, edition }: { base: string; edition: string }) {
  const details = useLoad<Item<Passage>>(base + "/editions/" + edition);
  return <Card>{details.loading ? <Loading /> : details.value ? <>
    <h2>{details.value.data.title}</h2><Badge value={details.value.data.state} />
    {details.value.data.summary && <p>{details.value.data.summary}</p>}
    {details.value.data.paragraphs.map(paragraph => <article key={paragraph.paragraphId}>
      {paragraph.heading && <h3>{paragraph.heading}</h3>}<p className="staff-text">{paragraph.content}</p>
    </article>)}
  </> : <Failure error={details.error} reload={details.reload} />}</Card>;
}

function ReadingDraft({ id, draftId, actor }: { id: string; draftId: string; actor: string }) {
  const base = "/teacher/reading/" + id;
  const endpoint = base + "/drafts/" + draftId;
  const draft = useLoad<Item<Passage>>(endpoint);
  return draft.loading ? <Loading /> : draft.value && draft.tag
    ? <PassageEditor key={draft.tag} initial={draft.value.data} initialTag={draft.tag} base={base} endpoint={endpoint} actor={actor} reload={draft.reload} />
    : <><Failure error={draft.error ?? new Error("Missing revision")} reload={draft.reload} />
      <Link href={base}>Open editions and publication history</Link>
      <Publication actor={actor} base={base} kind="reading" root={id} />
    </>;
}

function ExerciseDraft({ id, draftId, actor }: { id: string; draftId: string; actor: string }) {
  const base = "/teacher/exercises/" + id;
  const endpoint = base + "/drafts/" + draftId;
  const draft = useLoad<Item<Exercise>>(endpoint);
  return draft.loading ? <Loading /> : draft.value && draft.tag
    ? <ExerciseEditor key={draft.tag} initial={draft.value.data} initialTag={draft.tag} base={base} endpoint={endpoint} actor={actor} reload={draft.reload} />
    : <><Failure error={draft.error ?? new Error("Missing revision")} reload={draft.reload} />
      <Link href={base}>Open editions and publication history</Link>
      <Publication actor={actor} base={base} kind="exercises" root={id} />
    </>;
}
