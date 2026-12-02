"use client";

import { createContext, useContext } from "react";
import { authEvent, type Versioned } from "./contract";

const messages: Record<string, string> = {
  AUTH_REQUIRED: "Your session ended. Sign in to continue.",
  FORBIDDEN: "Your account does not have access to this action.",
  CSRF_INVALID: "The form session changed. Reload before trying again.",
  NOT_FOUND: "This item is unavailable or outside your staff scope.",
  REVISION_MISMATCH: "A newer revision exists. Reload the item before saving.",
  PRECONDITION_REQUIRED: "Reload the item to get its current revision.",
  INVALID_PRECONDITION: "The revision could not be used. Reload the item.",
  DUPLICATE_SLUG: "That slug is already in use.",
  CONFLICT: "The requested change conflicts with the current record.",
  CURRENT_VERSION_MISMATCH: "The current edition changed. Reload the publication history.",
  OPERATION_CONFLICT: "The operation reference is already bound to a different committed request.",
  INVALID_STATE: "This change is unavailable in the current state.",
  INVALID_PUBLISH_STATE: "The selected draft is not ready to publish.",
  INVALID_AVAILABLE_MODES: "Select Learning, Exam, or both.",
  INVALID_EXAM_DURATION: "Enter an integer duration from 1 to 86,400 seconds for Exam mode.",
  INVALID_EVIDENCE: "Choose Evidence from the exact selected Passage edition.",
  EXPLANATION_REQUIRED: "Add a private explanation to every question before publishing.",
  PARAGRAPH_REFERENCED: "This paragraph is referenced by an Exercise. Keep it or remove the reference first.",
  PASSAGE_EDITION_NOT_FROZEN: "Publish the pinned Passage edition or include this Exercise in its bundle.",
  PAYLOAD_TOO_LARGE: "The submitted graph exceeds the allowed size.",
  INVALID_INPUT: "Check the form fields and the allowed graph limits.",
};

export class ApiError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code = "", message?: string) {
    super(message ?? (messages[code] || (status === 401 ? messages.AUTH_REQUIRED : status === 403
      ? messages.FORBIDDEN : status === 404 ? messages.NOT_FOUND : status === 409
      ? messages.CONFLICT : status === 412 ? messages.REVISION_MISMATCH : status >= 500 || status === 0
      ? "The service is temporarily unavailable. Try again when it is ready."
      : "Could not complete the request. Review the form and try again.")));
    this.status = status;
    this.code = code;
  }
}

type Options = { method?: "GET" | "POST" | "PATCH" | "PUT"; body?: string; tag?: string; operationId?: string; signal?: AbortSignal };

async function reject(response: Response): Promise<never> {
  let code = "";
  try {
    const body = await response.json();
    if (typeof body?.error?.code === "string") code = body.error.code;
  } catch {
    // The HTTP status is enough to classify an opaque response.
  }
  if (response.status === 401 || (response.status === 403 && code === "CSRF_INVALID")) window.dispatchEvent(new Event(authEvent));
  throw new ApiError(response.status, code);
}

type Request = <T>(path: string, options?: Options) => Promise<Versioned<T>>;

async function send<T>(path: string, options: Options = {}, csrfToken?: string): Promise<Versioned<T>> {
  if (!path.startsWith("/teacher/") && path !== "/users/me" && path !== "/auth/logout") {
    throw new Error("Unsupported staff endpoint.");
  }
  const { method = "GET", body, tag, operationId, signal } = options;
  const headers = new Headers({ Accept: "application/json" });
  const config = { cache: "no-store", credentials: "same-origin", redirect: "error", signal } as const;
  if (method !== "GET") {
    if (!csrfToken) throw new ApiError(401, "AUTH_REQUIRED");
    headers.set("X-CSRF-TOKEN", csrfToken);
  }
  if (body !== undefined) headers.set("Content-Type", "application/json");
  if (tag !== undefined) headers.set("If-Match", tag);
  if (operationId !== undefined) headers.set("Publication-Operation-Id", operationId);
  const res = await fetch("/api/v1" + path, { ...config, headers, method, body });
  if (!res.ok) return reject(res);
  return { data: res.status === 204 ? undefined as T : await res.json() as T, tag: res.headers.get("ETag") };
}

export type Item<T> = { data: T };
export type Profile = { id: string; displayName: string; status: string; roles: string[] };
export const isAdmin = (profile: Profile) => profile.status === "ACTIVE" && profile.roles.includes("ADMIN");

export const request: Request = (path, options) => send(path, options);
export const StaffRequestContext = createContext<Request>(request);
export const useStaffRequest = () => useContext(StaffRequestContext);

export type StaffSession = { actor: string; request: Request; revoke: () => void };

export async function bindStaffSession(actor: string, signal: AbortSignal): Promise<StaffSession> {
  async function readToken() {
    const csrf = await fetch("/api/v1/auth/csrf?scope=AUTH", { cache: "no-store", credentials: "same-origin", redirect: "error", signal });
    if (!csrf.ok) return reject(csrf);
    const { data } = await csrf.json();
    if (data?.headerName !== "X-CSRF-TOKEN" || typeof data.token !== "string" || !data.token) throw new ApiError(503);
    return data.token as string;
  }
  async function verifyActor() {
    const { data: { data: profile } } = await request<Item<Profile>>("/users/me", { signal });
    if (profile.id !== actor || !isAdmin(profile)) throw new ApiError(401, "AUTH_REQUIRED");
  }

  const firstToken = await readToken();
  await verifyActor();
  let token: string | undefined = await readToken();
  await verifyActor();
  if (firstToken !== token || signal.aborted) throw new ApiError(401, "AUTH_REQUIRED");
  return {
    actor,
    async request<T>(path: string, options?: Options) {
      if (!token) throw new ApiError(401, "AUTH_REQUIRED");
      const response = await send<T>(path, options, token);
      // Revocation after dispatch cannot establish whether a mutation committed.
      if (!token) throw new ApiError(503);
      return response;
    },
    revoke: () => { token = undefined; },
  };
}

const precommitCodes: Record<number, readonly string[]> = {
  400: ["INVALID_PRECONDITION", "INVALID_PUBLICATION_OPERATION"],
  409: ["CURRENT_VERSION_MISMATCH", "INVALID_PUBLISH_STATE", "INVALID_AVAILABLE_MODES", "INVALID_EXAM_DURATION",
    "INVALID_EVIDENCE", "EXPLANATION_REQUIRED", "PASSAGE_EDITION_NOT_FROZEN", "INVALID_GRAPH"],
  412: ["REVISION_MISMATCH"],
  428: ["PRECONDITION_REQUIRED"],
};

export const isProvenPrecommitRejection = (failure: unknown) =>
  failure instanceof ApiError && precommitCodes[failure.status]?.includes(failure.code) === true;

export const json = (value: unknown) => JSON.stringify(value);

export function safeError(error: unknown) {
  return error instanceof ApiError ? error.message : "The request could not be completed. Try again when the service is ready.";
}
