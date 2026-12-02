const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
export const isId = (value: string) => uuid.test(value);
export const MAX_PAGE = 99;
export const DEFAULT_SIZE = 20;

export type Root = "home" | "courses" | "reading" | "exercises";
export type Collection = { kind: "courses" | "reading" | "exercises" } |
  { kind: "levels" | "lessons" | "lesson"; id: string };
export type Detail = { kind: "passage"; id: string } | { kind: "exercise"; id: string };
export type DataRoute = Collection | Detail | { kind: "related"; id: string };
export type Route = { kind: "home" } | Collection | Detail;
export type PageQuery = { page: number; size: number; q: string; topicId?: string };
export type RawQuery = Record<string, string | string[] | undefined>;
export const firstPage: PageQuery = { page: 0, size: DEFAULT_SIZE, q: "" };

export function fixtureOrigin(flag: string | undefined, origin: string | undefined) {
  if (flag !== "true" || !origin || !/^http:\/\/127\.0\.0\.1:[0-9]{1,5}\/?$/.test(origin)) return null;
  try {
    const url = new URL(origin);
    return Number(url.port || 80) > 0 ? url.origin : null;
  } catch {
    return null;
  }
}

export function parseRoute(parts: string[]): Route | null {
  if (!parts.length) return { kind: "home" };
  const [section, id, child] = parts;
  if (parts.length === 1 && (section === "courses" || section === "reading" || section === "exercises")) return { kind: section };
  if (!id || !isId(id)) return null;
  const stableId = id.toLowerCase();
  if (parts.length === 2 && section === "lessons") return { kind: "lesson", id: stableId };
  if (parts.length === 2 && section === "reading") return { kind: "passage", id: stableId };
  if (parts.length === 2 && section === "exercises") return { kind: "exercise", id: stableId };
  if (parts.length === 3 && section === "courses" && child === "levels") return { kind: "levels", id: stableId };
  if (parts.length === 3 && section === "levels" && child === "lessons") return { kind: "lessons", id: stableId };
  return null;
}

export function rootFor(route: Route): Root {
  switch (route.kind) {
    case "levels": case "lessons": case "lesson": return "courses";
    case "passage": return "reading";
    case "exercise": return "exercises";
    default: return route.kind;
  }
}

export const supportsSearch = (route: DataRoute) => !["lesson", "passage", "exercise"].includes(route.kind);

export function validSearch(value: string) {
  let count = 0;
  for (const character of value) {
    const point = character.codePointAt(0)!;
    if (++count > 100 || point === 0 || (point >= 0xd800 && point <= 0xdfff)) return false;
  }
  return true;
}

function number(value: string | undefined, fallback: number) {
  return value === undefined ? fallback : /^[0-9]{1,2}$/.test(value) ? Number(value) : NaN;
}

export function parseQuery(route: DataRoute, values: RawQuery): PageQuery | null {
  const paginated = route.kind !== "passage" && route.kind !== "exercise";
  const keys = [...(paginated ? ["page", "size"] : []), ...(supportsSearch(route) ? ["q"] : []), ...(route.kind === "reading" ? ["topicId"] : [])];
  if (Object.entries(values).some(([key, value]) => !keys.includes(key) || typeof value !== "string")) return null;
  const page = number(values.page as string | undefined, firstPage.page);
  const size = number(values.size as string | undefined, firstPage.size);
  const q = (values.q ?? "") as string;
  const topic = values.topicId as string | undefined;
  if (!Number.isInteger(page) || page < 0 || page > MAX_PAGE || !Number.isInteger(size) || size < 1 || size > 50 ||
      !validSearch(q) || (topic !== undefined && !isId(topic))) return null;
  return { page, size, q, ...(topic ? { topicId: topic.toLowerCase() } : {}) };
}

export function fromSearchParams(query: URLSearchParams): RawQuery {
  const values: RawQuery = Object.create(null);
  for (const [key, value] of query) values[key] = Object.hasOwn(values, key) ? ["duplicate"] : value;
  return values;
}

export function querySuffix(query: PageQuery, includeDefaults = false) {
  const params = new URLSearchParams();
  if (includeDefaults || query.page !== firstPage.page) params.set("page", String(query.page));
  if (includeDefaults || query.size !== firstPage.size) params.set("size", String(query.size));
  if (query.q !== "") params.set("q", query.q);
  if (query.topicId) params.set("topicId", query.topicId);
  const serialized = params.toString();
  return serialized ? "?" + serialized : "";
}

export function uiPath(route: Route) {
  switch (route.kind) {
    case "home": return "/student";
    case "courses": case "reading": case "exercises": return "/student/" + route.kind;
    case "levels": return "/student/courses/" + route.id + "/levels";
    case "lessons": return "/student/levels/" + route.id + "/lessons";
    case "lesson": return "/student/lessons/" + route.id;
    case "passage": return "/student/reading/" + route.id;
    case "exercise": return "/student/exercises/" + route.id;
  }
}

export function apiPath(route: DataRoute, query: PageQuery) {
  if ("id" in route && !isId(route.id)) throw new Error("Invalid projection route");
  const suffix = querySuffix(query, true);
  switch (route.kind) {
    case "courses": return "/api/v1/public/courses" + suffix;
    case "levels": return "/api/v1/public/courses/" + route.id + "/levels" + suffix;
    case "lessons": return "/api/v1/public/levels/" + route.id + "/lessons" + suffix;
    case "lesson": return "/api/v1/public/lessons/" + route.id + suffix;
    case "reading": return "/api/v1/reading" + suffix;
    case "passage": return "/api/v1/reading/" + route.id;
    case "related": return "/api/v1/reading/" + route.id + "/exercises" + suffix;
    case "exercises": return "/api/v1/exercises" + suffix;
    case "exercise": return "/api/v1/exercises/" + route.id;
  }
}
