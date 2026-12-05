"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { ApiError, StaffRequestContext, bindStaffSession, isAdmin, request, type Item, type Profile, type StaffSession } from "./client";
import { authChannel, authEvent, type Page } from "./contract";
import { Breadcrumbs, Card, Empty, Failure, Heading, Loading, useWork } from "./ui";
import Catalog from "./catalog";
import Content from "./content";
import { clearReceiptReferences } from "./receipt-references";

const surfaces = [
  { key: "courses", label: "Courses", letter: "C", detail: "Courses, levels and lessons" },
  { key: "reading", label: "Reading", letter: "R", detail: "Passages, paragraphs and placement" },
  { key: "exercises", label: "Exercises", letter: "E", detail: "Questions, answers and evidence" },
] as const;
type Surface = typeof surfaces[number]["key"];
type State =
  | { status: "ready"; profile: Profile; session: StaffSession; counts: Partial<Record<Surface, number>> }
  | { status: "guest" | "forbidden" | "loading" }
  | { status: "failure"; error: unknown };

export default function Workspace({ path }: { path: string[] }) {
  const [state, setState] = useState<State>({ status: "loading" });
  const [attempt, setAttempt] = useState(0);
  const logout = useWork();
  useEffect(() => {
    const lifetime = new AbortController();
    let requestIndex = 0;
    let session: StaffSession | undefined;
    function revoke() { session?.revoke(); session = undefined; }
    function forget() {
      requestIndex++;
      revoke();
      setState({ status: "guest" });
    }
    async function verify() {
      const index = ++requestIndex;
      const current = () => !lifetime.signal.aborted && index === requestIndex;
      const update = (next: State) => { if (current()) setState(next); };
      try {
        const { data: { data: profile } } = await request<Item<Profile>>("/users/me", { signal: lifetime.signal });
        if (!current()) return;
        clearReceiptReferences(profile.id);
        if (!isAdmin(profile)) { revoke(); update({ status: "forbidden" }); return; }
        if (session?.actor !== profile.id) {
          revoke();
          update({ status: "loading" });
          const bound = await bindStaffSession(profile.id, lifetime.signal);
          if (!current()) { bound.revoke(); return; }
          session = bound;
        }
        const counts: Partial<Record<Surface, number>> = {};
        let failure: unknown;
        for (const item of surfaces) {
          try {
            const { data } = await request<Page<unknown>>("/teacher/" + item.key + "?size=1", { signal: lifetime.signal });
            if (!current()) return;
            counts[item.key] = data.page.totalElements;
          } catch (error) {
            if (!current()) return;
            if (error instanceof ApiError && error.status === 401) throw error;
            if (!(error instanceof ApiError) || (error.status !== 403 && error.status !== 404)) failure = error;
          }
        }
        if (Object.keys(counts).length) update({ status: "ready", profile, session, counts });
        else { revoke(); update(failure ? { status: "failure", error: failure } : { status: "forbidden" }); }
      } catch (error) {
        if (current()) revoke();
        update(error instanceof ApiError && error.status === 401 ? { status: "guest" } : { status: "failure", error });
      }
    }
    const broadcast = new BroadcastChannel(authChannel);
    broadcast.onmessage = event => {
      if (event.data !== "changed") return;
      forget();
      const index = requestIndex;
      void request<Item<Profile>>("/users/me", { signal: lifetime.signal }).then(() => {
        if (!lifetime.signal.aborted && requestIndex === index) void verify();
      }).catch(error => {
        // A 401 emits authEvent as well. Expiry without a broadcast preserves references.
        if (!lifetime.signal.aborted && requestIndex === index + 1 && error instanceof ApiError && error.status === 401) {
          clearReceiptReferences();
        }
      });
    };
    window.addEventListener(authEvent, forget);
    window.addEventListener("focus", verify);
    void verify();
    return () => {
      lifetime.abort();
      revoke();
      broadcast.close();
      window.removeEventListener(authEvent, forget);
      window.removeEventListener("focus", verify);
    };
  }, [attempt]);

  if (state.status !== "ready") return <div className="staff-workspace staff-entry">
    <Heading className="staff-home-heading" eyebrow="BASE IELTS" title="Staff workspace" description="Manage courses, Reading and Exercises." />
    {state.status === "loading" && <Loading />}
    {state.status === "guest" && <Card><h2>Sign in to continue</h2><p>Use your existing BASE IELTS staff account.</p><Link className="staff-button staff-primary" href="/account/login?next=/teacher">Staff sign-in</Link></Card>}
    {state.status === "forbidden" && <Card><Empty title="Staff access is unavailable">Ask your administrator to review your content permissions.</Empty><Link href="/account/profile">Open account</Link></Card>}
    {state.status === "failure" && <Failure error={state.error} reload={() => setAttempt(n => n + 1)} />}
  </div>;

  const { profile, counts, session } = state;
  const section = path[0];
  const activeSurface = section === "levels" || section === "lessons" ? "courses" : section;
  const blocked = Boolean(activeSurface && !Object.keys(counts).includes(activeSurface));
  return <StaffRequestContext.Provider value={session.request}><div className="staff-workspace">
    <header className="staff-top">
      <Link className="staff-brand" href="/teacher"><span aria-hidden="true">B</span> BASE IELTS</Link>
      <div className="staff-top-actions">
        <span className="staff-fixture">Isolated fixture</span>
        <details className="staff-account">
          <summary><span className="staff-avatar" aria-hidden="true">{profile.displayName.slice(0, 1).toUpperCase()}</span>{profile.displayName}</summary>
          <div>
            <Link href="/account/profile">My profile</Link>
            <button disabled={logout.busy} onClick={() => void logout.run(async () => {
              await session.request<void>("/auth/logout", { method: "POST" });
              session.revoke();
              clearReceiptReferences();
              setState({ status: "guest" });
              const channel = new BroadcastChannel(authChannel);
              channel.postMessage("changed");
              channel.close();
            })}>Sign out</button>
          </div>
        </details>
      </div>
    </header>
    <div className="staff-frame" key={profile.id}>
      <aside className="staff-sidebar">
        <nav aria-label="Staff navigation">
          <p>Workspace</p>
          <Link href="/teacher" aria-current={!section ? "page" : undefined}><span aria-hidden="true">⌂</span> Dashboard</Link>
          <p>Content management</p>
          {surfaces.filter(surface => counts[surface.key] !== undefined).map(surface => <Link key={surface.key} href={"/teacher/" + surface.key}
            aria-current={activeSurface === surface.key ? "page" : undefined}><span aria-hidden="true">{surface.letter}</span> {surface.label}</Link>)}
        </nav>
        <p className="staff-side-note">BASE IELTS<br />Staff workspace</p>
      </aside>
      <div className="staff-content">
        <Failure error={logout.error} />
        {blocked ? <Card><Empty title="Staff access is unavailable">This section is outside your assigned scope.</Empty></Card>
          : !section ? <Dashboard counts={counts} />
          : section === "reading" || section === "exercises"
          ? <Content key={path.join("/")} kind={section} id={path[1]} draftId={path[3]} actor={profile.id} />
          : <Catalog key={path.join("/")} kind={section as "courses" | "levels" | "lessons"} id={path[1]} />}
      </div>
    </div>
  </div></StaffRequestContext.Provider>;
}

function Dashboard({ counts }: { counts: Partial<Record<Surface, number>> }) {
  return <>
    <Breadcrumbs items={[{ label: "Workspace" }, { label: "Dashboard" }]} />
    <Heading className="staff-home-heading" eyebrow="Content management" title="Staff dashboard" description="Explore and manage the content in your assigned scope." />
    <div className="staff-metrics">
      {surfaces.filter(item => counts[item.key] !== undefined).map(item => <Link key={item.key} href={"/teacher/" + item.key} className="staff-metric">
        <span className="staff-icon" aria-hidden="true">{item.letter}</span>
        <span>{item.label}</span><strong>{counts[item.key]?.toLocaleString("en")}</strong>
        <small>{item.detail}</small><span className="staff-metric-arrow" aria-hidden="true">↗</span>
      </Link>)}
    </div>
  </>;
}
