"use client";

import { useState } from "react";
import { ApiError, isProvenPrecommitRejection, json, useStaffRequest, type Item } from "./client";
import { confirmsReceipt, isId, type Edition, type Exercise, type Page, type PublicationIntent, type Published, type Receipt } from "./contract";
import { Card, Confirm, Empty, Failure, Loading, Pagination, pageUrl, useLoad, useWork } from "./ui";
import { receiptReferencePrefix } from "./receipt-references";

type HistoryItem = { editionId: string; frozenAt: string; isCurrent: boolean };
type HistoryLoad = ReturnType<typeof useLoad<Page<HistoryItem>>>;
type HistorySelection = { selected?: string; select?: (edition: string) => void };
type Member = { stableId: string; editionId: string; expectedRevision: number; title: string };
const blank = { q: "", status: "" };


function HistoryPanel({ base, first, ...selection }: { base: string; first: HistoryLoad } & HistorySelection) {
  const [index, setIndex] = useState(0);
  return index === 0 ? <HistoryRows history={first} move={setIndex} {...selection} />
    : <HistoryPage base={base} index={index} move={setIndex} {...selection} />;
}

function HistoryPage({ base, index, ...props }: { base: string; index: number; move: (index: number) => void } & HistorySelection) {
  const history = useLoad<Page<HistoryItem>>(pageUrl(base + "/publications", index, blank));
  return <HistoryRows history={history} {...props} />;
}

function HistoryRows({ history, move, selected, select }: { history: HistoryLoad; move: (index: number) => void } & HistorySelection) {
  return <Card><h2>{select ? "Select a frozen edition" : "Publication history"}</h2>
    {history.loading ? <Loading /> : history.value ? <>
      {history.value.data.length > 0 ? <ul className="staff-records">{history.value.data.map(item => <li key={item.editionId}>
        <div><strong>{item.isCurrent ? "Current edition" : "Frozen edition"}</strong>
          <small><time dateTime={item.frozenAt}>{item.frozenAt}</time></small><small>{item.editionId}</small></div>
        {select && <button type="button" aria-pressed={item.editionId === selected} onClick={() => select(item.editionId)}>Select edition</button>}
      </li>)}</ul> : <Empty title="No frozen editions" />}
      <Pagination page={history.value.page} move={move} />
    </> : <Failure error={history.error} reload={history.reload} />}
  </Card>;
}

export function Publication({ actor, base, kind, root, edition, endpoint, tag, dirty, blocked, onCloseDraft, selected, select }: {
  actor: string; base: string; kind: string; root: string; edition?: string; endpoint?: string; tag?: string; dirty?: boolean; blocked?: boolean; onCloseDraft?: () => void;
} & HistorySelection) {
  const key = receiptReferencePrefix + actor + ":" + kind + ":" + root;
  const [restored] = useState(() => {
    try {
      const prior = sessionStorage.getItem(key);
      return prior && isId(prior) ? prior : "";
    } catch {
      return "";
    }
  });
  const [dialog, setDialog] = useState<"publish" | "withdraw" | "archive">();
  const [operation, setOperation] = useState(restored);
  const [pendingId, setPendingId] = useState(restored);
  const [closedDraft, setClosedDraft] = useState(false);
  const [intent, setIntent] = useState<PublicationIntent>();
  const [published, setPublished] = useState<Published>();
  const [state, setState] = useState<"UNKNOWN" | "WITHDRAWN" | "ARCHIVED" | "FAILED" | undefined>(restored ? "UNKNOWN" : undefined);
  const [revision, setRevision] = useState(0);
  const [bundle, setBundle] = useState<Member[]>([]);
  const [adding, setAdding] = useState(false);
  const history = useLoad<Page<HistoryItem>>(pageUrl(base + "/publications", 0, blank));
  const current = history.value?.data.find(item => item.isCurrent)?.editionId;
  const work = useWork();
  const request = useStaffRequest();

  function remember(id: string) {
    try {
      sessionStorage.setItem(key, id);
    } catch {
      // Keep the reference available on this screen.
    }
    setOperation(id);
    setPendingId(id);
  }

  function confirm(result: Published) {
    setPublished(result);
    setPendingId("");
    if (result.editionId === edition) { setClosedDraft(true); onCloseDraft?.(); }
    setIntent(undefined);
    setState(undefined);
    setRevision(value => value + 1);
    history.reload();
  }

  function clearReference() {
    try { sessionStorage.removeItem(key); } catch {
      // The tab may forbid storage access.
    }
    setPendingId("");
    setOperation("");
  }

  async function submit(captured: PublicationIntent, retry = false) {
    if (!endpoint) return;
    try {
      const result = await request<Item<Published>>(endpoint + "/publish", {
        method: "POST", tag: captured.tag, operationId: captured.id, body: captured.body,
      });
      const value = result.data.data;
      if (!value || value.operationId !== captured.id || value.stableId !== root || value.editionId !== edition) {
        throw new ApiError(503);
      }
      confirm(value);
    } catch (failure) {
      if (!retry && isProvenPrecommitRejection(failure)) {
        clearReference();
        setIntent(undefined);
        setState("FAILED");
      } else {
        setState("UNKNOWN");
      }
      throw failure;
    }
  }

  function lookup() {
    const target = operation.toLowerCase();
    if (!isId(target) || (pendingId && target !== pendingId)) return;
    setState("UNKNOWN");
    void work.run(async () => {
      const result = await request<Item<Receipt>>(base + "/publications?operationId=" + target);
      if (!confirmsReceipt(result.data.data, target, root)) throw new ApiError(503);
      confirm(result.data.data.result);
    });
  }

  function action() {
    if (dialog === "publish" && endpoint && tag && !dirty && !blocked) {
      const members = bundle.map(({ stableId, editionId, expectedRevision }) => ({ stableId, editionId, expectedRevision }));
      const captured = { id: crypto.randomUUID(), tag, body: json(members.length ? { bundle: members } : {}) };
      setDialog(undefined);
      void work.run(async () => {
        setPublished(undefined);
        remember(captured.id);
        setIntent(captured);
        setState(undefined);
        await submit(captured);
      });
    } else if ((dialog === "withdraw" || dialog === "archive") && history.value) {
      const command = dialog;
      setDialog(undefined);
      void work.run(async () => {
        await request<void>(base + "/" + command, { method: "POST", body: json({ expectedCurrentVersionId: current ?? null }) });
        setState(command === "withdraw" ? "WITHDRAWN" : "ARCHIVED");
        if (command === "archive") onCloseDraft?.();
        setRevision(value => value + 1);
        history.reload();
      });
    }
  }

  return <>
    <Card className="staff-publication"><h2>Publication</h2>
      {endpoint && !closedDraft && state !== "ARCHIVED" && <>
        {kind === "reading" && edition && !intent && state !== "UNKNOWN" && <div className="staff-form">
          <div className="staff-actions"><button type="button" onClick={() => setAdding(value => !value)}>{adding ? "Close bundle picker" : "Bundle Exercise drafts"}</button>
            {bundle.length > 0 && <span>{bundle.length} selected</span>}</div>
          {adding && <BundlePicker edition={edition} entries={bundle} change={setBundle} />}
        </div>}
        <div className="staff-actions"><button className="staff-primary" type="button" disabled={!tag || dirty || blocked || work.busy || state === "UNKNOWN"} onClick={() => setDialog("publish")}>Publish draft</button>
          {dirty && <span className="staff-muted">Save changes before publishing.</span>}
          {blocked && <span className="staff-muted">The pinned Passage draft must freeze first or publish this Exercise in its bundle.</span>}</div>
      </>}
      <div className="staff-actions">
        {current && state !== "ARCHIVED" && <button type="button" disabled={work.busy || state === "UNKNOWN"} onClick={() => setDialog("withdraw")}>Withdraw</button>}
        {history.value && state !== "ARCHIVED" && <button className="staff-danger" type="button" disabled={work.busy || state === "UNKNOWN"} onClick={() => setDialog("archive")}>Archive</button>}
      </div>
      {published && <p role="status">Publication committed. Receipt {published.operationId}.</p>}
      {state === "WITHDRAWN" && <p role="status">Publication withdrawn.</p>}
      {state === "ARCHIVED" && <p role="status">Item archived.</p>}
      {work.busy && <p role="status">Publication request pending.</p>}
      {state === "FAILED" && <p role="status">Publication failed. Review the response before retrying.</p>}
      {state === "UNKNOWN" && <p role="status">Publication outcome unknown. Check the receipt before starting another operation.{!intent && " Only receipt lookup is available because the original request is no longer in this page."}</p>}
      <Failure error={work.error} />
      <form className="staff-form staff-receipt" onSubmit={event => { event.preventDefault(); lookup(); }}>
        <label>Publication operation ID<input value={operation} readOnly={Boolean(pendingId)} onChange={event => setOperation(event.target.value)} /></label>
        <div className="staff-actions"><button disabled={!isId(operation) || work.busy}>Check receipt</button>
          {intent && state === "UNKNOWN" && <button type="button" disabled={work.busy} onClick={() => void work.run(() => submit(intent, true))}>Retry same publication</button>}
          {published && !pendingId && !work.busy && <button type="button" onClick={() => { clearReference(); setPublished(undefined); }}>Clear receipt reference</button>}
          {!published && !pendingId && state === "UNKNOWN" && <button type="button" disabled={work.busy} onClick={() => { setOperation(""); setState(undefined); }}>Clear receipt search</button>}
        </div>
      </form>
    </Card>
    <HistoryPanel key={revision} base={base} first={history} selected={selected} select={select} />
    {dialog && <Confirm title={dialog === "publish" ? "Publish this draft?" : dialog === "archive" ? "Archive this item?" : "Withdraw the current edition?"}
      confirm={dialog === "publish" ? "Confirm publish" : dialog === "archive" ? "Confirm archive" : "Confirm withdraw"}
      cancel={() => setDialog(undefined)} submit={action} busy={work.busy}>
      {dialog === "publish" ? <div><p>Draft revision {tag?.slice(1, -1)} will become the current frozen edition.</p>
        {current && <p>The existing current edition stays in history.</p>}
        {bundle.length > 0 && <ul>{bundle.map(member => <li key={member.stableId}>{member.title} · revision {member.expectedRevision}<br /><small>{member.editionId}</small></li>)}</ul>}</div> :
        <p>Frozen editions stay in publication history.</p>}
    </Confirm>}
  </>;
}

function BundlePicker({ edition, entries, change }: { edition: string; entries: Member[]; change: (value: Member[]) => void }) {
  const [index, setIndex] = useState(0);
  const list = useLoad<Page<Edition>>(pageUrl("/teacher/exercises", index, { ...blank, status: "DRAFT" }, 50));
  const work = useWork();
  const request = useStaffRequest();
  return <div className="staff-form">
    {entries.length > 0 && <ul className="staff-records">{entries.map(member => <li key={member.stableId}>
      <div><strong>{member.title}</strong><small>{member.editionId}</small></div><button type="button" onClick={() => change(entries.filter(item => item !== member))}>Remove bundle member</button>
    </li>)}</ul>}
    {list.loading ? <Loading /> : list.value ? <>
      <ul className="staff-records">{list.value.data.map(candidate => <li key={candidate.stableId}>
        <strong>{candidate.title}</strong>
        <button type="button" disabled={work.busy || entries.length >= 4 || entries.some(item => item.stableId === candidate.stableId)} onClick={() => void work.run(async () => {
          const result = await request<Item<Exercise>>("/teacher/exercises/" + candidate.stableId + "/drafts/" + candidate.editionId);
          const draft = result.data.data;
          if (draft.passageVersionId !== edition || draft.state !== "DRAFT" || !Number.isSafeInteger(draft.revision) || draft.revision <= 0) {
            throw new ApiError(422, "INVALID_EVIDENCE", "Select an Exercise draft pinned to this exact Passage draft.");
          }
          change([...entries, { stableId: draft.stableId, editionId: draft.editionId, expectedRevision: draft.revision, title: draft.title }]);
        })}>Add to bundle</button>
      </li>)}</ul>
      <Pagination page={list.value.page} move={setIndex} />
    </> : <Failure error={list.error} reload={list.reload} />}
    <Failure error={work.error} />
  </div>;
}
