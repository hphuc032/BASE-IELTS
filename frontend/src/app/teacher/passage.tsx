"use client";

import { useState } from "react";
import { ApiError, json, useStaffRequest, type Item } from "./client";
import { collectionUrl, passageBody, type CatalogRow, type Page, type Paragraph, type Passage } from "./contract";
import { Badge, Breadcrumbs, Card, Confirm, Empty, Failure, Heading, Loading, Pagination, pageUrl, useLoad, useWork } from "./ui";
import { Publication } from "./publication";
import { ReadingPreviewContent, type ReadingPreviewData } from "./preview-content";

const optional = (text: string) => text === "" ? null : text;
const blankFilter = { q: "", status: "" };

export default function PassageEditor({ initial, initialTag, base, endpoint, actor, reload }: {
  initial: Passage; initialTag: string; base: string; endpoint: string; actor: string; reload: () => void;
}) {
  const [draft, setDraft] = useState(initial);
  const [tag, setTag] = useState(initialTag);
  const [dirty, setDirty] = useState(false);
  const [closed, setClosed] = useState(false);
  const [saved, setSaved] = useState(false);
  const [confirmReload, setConfirmReload] = useState(false);
  const [preview, setPreview] = useState(false);
  const work = useWork();
  const request = useStaffRequest();
  function edit(patch: Partial<Passage>) {
    setDraft(previous => ({ ...previous, ...patch }));
    setDirty(true);
    setSaved(false);
  }
  function replace(index: number, paragraph: Paragraph) {
    edit({ paragraphs: draft.paragraphs.map((value, position) => position === index ? paragraph : value) });
  }
  function shift(index: number, offset: number) {
    const paragraphs = [...draft.paragraphs];
    [paragraphs[index], paragraphs[index + offset]] = [paragraphs[index + offset], paragraphs[index]];
    edit({ paragraphs });
  }
  if (work.error instanceof ApiError && work.error.status === 403 && work.error.code !== "CSRF_INVALID") {
    return <Failure error={work.error} reload={reload} />;
  }
  return <>
    <Breadcrumbs items={[{ label: "Reading", href: "/teacher/reading" }, { label: "Passage editions", href: base }, { label: "Draft" }]} />
    <Heading title={draft.title} description={closed ? "This edition is closed for editing." : "Reading draft editor"} actions={<Badge value={closed ? "CLOSED" : draft.state} />} />
    <p className="staff-version">Draft revision {tag.slice(1, -1)} · Exact edition <code>{draft.editionId}</code></p>
    {!closed && <Card><form className="staff-form" onSubmit={event => {
      event.preventDefault();
      void work.run(async () => {
        const body = json(passageBody(draft));
        if (new TextEncoder().encode(body).length > 768 * 1024) throw new ApiError(413, "PAYLOAD_TOO_LARGE");
        const result = await request<Item<Passage>>(endpoint, { method: "PUT", body, tag });
        if (!result.tag) throw new ApiError(503);
        setDraft(result.data.data); setTag(result.tag); setDirty(false); setSaved(true);
      });
    }}>
      <fieldset disabled={work.busy} className="staff-form">
        <legend>Passage details</legend>
        <label>Title<input value={draft.title} maxLength={160} required onChange={event => edit({ title: event.target.value })} /></label>
        <label>Summary<textarea value={draft.summary ?? ""} onChange={event => edit({ summary: optional(event.target.value) })} /></label>
        <label>Instructions<textarea value={draft.instructions ?? ""} onChange={event => edit({ instructions: optional(event.target.value) })} /></label>
        <div className="staff-fields">
          <label>Visibility<select value={draft.visibility} onChange={event => edit({ visibility: event.target.value })}><option value="PRIVATE">Private</option><option value="PUBLIC">Public</option></select></label>
          <label>Topic ID (optional)<input value={draft.topicId ?? ""} onChange={event => edit({ topicId: optional(event.target.value) })} /></label>
        </div>
        <div className="staff-actions"><h2>Paragraphs</h2><span>{draft.paragraphs.length} of 32</span></div>
        {draft.paragraphs.map((paragraph, index) => {
          const label = "Paragraph " + (index + 1);
          return <fieldset className="staff-nested" key={paragraph.paragraphId ?? "new-" + index}>
            <legend>{label}</legend>
            <label>{label} heading<input value={paragraph.heading ?? ""} onChange={event => replace(index, { ...paragraph, heading: optional(event.target.value) })} /></label>
            <label>{label} text<textarea className="staff-original-text" required value={paragraph.content} onChange={event => replace(index, { ...paragraph, content: event.target.value })} /></label>
            <div className="staff-actions">
              <button type="button" disabled={index === 0} aria-label={"Move " + label.toLowerCase() + " up"} onClick={() => shift(index, -1)}>Move up</button>
              <button type="button" disabled={index === draft.paragraphs.length - 1} aria-label={"Move " + label.toLowerCase() + " down"} onClick={() => shift(index, 1)}>Move down</button>
              <button type="button" className="staff-danger" aria-label={"Remove " + label.toLowerCase()} onClick={() => edit({ paragraphs: draft.paragraphs.filter((_, position) => position !== index) })}>Remove paragraph</button>
            </div>
            <h3>Translations</h3>
            {paragraph.translations.map((translation, position) => <div className="staff-nested" key={position}>
              <label>Translation {position + 1} language<input required value={translation.language} placeholder="vi" onChange={event => replace(index, { ...paragraph, translations: paragraph.translations.map((item, at) => at === position ? { ...item, language: event.target.value } : item) })} /></label>
              <label>Translation {position + 1} text<textarea required value={translation.text} onChange={event => replace(index, { ...paragraph, translations: paragraph.translations.map((item, at) => at === position ? { ...item, text: event.target.value } : item) })} /></label>
              <button type="button" onClick={() => replace(index, { ...paragraph, translations: paragraph.translations.filter((_, at) => at !== position) })}>Remove translation</button>
            </div>)}
            <button type="button" disabled={paragraph.translations.length >= 2} onClick={() => replace(index, { ...paragraph, translations: [...paragraph.translations, { language: "", text: "" }] })}>Add translation</button>
          </fieldset>;
        })}
        <div><button type="button" disabled={draft.paragraphs.length >= 32} onClick={() =>
          edit({ paragraphs: [...draft.paragraphs, { heading: null, content: "", translations: [] }] })}>Add paragraph</button></div>
      </fieldset>
      <Failure error={work.error} reload={() => dirty ? setConfirmReload(true) : reload()} />
      {saved && <p role="status" className="staff-success">Draft saved.</p>}
      <div className="staff-actions"><button className="staff-primary" disabled={work.busy || !dirty}>Save draft</button>
        <button type="button" onClick={() => setPreview(value => !value)}>{preview ? "Close preview" : "Open preview"}</button>
        {dirty && <span className="staff-muted">Unsaved changes</span>}</div>
    </form></Card>}
    {preview && !closed && <ReadingPreview key={tag} endpoint={endpoint} />}
    {!closed && <Placement base={base} />}
    <Publication actor={actor} base={base} endpoint={endpoint} kind="reading" root={draft.stableId} edition={draft.editionId} tag={tag} dirty={dirty} onCloseDraft={() => setClosed(true)} />
    {confirmReload && <Confirm title="Reload saved draft?" confirm="Discard local changes" cancel={() => setConfirmReload(false)} submit={reload}>Your unsaved edits will be discarded.</Confirm>}
  </>;
}

function ReadingPreview({ endpoint }: { endpoint: string }) {
  const result = useLoad<Item<ReadingPreviewData>>(endpoint + "/preview");
  return <Card><h2>Passage preview</h2><p className="staff-muted">This preview reflects the last saved revision.</p>
    {result.loading ? <Loading /> : result.value ? <ReadingPreviewContent value={result.value.data} />
      : <Failure error={result.error} reload={result.reload} />}
  </Card>;
}

type Placement = { lessonId: string | null; position: number | null; revision: number };

function Placement({ base }: { base: string }) {
  const [expanded, setExpanded] = useState(false);
  const [revision, setRevision] = useState<{ tag: string; value: Placement }>();
  const [lesson, setLesson] = useState("");
  const [position, setPosition] = useState("1");
  const work = useWork();
  const request = useStaffRequest();
  function submit(unassign: boolean) {
    void work.run(async () => {
      const saved = await request<Item<Placement>>(base + "/placement", {
        method: "PUT", body: json(unassign ? { lessonId: null } : { lessonId: lesson, position: Number(position) }),
        tag: revision?.tag ?? '"0"',
      });
      if (!saved.tag) throw new ApiError(503);
      setRevision({ tag: saved.tag, value: saved.data.data });
    });
  }
  return <Card><h2>Lesson placement</h2>
    <button type="button" onClick={() => setExpanded(value => !value)}>{expanded ? "Close placement" : "Manage placement"}</button>
    {expanded && <form className="staff-form" onSubmit={event => { event.preventDefault(); submit(false); }}>
      {revision ? <p role="status">{revision.value.lessonId ? "Placement saved at position " + revision.value.position + "." : "Passage unassigned."}</p> :
        <p className="staff-muted">Use this form for a first placement. The staff API does not return an existing placement revision after a reload.</p>}
      <CatalogPicker kind="courses" label="Placement course" descendants={(course) => <CatalogPicker key={course} kind="levels" parent={course} label="Placement level"
        descendants={(level) => <CatalogPicker key={level} kind="lessons" parent={level} label="Placement lesson" change={setLesson} />}
        change={() => setLesson("")} />} change={() => setLesson("")} />
      <label>Position<input type="number" min={1} max={2147483647} step={1} required value={position} onChange={event => setPosition(event.target.value)} /></label>
      <Failure error={work.error} />
      <div className="staff-actions"><button className="staff-primary" disabled={!lesson || work.busy}>{revision ? "Save placement" : "Assign first placement"}</button>
        {revision?.value.lessonId && <button type="button" disabled={work.busy} onClick={() => submit(true)}>Unassign passage</button>}</div>
    </form>}
  </Card>;
}

function CatalogPicker({ kind, parent, label, change, descendants }: {
  kind: "courses" | "levels" | "lessons"; parent?: string; label: string; change: (id: string) => void; descendants?: (id: string) => React.ReactNode;
}) {
  const [chosen, choose] = useState("");
  const [index, setIndex] = useState(0);
  const result = useLoad<Page<CatalogRow>>(pageUrl(collectionUrl(kind, parent), index, blankFilter, 50));
  return <div className="staff-form">{result.loading ? <Loading /> : result.value ? <>
    <label>{label}<select value={chosen} onChange={event => { choose(event.target.value); change(event.target.value); }}>
      <option value="">Choose…</option>{result.value.data.filter(row => row.status !== "ARCHIVED").map(row => <option key={row.id} value={row.id}>{row.title ?? row.name}</option>)}
    </select></label>
    <Pagination page={result.value.page} move={page => { setIndex(page); choose(""); change(""); }} />
    {chosen && descendants?.(chosen)}
    {!result.value.data.length && <Empty title="No eligible Catalog items" />}
  </> : <Failure error={result.error} reload={result.reload} />}</div>;
}
