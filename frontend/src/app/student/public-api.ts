import { apiPath, isId, type DataRoute, type PageQuery } from "./contract";

export type Topic = { id: string; slug: string; name: string };
export type Course = { id: string; slug: string; title: string; description: string | null; displayOrder: number };
export type Level = { id: string; code: string; name: string; description: string | null; displayOrder: number };
export type PassageSummary = { id: string; slug: string; title: string; summary: string | null; topic: Topic | null };
export type Passage = PassageSummary & { paragraphs: { heading: string | null; body: string }[] };
export type Exercise = { id: string; slug: string; title: string; summary: string | null; modes: ("LEARNING" | "EXAM")[]; examDurationSeconds: number | null };
export type PageMetadata = { number: number; size: number; totalElements: number; totalPages: number };

type Listing<K, T> = { kind: K; data: T[]; page: PageMetadata };
export type CollectionData =
  | Listing<"courses", Course> | Listing<"levels", Level> | Listing<"lessons", Course>
  | Listing<"reading", PassageSummary> | Listing<"exercises" | "related", Exercise>
  | { kind: "lesson"; data: { lesson: Course; passages: PassageSummary[] }; page: PageMetadata };
export type Projection = CollectionData | { kind: "passage"; data: Passage } | { kind: "exercise"; data: Exercise };
export type Failure = "invalid" | "missing" | "unavailable";
export type ReadResult = { status: "ready"; value: Projection } | { status: Failure };

function object(value: unknown): Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value)) throw new Error("Invalid projection object");
  return value as Record<string, unknown>;
}

function text(value: unknown) {
  if (typeof value !== "string" || !value.isWellFormed()) throw new Error("Invalid projection text");
  return value;
}
const nullable = (value: unknown) => value === null ? null : text(value);

function id(value: unknown) {
  const parsed = text(value);
  if (!isId(parsed)) throw new Error("Invalid projection identity");
  return parsed.toLowerCase();
}

function integer(value: unknown, min: number, max = Number.MAX_SAFE_INTEGER) {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value < min || value > max) throw new Error("Invalid projection number");
  return value;
}

function array<T>(value: unknown, parse: (element: unknown) => T) {
  if (!Array.isArray(value)) throw new Error("Invalid projection list");
  return value.map(parse);
}

function course(value: unknown): Course {
  const row = object(value);
  return { id: id(row.id), slug: text(row.slug), title: text(row.title), description: nullable(row.description), displayOrder: integer(row.displayOrder, 1) };
}

function level(value: unknown): Level {
  const row = object(value);
  return { id: id(row.id), code: text(row.code), name: text(row.name), description: nullable(row.description), displayOrder: integer(row.displayOrder, 1) };
}

function topic(value: unknown): Topic | null {
  if (value === null) return null;
  const row = object(value);
  return { id: id(row.id), slug: text(row.slug), name: text(row.name) };
}

function passageSummary(value: unknown): PassageSummary {
  const row = object(value);
  return { id: id(row.id), slug: text(row.slug), title: text(row.title), summary: nullable(row.summary), topic: topic(row.topic) };
}

function passage(value: unknown): Passage {
  const row = object(value);
  return { ...passageSummary(row), paragraphs: array(row.paragraphs, entry => {
    const paragraph = object(entry);
    return { heading: nullable(paragraph.heading), body: text(paragraph.body) };
  }) };
}

function exercise(value: unknown): Exercise {
  const row = object(value);
  const modes = array(row.modes, (mode): "LEARNING" | "EXAM" => {
    if (mode !== "LEARNING" && mode !== "EXAM") throw new Error("Invalid exercise mode");
    return mode;
  });
  const ordered = modes.length === 1 || (modes.length === 2 && modes[0] === "LEARNING" && modes[1] === "EXAM");
  if (!ordered || (!modes.includes("EXAM") && row.examDurationSeconds !== null)) throw new Error("Invalid exercise metadata");
  return { id: id(row.id), slug: text(row.slug), title: text(row.title), summary: nullable(row.summary), modes,
    examDurationSeconds: modes.includes("EXAM") ? integer(row.examDurationSeconds, 1, 86400) : null };
}

function metadata(value: unknown, query: PageQuery, length: number): PageMetadata {
  const page = object(value);
  const number = integer(page.number, 0, 99);
  const size = integer(page.size, 1, 50);
  const totalElements = integer(page.totalElements, 0);
  const totalPages = integer(page.totalPages, 0);
  if (number !== query.page || size !== query.size || totalPages !== Math.ceil(totalElements / size) ||
      length !== Math.min(size, Math.max(0, totalElements - number * size))) throw new Error("Invalid projection paging");
  return { number, size, totalElements, totalPages };
}

export function decodeProjection(route: DataRoute, query: PageQuery, wire: unknown): Projection {
  const envelope = object(wire);
  const kind = route.kind;
  if (kind === "passage" || kind === "exercise") {
    const data = kind === "passage" ? passage(envelope.data) : exercise(envelope.data);
    if (data.id !== route.id.toLowerCase()) throw new Error("Mismatched projection identity");
    if (kind === "passage" && "paragraphs" in data) return { kind, data };
    if (kind === "exercise" && "modes" in data) return { kind, data };
    throw new Error("Invalid projection detail");
  }
  if (kind === "lesson") {
    const row = object(envelope.data);
    const lesson = course(row.lesson);
    if (lesson.id !== route.id.toLowerCase()) throw new Error("Mismatched lesson identity");
    const passages = array(row.passages, passageSummary);
    return { kind, data: { lesson, passages }, page: metadata(envelope.page, query, passages.length) };
  }
  function listing<K, T>(kind: K, parse: (value: unknown) => T): Listing<K, T> {
    const data = array(envelope.data, parse);
    return { kind, data, page: metadata(envelope.page, query, data.length) };
  }
  switch (kind) {
    case "courses": return listing(kind, course);
    case "levels": return listing(kind, level);
    case "lessons": return listing(kind, course);
    case "reading": return listing(kind, passageSummary);
    case "exercises": case "related": return listing(kind, exercise);
  }
}

const maxBytes = 768 * 1024;
async function boundedJson(response: Response) {
  if (!response.body || !/^application\/json\b/i.test(response.headers.get("Content-Type") ?? "")) throw new Error("Invalid projection response");
  const stream = response.body.getReader();
  const decoder = new TextDecoder("utf-8", { fatal: true });
  let bytes = 0;
  let body = "";
  try {
    while (true) {
      const chunk = await stream.read();
      if (chunk.done) return JSON.parse(body + decoder.decode()) as unknown;
      bytes += chunk.value.byteLength;
      if (bytes > maxBytes) {
        await stream.cancel();
        throw new Error("Oversized projection");
      }
      body += decoder.decode(chunk.value, { stream: true });
    }
  } finally {
    stream.releaseLock();
  }
}

export async function readProjection(route: DataRoute, query: PageQuery, options: { origin?: string; signal?: AbortSignal; fetcher?: typeof fetch } = {}): Promise<ReadResult> {
  try {
    const response = await (options.fetcher ?? fetch)((options.origin ?? "") + apiPath(route, query), {
      method: "GET", credentials: "omit", cache: "no-store", redirect: "error",
      headers: { Accept: "application/json" }, signal: options.signal,
    });
    if (response.status === 400) return { status: "invalid" };
    if (response.status === 404) return { status: "missing" };
    if (!response.ok) return { status: "unavailable" };
    return { status: "ready", value: decodeProjection(route, query, await boundedJson(response)) };
  } catch (error) {
    if (options.signal?.aborted) throw error;
    return { status: "unavailable" };
  }
}
