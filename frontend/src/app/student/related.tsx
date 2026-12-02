"use client";

import { useEffect, useRef, useState } from "react";
import { firstPage } from "./contract";
import { readProjection, type ReadResult } from "./public-api";
import { Listing, Loading, Pagination, Problem } from "./views";

export function RelatedExercises({ passageId }: { passageId: string }) {
  const [open, setOpen] = useState(false);
  const [view, setView] = useState<ReadResult | { status: "loading" }>({ status: "loading" });
  const [index, setIndex] = useState(0);
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);

  async function load(page: number) {
    request.current?.abort();
    const controller = new AbortController();
    request.current = controller;
    setIndex(page);
    setView({ status: "loading" });
    try {
      const value = await readProjection({ kind: "related", id: passageId }, { ...firstPage, page }, { signal: controller.signal });
      if (!controller.signal.aborted) setView(value);
    } catch {
      if (!controller.signal.aborted) setView({ status: "unavailable" });
    }
  }

  return <section className="student-related" aria-label="Related exercises">
    <h2 className="sr-only">Related exercises</h2>
    <button type="button" aria-expanded={open} aria-controls="student-related-results" onClick={() => {
      if (open) request.current?.abort();
      else void load(0);
      setOpen(!open);
    }}>Exercises for this passage</button>
    <div id="student-related-results" hidden={!open}>
      {open && (view.status === "loading" ? <Loading text="Loading related exercises…" /> : view.status !== "ready"
        ? <Problem state={view.status} retry={() => void load(index)} back="/student/reading" />
        : view.value.kind === "related" && <>
          <Listing value={view.value} />
          <Pagination page={view.value.page} move={page => void load(page)} />
        </>)}
    </div>
  </section>;
}
