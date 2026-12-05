"use client";

import { useId, useRef, useState } from "react";
import { ApiError, json, useStaffRequest, type Item } from "./client";
import { exerciseBody, textQuestion, type Edition, type Exercise, type Group, type Mode, type Page, type Paragraph, type Passage, type Question, type QuestionType } from "./contract";
import { Badge, Breadcrumbs, Card, Confirm, Failure, Heading, Loading, Pagination, pageUrl, useLoad, useWork } from "./ui";
import { Publication } from "./publication";
import { ExercisePreviewContent, type ExercisePreviewData } from "./preview-content";

export type Foundation = Pick<Exercise, "passageId" | "passageVersionId" | "availableModes" | "examDurationSeconds">;
const optional = (value: string) => value === "" ? null : value;
const questionTypes: Record<QuestionType, string> = {
  MULTIPLE_CHOICE_SINGLE: "Multiple choice (single answer)",
  TRUE_FALSE_NOT_GIVEN: "True / False / Not Given",
  YES_NO_NOT_GIVEN: "Yes / No / Not Given",
  SHORT_ANSWER: "Short answer",
  SENTENCE_COMPLETION: "Sentence completion",
};

export function ExerciseFoundation({ value, change }: { value: Foundation; change: (value: Foundation) => void }) {
  return <>
    <PassagePicker value={value} change={(passageId, passageVersionId) => change({ ...value, passageId, passageVersionId })} />
    <Modes value={value} change={(availableModes, examDurationSeconds) => change({ ...value, availableModes, examDurationSeconds })} />
  </>;
}

function PassagePicker({ value, change }: { value: Pick<Foundation, "passageId" | "passageVersionId">; change: (passage: string, edition: string) => void }) {
  const [index, setIndex] = useState(0);
  const [query, setQuery] = useState("");
  const inputId = useId();
  const search = useRef<HTMLInputElement>(null);
  const list = useLoad<Page<Edition>>(pageUrl("/teacher/reading", index, { q: query, status: "" }, 50));
  return <fieldset className="staff-nested"><legend>Exact Passage reference</legend>
    <div className="staff-actions"><label>Find passage<input type="search" maxLength={100} defaultValue={query} id={inputId} ref={search} /></label>
      <button type="button" onClick={() => {
        setQuery(search.current?.value.trim() ?? "");
        setIndex(0);
      }}>Find passages</button></div>
    {list.loading ? <Loading /> : list.value ? <>
      <label>Passage<select value={value.passageId} onChange={event => change(event.target.value, "")}>
        <option value="">Choose a passage</option>{list.value.data.map(item => <option key={item.stableId} value={item.stableId}>{item.title} ({item.slug})</option>)}
      </select></label>
      <Pagination page={list.value.page} move={setIndex} />
    </> : <Failure error={list.error} reload={list.reload} />}
    {value.passageId && <EditionPicker key={value.passageId} root={value.passageId} selected={value.passageVersionId}
      latest={list.value?.data.find(row => row.stableId === value.passageId)} change={edition => change(value.passageId, edition)} />}
    {value.passageId && value.passageVersionId && <PassageReference root={value.passageId} edition={value.passageVersionId} />}
  </fieldset>;
}

function EditionPicker({ root, selected, latest, change }: { root: string; selected: string; latest?: Edition; change: (edition: string) => void }) {
  const [index, setIndex] = useState(0);
  const result = useLoad<Page<{ editionId: string; frozenAt: string; isCurrent: boolean }>>("/teacher/reading/" + root + "/publications?page=" + index + "&size=50");
  const options = new Map<string, string>();
  if (latest) options.set(latest.editionId, latest.state === "DRAFT" ? "Draft edition" : "Latest frozen edition");
  if (latest?.currentVersionId && !options.has(latest.currentVersionId)) options.set(latest.currentVersionId, "Current frozen edition");
  result.value?.data.forEach(item => options.set(item.editionId, item.isCurrent ? "Current frozen edition" : "Frozen " + item.frozenAt));
  if (selected && !options.has(selected)) options.set(selected, "Pinned edition");
  return <>
    <label>Passage edition<select value={selected} onChange={event => change(event.target.value)}>
      <option value="">Choose an exact edition</option>
      {[...options].map(([id, label]) => <option key={id} value={id}>{label} · {id}</option>)}
    </select></label>
    {result.value && result.value.page.totalPages > 1 && <Pagination page={result.value.page} move={setIndex} />}
    {!latest && result.error !== undefined && <Failure error={result.error} reload={result.reload} />}
  </>;
}

function PassageReference({ root, edition }: { root: string; edition: string }) {
  const result = useLoad<Item<Passage>>("/teacher/reading/" + root + "/editions/" + edition);
  return result.loading ? <Loading /> : result.value
    ? <div role="status"><p>{result.value.data.title} · {result.value.data.paragraphs.length} paragraphs <Badge value={result.value.data.state} /></p>
      <p className="staff-version">Exact edition <code>{edition}</code> · Revision {result.tag?.slice(1, -1) ?? result.value.data.revision}</p>
      {result.value.data.state === "DRAFT" && <p>Bundle only while this Passage edition is a draft.</p>}</div>
    : <Failure error={result.error} reload={result.reload} />;
}

function Modes({ value, change }: { value: Pick<Foundation, "availableModes" | "examDurationSeconds">; change: (modes: Mode[], duration: number | null) => void }) {
  function toggle(mode: Mode, checked: boolean) {
    const next = checked ? [...value.availableModes, mode] : value.availableModes.filter(item => item !== mode);
    change(next, next.includes("EXAM") ? value.examDurationSeconds : null);
  }
  return <fieldset className="staff-nested"><legend>Available modes</legend>
    <div className="staff-actions">
      <label className="staff-inline"><input type="checkbox" checked={value.availableModes.includes("LEARNING")} onChange={event => toggle("LEARNING", event.target.checked)} />Learning</label>
      <label className="staff-inline"><input type="checkbox" checked={value.availableModes.includes("EXAM")} onChange={event => toggle("EXAM", event.target.checked)} />Exam</label>
    </div>
    {value.availableModes.includes("EXAM") && <label>Exam duration (seconds)<input type="number" required min={1} max={86400} step={1}
      value={value.examDurationSeconds ?? ""} onChange={event => change(value.availableModes, event.target.value ? Number(event.target.value) : null)} /></label>}
  </fieldset>;
}

const newQuestion = (type: QuestionType = "MULTIPLE_CHOICE_SINGLE"): Question => ({
  type, prompt: "", instructions: null, points: 1, options: type === "MULTIPLE_CHOICE_SINGLE" ? [{ key: "a", content: "" }, { key: "b", content: "" }] : [],
  maxWords: textQuestion(type) ? 1 : undefined, marking: null, explanation: null, evidence: [],
});

export default function ExerciseEditor({ initial, initialTag, base, endpoint, actor, reload }: {
  initial: Exercise; initialTag: string; base: string; endpoint: string; actor: string; reload: () => void;
}) {
  const [draft, setDraft] = useState(initial);
  const [tag, setTag] = useState(initialTag);
  const [dirty, setDirty] = useState(false);
  const [closed, setClosed] = useState(false);
  const [saved, setSaved] = useState(false);
  const [reloadConfirm, setReloadConfirm] = useState(false);
  const [repin, setRepin] = useState("");
  const [preview, setPreview] = useState(false);
  const passageBase = "/teacher/reading/" + draft.passageId;
  const latest = useLoad<Page<Edition>>("/teacher/reading?size=50");
  const passage = useLoad<Item<Passage>>(passageBase + "/editions/" + draft.passageVersionId);
  const work = useWork();
  const request = useStaffRequest();
  const count = draft.groups.reduce((sum, group) => sum + group.questions.length, 0);
  const points = draft.groups.reduce((sum, group) => sum + group.questions.reduce((total, question) => total + Math.round(question.points * 100), 0), 0);
  const paragraphs = passage.value?.data.paragraphs ?? [];

  function edit(patch: Partial<Exercise>) {
    setDraft(value => ({ ...value, ...patch }));
    setSaved(false); setDirty(true);
  }
  function groupAt(index: number, next: Group) {
    edit({ groups: draft.groups.map((value, at) => at === index ? next : value) });
  }
  if (work.error instanceof ApiError && work.error.status === 403 && work.error.code !== "CSRF_INVALID") {
    return <Failure error={work.error} reload={reload} />;
  }
  return <>
    <Breadcrumbs items={[{ label: "Exercises", href: "/teacher/exercises" }, { label: "Exercise editions", href: base }, { label: "Draft" }]} />
    <Heading title={draft.title} description={closed ? "This edition is closed for editing." : "Exercise draft editor"} actions={<Badge value={closed ? "CLOSED" : draft.state} />} />
    <p className="staff-version">Draft revision {tag.slice(1, -1)} · Exact edition <code>{draft.editionId}</code></p>
    {!closed && <Card><form className="staff-form" onSubmit={event => {
      event.preventDefault();
      void work.run(async () => {
        if (!draft.availableModes.length) throw new ApiError(422, "INVALID_AVAILABLE_MODES");
        if (points > 10000) throw new ApiError(422, "INVALID_INPUT", "The Exercise may have no more than 100 total points.");
        if (!passage.value || draft.groups.some(group => group.questions.some(question => question.evidence.some(entry => !paragraphs.some(paragraph => paragraph.paragraphId === entry.paragraphId))))) {
          throw new ApiError(422, "INVALID_EVIDENCE");
        }
        if (draft.groups.some(group => group.questions.some(question => question.type === "SENTENCE_COMPLETION" && [...question.prompt.matchAll(/_{3,}/g)].length !== 1))) {
          throw new ApiError(422, "INVALID_INPUT", "Sentence completion needs one blank of three or more underscores.");
        }
        const body = json(exerciseBody(draft));
        if (new TextEncoder().encode(body).length > 768 * 1024) throw new ApiError(413, "PAYLOAD_TOO_LARGE");
        const result = await request<Item<Exercise>>(endpoint, { method: "PUT", tag, body });
        if (!result.tag) throw new ApiError(503);
        setDraft(result.data.data); setTag(result.tag); setDirty(false); setSaved(true);
      });
    }}>
      <fieldset className="staff-form" disabled={work.busy}>
        <legend>Exercise details</legend>
        <label>Title<input required maxLength={160} value={draft.title} onChange={event => edit({ title: event.target.value })} /></label>
        <label>Summary<textarea value={draft.summary ?? ""} onChange={event => edit({ summary: optional(event.target.value) })} /></label>
        <label>Visibility<select value={draft.visibility} onChange={event => edit({ visibility: event.target.value })}><option value="PRIVATE">Private</option><option value="PUBLIC">Public</option></select></label>
        <Modes value={draft} change={(availableModes, examDurationSeconds) => edit({ availableModes, examDurationSeconds })} />
        <fieldset className="staff-nested staff-reference"><legend>Exact Passage reference</legend>
          {passage.loading ? <Loading /> : passage.value ? <div><p>{passage.value.data.title} · {paragraphs.length} paragraphs <Badge value={passage.value.data.state} /></p><p className="staff-version">Passage revision {passage.tag?.slice(1, -1) ?? passage.value.data.revision}</p>
            {passage.value.data.state === "DRAFT" && <p>Bundle only while this Passage edition is a draft. <button type="button" onClick={passage.reload}>Refresh reference</button></p>}</div> :
            <Failure error={passage.error} reload={passage.reload} />}
          <EditionPicker root={draft.passageId} latest={latest.value?.data.find(row => row.stableId === draft.passageId)} selected={draft.passageVersionId}
            change={edition => { if (edition && edition !== draft.passageVersionId) setRepin(edition); }} />
        </fieldset>
        <div className="staff-actions"><h2>Question groups</h2><span>{draft.groups.length}/20 groups · {count}/100 questions · {points / 100} points</span></div>
        {draft.groups.map((group, index) => <fieldset className="staff-nested" key={index}>
          <legend>Group {index + 1}</legend>
          <label>Group {index + 1} instructions<textarea value={group.instructions ?? ""} onChange={event => groupAt(index, { ...group, instructions: optional(event.target.value) })} /></label>
          {group.questions.map((question, at) => <QuestionFields key={at} value={question} paragraphs={paragraphs} index={at}
            change={next => groupAt(index, { ...group, questions: group.questions.map((item, position) => position === at ? next : item) })}
            remove={() => groupAt(index, { ...group, questions: group.questions.filter((_, position) => position !== at) })} />)}
          <div className="staff-actions">
            <button type="button" disabled={count >= 100} onClick={() => groupAt(index, { ...group, questions: [...group.questions, newQuestion()] })}>Add question</button>
            <button type="button" className="staff-danger" onClick={() => edit({ groups: draft.groups.filter((_, at) => at !== index) })}>Remove group</button>
          </div>
        </fieldset>)}
        <div><button type="button" disabled={draft.groups.length >= 20} onClick={() => edit({ groups: [...draft.groups, { instructions: null, questions: [] }] })}>Add group</button></div>
      </fieldset>
      <Failure error={work.error} reload={() => dirty ? setReloadConfirm(true) : reload()} />
      {saved && <p role="status" className="staff-success">Draft saved.</p>}
      <div className="staff-actions"><button className="staff-primary" disabled={!dirty || work.busy || !passage.value}>Save draft</button>
        <button type="button" onClick={() => setPreview(value => !value)}>{preview ? "Close preview" : "Open preview"}</button>
        {dirty && <span className="staff-muted">Unsaved changes</span>}</div>
    </form></Card>}
    {preview && !closed && <ExercisePreview key={tag} endpoint={endpoint} />}
    <Publication actor={actor} base={base} endpoint={endpoint} kind="exercises" root={draft.stableId} edition={draft.editionId} tag={tag} dirty={dirty} blocked={passage.value?.data.state === "DRAFT"} onCloseDraft={() => setClosed(true)} />
    {repin && <Confirm title="Change the exact Passage edition?" confirm="Change edition" cancel={() => setRepin("")}
      submit={() => { edit({ passageVersionId: repin, groups: draft.groups.map(group => ({ ...group, questions: group.questions.map(question => ({ ...question, evidence: [] })) })) }); setRepin(""); }}>
      Select Evidence again from the new edition. Existing Evidence will be cleared from this unsaved draft.
    </Confirm>}
    {reloadConfirm && <Confirm title="Reload saved draft?" confirm="Discard local changes" cancel={() => setReloadConfirm(false)} submit={reload}>Your unsaved edits will be discarded.</Confirm>}
  </>;
}

function QuestionFields({ value, index, paragraphs, change, remove }: {
  value: Question; index: number; paragraphs: Paragraph[]; change: (value: Question) => void; remove: () => void;
}) {
  const patch = (fields: Partial<Question>) => change({ ...value, ...fields });
  const label = "Question " + (index + 1);
  const text = textQuestion(value.type);
  const multiple = value.type === "MULTIPLE_CHOICE_SINGLE";
  const classification = value.type === "TRUE_FALSE_NOT_GIVEN" ? ["TRUE", "FALSE", "NOT_GIVEN"] : ["YES", "NO", "NOT_GIVEN"];
  const selected = value.marking && "value" in value.marking ? value.marking.value : "";
  const correct = value.marking && "correctOptionKey" in value.marking ? value.marking.correctOptionKey : "";
  const variants = value.marking && "acceptedAnswers" in value.marking ? value.marking : null;
  return <fieldset className="staff-nested">
    <legend>{label}</legend>
    <label>{label} type<select value={value.type} onChange={event => {
      const next = newQuestion(event.target.value as QuestionType);
      patch({ type: next.type, options: next.options, maxWords: next.maxWords, marking: null });
    }}>{Object.entries(questionTypes).map(([type, name]) => <option key={type} value={type}>{name}</option>)}</select></label>
    <label>{label} prompt<textarea required value={value.prompt} onChange={event => patch({ prompt: event.target.value })} /></label>
    {value.type === "SENTENCE_COMPLETION" && <p className="staff-muted">Enter exactly one blank using at least three underscores.</p>}
    <label>{label} instructions<textarea value={value.instructions ?? ""} onChange={event => patch({ instructions: optional(event.target.value) })} /></label>
    <label>{label} points<input type="number" min={0.01} max={100} step={0.01} required value={value.points || ""} onChange={event => patch({ points: Number(event.target.value) })} /></label>
    {multiple && <>
      {value.options.map((option, at) => <div className="staff-fields" key={option.key}>
        <label>Option {at + 1}<input required value={option.content} onChange={event => patch({ options: value.options.map((item, position) => position === at ? { ...item, content: event.target.value } : item) })} /></label>
        <button type="button" disabled={value.options.length <= 2} onClick={() => patch({ options: value.options.filter(item => item !== option), ...(correct === option.key && { marking: null }) })}>Remove option</button>
      </div>)}
      <button type="button" disabled={value.options.length >= 6} onClick={() => {
        const key = ["a", "b", "c", "d", "e", "f"].find(candidate => value.options.every(option => option.key !== candidate));
        if (key) patch({ options: [...value.options, { key, content: "" }] });
      }}>Add option</button>
      <label>Correct option<select value={correct} onChange={event => patch({ marking: event.target.value ? { correctOptionKey: event.target.value } : null })}><option value="">Choose later</option>
        {value.options.map((option, at) => <option key={option.key} value={option.key}>Option {at + 1}{option.content && " · " + option.content}</option>)}</select></label>
    </>}
    {!multiple && !text && <label>Correct classification<select value={selected} onChange={event => patch({ marking: event.target.value ? { value: event.target.value } : null })}>
      <option value="">Choose later</option>{classification.map(answer => <option key={answer} value={answer}>{answer.replace("_", " ")}</option>)}
    </select></label>}
    {text && <>
      <label>Maximum words<input type="number" min={1} max={50} step={1} required value={value.maxWords || ""} onChange={event => patch({ maxWords: Number(event.target.value) })} /></label>
      <label>Accepted answers (one per line)<textarea value={variants?.acceptedAnswers.join("\n") ?? ""} onChange={event => {
        const entered = event.target.value;
        patch({ marking: entered ? { acceptedAnswers: entered.split("\n"), caseSensitive: variants?.caseSensitive ?? false } : null });
      }} /></label>
      {variants && <label className="staff-inline"><input type="checkbox" checked={variants.caseSensitive} onChange={event => patch({ marking: { ...variants, caseSensitive: event.target.checked } })} />Case sensitive</label>}
    </>}
    <label>Private explanation<textarea value={value.explanation ?? ""} onChange={event => patch({ explanation: optional(event.target.value) })} /></label>
    <h3>Evidence</h3>
    {value.evidence.map((entry, at) => {
      const update = (next: typeof entry) => patch({ evidence: value.evidence.map((item, position) => position === at ? next : item) });
      return <div className="staff-nested" key={at}>
        <label>Evidence {at + 1} paragraph<select required value={entry.paragraphId} onChange={event => update({ ...entry, paragraphId: event.target.value })}>
          <option value="">Choose a paragraph</option>{paragraphs.map((paragraph, i) => paragraph.paragraphId &&
            <option key={paragraph.paragraphId} value={paragraph.paragraphId}>Paragraph {i + 1} · {paragraph.heading ?? paragraph.content.slice(0, 70)}</option>)}</select></label>
        <label>Evidence {at + 1} locator (optional)<input value={entry.locator ?? ""} onChange={event => update({ ...entry, locator: optional(event.target.value) })} /></label>
        <button type="button" onClick={() => patch({ evidence: value.evidence.filter((_, position) => position !== at) })}>Remove Evidence</button>
      </div>;
    })}
    <div className="staff-actions"><button type="button" disabled={!paragraphs.length} onClick={() => patch({ evidence: [...value.evidence, { paragraphId: "", locator: null }] })}>Add Evidence</button>
      <button type="button" className="staff-danger" onClick={remove}>Remove question</button></div>
  </fieldset>;
}

function ExercisePreview({ endpoint }: { endpoint: string }) {
  const result = useLoad<Item<ExercisePreviewData>>(endpoint + "/preview");
  return <Card><h2>Exercise preview</h2><p className="staff-muted">This preview reflects the last saved revision.</p>
    {result.loading ? <Loading /> : result.value ? <ExercisePreviewContent value={result.value.data} />
      : <Failure error={result.error} reload={result.reload} />}
  </Card>;
}
