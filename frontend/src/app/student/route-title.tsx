"use client";

import { useEffect, useRef } from "react";

export function RouteTitle({ title }: { title: string }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    const current = document.activeElement;
    if (current === document.body || (current instanceof HTMLAnchorElement && current.closest(".student"))) {
      heading.current?.focus({ preventScroll: true });
    }
  }, []);
  return <h1 tabIndex={-1} id="student-title" ref={heading}>{title}</h1>;
}
