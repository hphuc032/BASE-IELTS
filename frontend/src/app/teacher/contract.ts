export const authEvent = "base-ielts-staff-auth-required";
export const authChannel = "base-ielts-auth-change";
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
export const isId = (value: string) => uuidPattern.test(value);

export function fixtureEnabled(flag: string | undefined, origin: string | undefined) {
  if (flag !== "true" || !origin) return false;
  try {
    const url = new URL(origin);
    return url.protocol === "http:" && url.hostname === "127.0.0.1" && !!url.port &&
      !url.username && !url.password && url.pathname === "/" && !url.search && !url.hash;
  } catch {
    return false;
  }
}

export function validRoute(parts: string[]) {
  if (parts.length === 0) return true;
  const [kind, id, segment, child] = parts;
  if (!["courses", "levels", "lessons", "reading", "exercises"].includes(kind)) return false;
  if (parts.length === 1) return ["courses", "reading", "exercises"].includes(kind);
  if (!isId(id)) return false;
  return parts.length === 2 ||
    (parts.length === 4 && ["reading", "exercises"].includes(kind) && segment === "drafts" && isId(child));
}

export type Page<T> = { data: T[]; page: { number: number; size: number; totalElements: number; totalPages: number } };
export type Edition = { stableId: string; editionId: string; slug: string; title: string; state: string; currentVersionId: string | null; revision: number };
export type Versioned<T> = { data: T; tag: string | null };
export type CatalogKind = "courses" | "levels" | "lessons";
export type CatalogStatus = "ACTIVE" | "INACTIVE" | "ARCHIVED";
export type CatalogRow = {
  id: string; slug?: string; code?: string; title?: string; name?: string; parentId?: string;
  status: CatalogStatus; displayOrder: number; description?: string; revision: number;
};
export type Translation = { language: string; text: string };
export type Paragraph = { paragraphId?: string; heading: string | null; content: string; translations: Translation[] };
export type Passage = Edition & { summary: string | null; instructions: string | null; topicId: string | null; visibility: string; paragraphs: Paragraph[] };
export type Mode = "LEARNING" | "EXAM";
export type QuestionType = "MULTIPLE_CHOICE_SINGLE" | "TRUE_FALSE_NOT_GIVEN" | "YES_NO_NOT_GIVEN" | "SHORT_ANSWER" | "SENTENCE_COMPLETION";
export type Option = { key: string; content: string };
export type Evidence = { paragraphId: string; locator: string | null };
export type Marking = { correctOptionKey: string } | { value: string } | { acceptedAnswers: string[]; caseSensitive: boolean };
export type Question = {
  type: QuestionType; prompt: string; instructions: string | null; points: number; options: Option[];
  maxWords?: number | null; marking: Marking | null; explanation: string | null; evidence: Evidence[];
};
export type Group = { instructions: string | null; questions: Question[] };
export type Exercise = Edition & {
  passageId: string; passageVersionId: string; summary: string | null; visibility: string;
  availableModes: Mode[]; examDurationSeconds: number | null; groups: Group[];
};

export function collectionUrl(kind: CatalogKind, parentId?: string) {
  if (kind === "courses" && parentId === undefined) return "/teacher/courses";
  if (!parentId || !isId(parentId)) throw new Error("Choose a valid parent record.");
  if (kind === "levels") return "/teacher/courses/" + parentId + "/levels";
  if (kind === "lessons") return "/teacher/levels/" + parentId + "/lessons";
  throw new Error("Choose a valid Catalog collection.");
}

export function passageBody(passage: Passage) {
  const { title, summary, instructions, topicId, visibility } = passage;
  return {
    title, summary, instructions, topicId: topicId || null, visibility,
    paragraphs: passage.paragraphs.map(({ paragraphId, heading, content, translations }) => ({
      ...(paragraphId === undefined ? {} : { paragraphId }), heading, content,
      translations: translations.map(({ language, text }) => ({ language, text })),
    })),
  };
}

export const textQuestion = (type: QuestionType) => type === "SHORT_ANSWER" || type === "SENTENCE_COMPLETION";

export function exerciseBody(exercise: Exercise) {
  const { title, summary, visibility, passageVersionId, availableModes, examDurationSeconds } = exercise;
  return {
    title, summary, visibility, passageVersionId, availableModes,
    examDurationSeconds: availableModes.includes("EXAM") ? examDurationSeconds : null,
    groups: exercise.groups.map(({ instructions, questions }) => ({
      instructions,
      questions: questions.map(({ type, prompt, instructions, points, options, maxWords, marking, explanation, evidence }) => ({
        type, prompt, instructions, points, explanation,
        ...(type === "MULTIPLE_CHOICE_SINGLE" ? { options: options.map(({ key, content }) => ({ key, content })) } : {}),
        ...(textQuestion(type) ? { maxWords } : {}),
        ...(marking === null ? {} : { marking }),
        evidence: evidence.map(({ paragraphId, locator }) => ({ paragraphId, locator })),
      })),
    })),
  };
}

export type PublicationIntent = { id: string; tag: string; body: string };
export type Receipt = { operationId: string; outcome: "COMMITTED"; result: Published };
export type Published = { stableId: string; editionId: string; frozenAt: string; revision: number; operationId: string };

export function confirmsReceipt(value: Receipt | undefined, operationId: string, root: string) {
  return value?.outcome === "COMMITTED" && value.operationId === operationId &&
    value.result?.operationId === operationId && value.result?.stableId === root;
}
