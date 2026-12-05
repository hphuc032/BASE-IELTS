"use client";

import Link from "next/link";
import { useEffect, useRef, useState, type ReactNode } from "react";
import { ApiError, safeError, useStaffRequest } from "./client";
import type { Page } from "./contract";

export function useLoad<T>(path: string) {
  const request = useStaffRequest();
  const [state, setState] = useState<{ key: string; value?: T; tag?: string | null; error?: unknown }>();
  const [attempt, setAttempt] = useState(0);
  const key = path + "|" + attempt;
  useEffect(() => {
    const cancel = new AbortController();
    request<T>(path, { signal: cancel.signal }).then(result => {
      if (!cancel.signal.aborted) setState({ key, value: result.data, tag: result.tag });
    }).catch(error => { if (!cancel.signal.aborted) setState({ key, error }); });
    return () => cancel.abort();
  }, [key, path, request]);
  const loaded = state?.key === key ? state : undefined;
  return { ...loaded, loading: loaded === undefined, reload: () => setAttempt(n => n + 1) };
}

export function useWork() {
  const locked = useRef(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  async function run(task: () => Promise<void>) {
    if (locked.current) return;
    locked.current = true;
    setBusy(true);
    setError(undefined);
    try { await task(); }
    catch (failure) { setError(failure); }
    finally { locked.current = false; setBusy(false); }
  }
  return { busy, error, run };
}

export function Breadcrumbs({ items }: { items: { label: string; href?: string }[] }) {
  return <nav aria-label="Breadcrumb" className="staff-crumbs"><ol>
    {items.map(({label, href}, index) => <li key={index}>{href ? <Link href={href}>{label}</Link> : <span aria-current="page">{label}</span>}</li>)}
  </ol></nav>;
}

export function Heading({ eyebrow, title, description, actions, className = "" }: {
  eyebrow?: string; title: string; description?: string; actions?: ReactNode; className?: string;
}) {
  return <header className={["staff-heading", className].filter(Boolean).join(" ")}>
    <div>{eyebrow && <p className="staff-eyebrow">{eyebrow}</p>}<h1>{title}</h1>{description && <p className="staff-muted">{description}</p>}</div>
    {actions && <div className="staff-actions">{actions}</div>}
  </header>;
}

export function Card({ children, className = "" }: { children: ReactNode; className?: string }) {
  return <section className={"staff-card " + className}>{children}</section>;
}

export function Loading() {
  return <div className="staff-card staff-skeleton" role="status" aria-label="Loading">
    <span>Loading…</span><i aria-hidden="true" /><i aria-hidden="true" /><i aria-hidden="true" />
  </div>;
}

export function Failure({ error, reload }: { error: unknown; reload?: () => void }) {
  if (error === undefined) return null;
  return <div className="staff-alert" role="alert">
    <strong>{error instanceof ApiError && error.status === 412 ? "Revision conflict" : "Could not complete the request"}</strong>
    <p>{safeError(error)}</p>
    {reload && <button type="button" onClick={reload}>Reload</button>}
  </div>;
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="staff-empty"><h3>{title}</h3>{children && <div className="staff-muted">{children}</div>}</div>;
}

export function QueryBar({ filters, onChange }: { filters: string[]; onChange: (filter: { q: string; status: string }) => void }) {
  return <form className="staff-query" onSubmit={event => {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    onChange({ q: String(values.get("q") ?? "").trim(), status: String(values.get("status") ?? "") });
  }}>
    <label>Search<input type="search" name="q" placeholder="Search title or key" maxLength={100} /></label>
    <label>Status<select name="status"><option value="">All statuses</option>
      {filters.map(value => <option key={value} value={value}>{labelStatus(value)}</option>)}
    </select></label>
    <button type="submit">Apply filters</button>
  </form>;
}

export const labelStatus = (value: string) => ({ ACTIVE: "Active", INACTIVE: "Inactive", ARCHIVED: "Archived", CLOSED: "Closed", DRAFT: "Draft", FROZEN: "Frozen" })[value] ?? value;

export function Badge({ value }: { value: string }) {
  return <span className={"staff-badge staff-badge-" + value.toLowerCase()}>{labelStatus(value)}</span>;
}

export function Pagination({ page, move }: { page: Page<unknown>["page"]; move: (index: number) => void }) {
  return <nav className="staff-page" aria-label="Pagination">
    <span>{page.totalElements.toLocaleString("en")} results · Page {page.number + 1} of {Math.max(1, Math.min(100, page.totalPages))}</span>
    <div className="staff-actions">
      <button type="button" disabled={page.number <= 0} onClick={() => move(page.number - 1)}>Previous</button>
      <button type="button" disabled={page.number + 1 >= Math.min(100, page.totalPages)} onClick={() => move(page.number + 1)}>Next</button>
    </div>
  </nav>;
}

export const pageUrl = (path: string, index: number, filter: { q: string; status: string }, size = 20) =>
  path + "?" + new URLSearchParams({ page: String(index), size: String(size),
    ...(filter.q && { q: filter.q }), ...(filter.status && { status: filter.status }) });

export function Confirm({ title, children, confirm, submit, cancel, busy }: {
  title: string; children?: ReactNode; confirm: string; submit: () => void; cancel: () => void; busy?: boolean;
}) {
  const element = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const dialog = element.current;
    const opener = document.activeElement;
    if (dialog && !dialog.open) dialog.showModal();
    return () => {
      if (dialog?.open) dialog.close();
      if (opener instanceof HTMLElement && opener.isConnected) opener.focus();
    };
  }, []);
  return <dialog ref={element} className="staff-dialog" aria-label={title} onCancel={event => {
    event.preventDefault();
    if (!busy) cancel();
  }}>
    <h2>{title}</h2>{children}
    <div className="staff-actions">
      <button type="button" disabled={busy} onClick={cancel}>Cancel</button>
      <button className="staff-primary" type="button" disabled={busy} onClick={submit}>{confirm}</button>
    </div>
  </dialog>;
}
