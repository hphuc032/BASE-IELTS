"use client";

import { useEffect, useEffectEvent, useRef, useState, type FormEvent } from "react";
import { firstPage, fromSearchParams, parseQuery, querySuffix, rootFor, supportsSearch, uiPath, validSearch, type Collection, type PageQuery } from "./contract";
import { readProjection, type ReadResult } from "./public-api";
import { Breadcrumbs, collectTitle, Heading, Listing, Loading, Pagination, Problem, resultCount } from "./views";

type View = ReadResult | { status: "loading" };

function resultAnnouncement(value: View) {
  if (value.status === "loading") return "Loading results…";
  return value.status === "ready" && "page" in value.value ? resultCount(value.value.page.totalElements) + "." : "";
}

export function CollectionPanel({ route, initialQuery, initial }: { route: Collection; initialQuery: PageQuery; initial: ReadResult }) {
  const [query, setQuery] = useState(initialQuery);
  const [draft, setDraft] = useState(initialQuery.q);
  const [value, setValue] = useState<View>(initial);
  const [invalidSearch, setInvalidSearch] = useState(false);
  const request = useRef<AbortController | null>(null);
  const result = useRef<HTMLDivElement>(null);
  const heading = value.status === "ready" && value.value.kind === "lesson" ? value.value.data.lesson.title : collectTitle(route.kind);
  const path = uiPath(route);
  const searchAllowed = supportsSearch(route);

  async function update(next: PageQuery, recordHistory = true) {
    if (recordHistory) {
      const address = path + querySuffix(next);
      if (address !== location.pathname + location.search) window.history.pushState(null, "", address);
    }
    setQuery(next);
    setDraft(next.q);
    setInvalidSearch(false);
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setValue({ status: "loading" });
    try {
      const response = await readProjection(route, next, { signal: controller.signal });
      if (!controller.signal.aborted) setValue(response);
    } catch {
      if (!controller.signal.aborted) setValue({ status: "unavailable" });
    }
  }

  const restore = useEffectEvent(() => {
    if (location.pathname.toLowerCase() !== path) return;
    const parsed = parseQuery(route, fromSearchParams(new URLSearchParams(location.search)));
    if (!parsed) {
      request.current?.abort();
      setQuery(firstPage);
      setDraft("");
      setValue({ status: "invalid" });
      return;
    }
    void update(parsed, false);
  });
  useEffect(() => {
    const onHistory = () => restore();
    window.addEventListener("popstate", onHistory);
    return () => {
      request.current?.abort();
      window.removeEventListener("popstate", onHistory);
    };
  }, [path]);

  function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!validSearch(draft)) { setInvalidSearch(true); return; }
    void update({ ...query, page: 0, q: draft });
  }

  function move(page: number) {
    result.current?.focus({ preventScroll: true });
    void update({ ...query, page });
  }

  return <>
    <Breadcrumbs route={route} title={heading} />
    <Heading title={heading}>
      {value.status === "ready" && value.value.kind === "lesson" && value.value.data.lesson.description && <p>{value.value.data.lesson.description}</p>}
    </Heading>
    {searchAllowed && <form className="student-search" role="search" aria-label={"Search " + collectTitle(route.kind).toLowerCase()} onSubmit={search}>
      <label htmlFor="student-search">Search</label>
      <div className="student-controls">
        <input id="student-search" type="search" name="q" value={draft} aria-invalid={invalidSearch || undefined}
          aria-describedby={invalidSearch ? "student-search-error" : undefined}
          onChange={event => { setDraft(event.target.value); setInvalidSearch(false); }} />
        <button type="submit" className="student-primary">Search</button>
        {(draft || query.q) && <button type="button" onClick={() => void update({ ...query, page: 0, q: "" })}>Clear search</button>}
        {query.topicId && <button type="button" onClick={() => void update({ ...query, page: 0, topicId: undefined })}>Clear topic filter</button>}
      </div>
      {invalidSearch && <p role="alert" id="student-search-error">Enter no more than 100 characters and use valid text.</p>}
    </form>}
    <p className="sr-only" role="status" aria-live="polite" aria-atomic="true">{resultAnnouncement(value)}</p>
    <div ref={result} tabIndex={-1} aria-label="Results">
      {value.status === "loading" ? <Loading announce={false} /> : value.status !== "ready"
        ? <Problem state={value.status} retry={() => void update(query, false)} back={"/student/" + rootFor(route)} />
        : "page" in value.value && <>
          <Listing value={value.value} topic={route.kind === "reading" ? topicId => void update({ ...query, page: 0, topicId }) : undefined} />
          <Pagination page={value.value.page} move={move} />
        </>}
    </div>
  </>;
}
