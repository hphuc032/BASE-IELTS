# M2 decision register

M2 Design v1.2 · 2026-11-27. Product Owner decisions and release authorization recorded. Authority: Product Owner approval in the M2 Design v1.1 brief and the 2026-11-27 F03/F04 approval instruction, together with [approved v1.6](../MILESTONE-0-FINAL-v1.6.md). The 2026-11-27 release directive separately authorizes implementation once the documentation release is verified. [Sign-off package](M2-DESIGN-SIGNOFF.md).

| ID | Status | Binding decision |
| --- | --- | --- |
| P01 | APPROVED A | Course → Level → Lesson, independently managed. A canonical Passage may be unassigned or placed in one Lesson. Deactivation only affects navigation. |
| P02 | APPROVED A | DRAFT → publisher validation → FROZEN. No persisted multistage review or mandatory second reviewer. Freeze, pointer switch, audit and receipt atomic. |
| P03 | APPROVED A | Valid private plain-text explanation required for every published question. No HTML/rich-text authoring or public exposure. |
| P04 | APPROVED A | ACTIVE ADMIN only, explicitly provisioned independent CONTENT_EDIT and CONTENT_PUBLISH. One Admin can hold both. TEACHER/delegation excluded. |
| P05 | APPROVED A | Public discovery off in M2, safe projections and isolated fixtures allowed. M3 activation separately approved. TECH-06 sample delivery gated. D02/D10 unchanged. |
| P06 | APPROVED A | Atomic explicit Passage/Exercise bundles, plus standalone Passage replacement. Stale-pinned Exercises become freshly ineligible until successor editions publish. Frozen versions retained, no repin. |

## Finding crosswalk

| Finding | Design disposition | Primary contract |
| --- | --- | --- |
| R01 | Single-mode editions publishable with conditional duration. | [ERD](M2-ERD.md#exact-mode-checks) |
| R02 | Resolved. Canonical authoring independent of catalog, optional single placement. | [Roadmap](M2-IMPLEMENTATION-ROADMAP.md) |
| R03 | Atomic receipt and lookup concealment retained. F03 approves receipt-only reconciliation. | [API](M2-API-CONTRACT.md#publication-reconciliation) |
| R04 | Independent GLOBAL grants retained. F04 approves the narrow staff fence privilege extension in M2 design. Provisioning and verification remain implementation gates. | [Security](M2-SECURITY-DESIGN.md#protected-staff-read-boundary) |
| R05 | Resolved in design. Shared bounded validation registry. Measurement open. | [API](M2-API-CONTRACT.md) |
| R06 | Exact pin and bundle gate with retained paragraph UUIDs and restrictive Evidence references. | [Architecture](M2-ARCHITECTURE.md#passage-draft-paragraph-identity) |
| R07 | Resolved. EXAM requires bounded duration; no EXAM requires null. | [ERD](M2-ERD.md) |

D01–D11 and PO-01–PO-06 remain unchanged in the approved baseline. The owner-supplied M2 remediation brief directs platform-wide Learning and Exam support and permits single-mode ExerciseVersions. This is the M2 interpretation used for review and sign-off; the historical D04 wording and v1.6 bytes are preserved. TECH-06/07/09/11 and non-identity TECH-12 retain official gates. P04 settles the initial capability policy within TECH-10; G02 gates provisioning.

## v1.2 remediation crosswalk

| Finding | Corrected sections | Acceptance and milestone | Approval status |
| --- | --- | --- | --- |
| M2-F01 · High | [Architecture · Exercise edition modes](M2-ARCHITECTURE.md#exercise-edition-modes), [ERD · Exact mode checks](M2-ERD.md#exact-mode-checks), [API · Exercise mode validation](M2-API-CONTRACT.md#exercise-mode-validation), [UX · Exercise and Passage editor](M2-UX-SPECIFICATION.md#exercise-and-passage-editor-behavior) | [T18](M2-TEST-PLAN.md#t18--exercise-edition-modes-and-duration), M2.3 save, M2.4 freeze and M2.5 projection fixture | PASS in design under the owner-supplied M2 interpretation. |
| M2-F02 · High | [API · Publication reconciliation](M2-API-CONTRACT.md#publication-reconciliation), [Security · Staff projection allowlist](M2-SECURITY-DESIGN.md#staff-projection-allowlist) | [T16](M2-TEST-PLAN.md#t16--publication-concealment-and-recovery), M2.4 | PASS in design. P02/P06 support actor/root concealment. |
| M2-F03 · Medium | [Architecture · Publication outcome and replay](M2-ARCHITECTURE.md#publication-outcome-and-replay), [API · Publication reconciliation](M2-API-CONTRACT.md#publication-reconciliation), [Security · Staff projection allowlist](M2-SECURITY-DESIGN.md#staff-projection-allowlist), [UX · Publication recovery](M2-UX-SPECIFICATION.md#publication-recovery) | [T16](M2-TEST-PLAN.md#t16--publication-concealment-and-recovery), M2.4 and M2.6 UX | APPROVED BY PRODUCT OWNER. [Approval record](#product-owner-approval-record). |
| M2-F04 · High | [Security · Protected staff read boundary](M2-SECURITY-DESIGN.md#protected-staff-read-boundary), [Architecture · Protected staff reads](M2-ARCHITECTURE.md#protected-staff-reads), [API · Admin endpoints](M2-API-CONTRACT.md#admin-endpoints) | [T08/T11](M2-TEST-PLAN.md#t08-and-t11--protected-staff-read-and-revoke), first protected GET acceptance in M2.1 or M2.2 and every subsequent staff GET family | APPROVED BY PRODUCT OWNER for M2 design. [Approval record](#product-owner-approval-record). |
| M2-F05 · Medium | [Architecture · Passage draft paragraph identity](M2-ARCHITECTURE.md#passage-draft-paragraph-identity), [ERD · Paragraph identity](M2-ERD.md#paragraph-identity-and-restricted-reads), [API · Passage paragraph updates](M2-API-CONTRACT.md#passage-paragraph-updates), [UX · Exercise and Passage editor](M2-UX-SPECIFICATION.md#exercise-and-passage-editor-behavior) | [T14](M2-TEST-PLAN.md#t14--passage-paragraphs-and-evidence), M2.2 ID/PUT and M2.3 Evidence integration | PASS in design. P06 and exact-edition membership are preserved. |

## Product Owner approval record

Approval context for F03 and F04: the Product Owner's explicit M2 Design v1.2 approval instruction of 2026-11-27 following independent re-review. The approvals apply to the M2 design contracts.

| Decision ID | Date | Status | Approved decision |
| --- | --- | --- | --- |
| F03 | 2026-11-27 | APPROVED BY PRODUCT OWNER | Receipt-only COMMITTED/UNKNOWN. Verify a durable receipt on primary PostgreSQL. Replay the original result for the same UUID and intent and reject changed intent with 409 only against a committed receipt visible to the actor/root. Rollback without a durable receipt leaves no original intent to compare. The client preserves UUID and payload. No operation ledger. |
| F04 | 2026-11-27 | APPROVED BY PRODUCT OWNER | Add the narrow M2 staff-reader fence privilege contract: content_staff_reader has USAGE on account_fence_routines and EXECUTE on the exact lockAndCheckActor(uuid,bigint) signature in that schema. Use only allowlisted scoped projections. Hold the fence on the same connection and outer transaction through full DTO materialization. No authority to provision or change the database under this approval. |

G01–G03 remain [open technical decisions](M2-OPEN-QUESTIONS.md#remaining-technical-gates). The Product Owner’s 2026-11-27 M2 Release and Autonomous Implementation directive authorizes freezing and releasing v1.2 to main, then implementing on a dedicated feature branch after verification of the remote documentation commit. Existing technical and milestone gates still apply.

## 2026-11-27 implementation scope approvals

| Decision ID | Date | Status | Approved decision |
| --- | --- | --- | --- |
| PO-07 | 2026-11-27 | APPROVED BY PRODUCT OWNER · Option A | Exercise, ExerciseVersion, Evidence, question graphs, answer keys, marking, and Exercise authoring and persistence remain in M2.3. V18 is reserved and unimplemented during M2.2. Grading remains outside this work. |
| PO-08 | 2026-11-27 | APPROVED BY PRODUCT OWNER · Option A | M2.2 covers backend Passage staff authoring. Catalog and Reading staff editor UIs belong to M2.6. |

## 2026-11-27 performance and overload approvals

| Decision | Date | Status | Approved policy |
| --- | --- | --- | --- |
| PO-09 | 2026-11-27 | APPROVED BY PRODUCT OWNER · Option A | Representative normal workload must meet HTTP p95 ≤ 100 ms and HTTP p99 ≤ 200 ms. Use authenticated end-to-end HTTP observations. |
| PO-10 | 2026-11-27 | APPROVED BY PRODUCT OWNER · Option A | Catalog returns fail-fast HTTP 503 when its database pool cannot admit additional work. Admission is bounded without an unbounded waiting queue. Rejected requests execute no protected business SQL. Database SQL requires successful connection acquisition. |

Measure normal workload and overload separately. Exclude overload 503 responses from normal-workload latency percentiles and report them separately. Demonstrate recovery after connections become available. AUTH, CSRF, account fencing, authorization and atomic audit remain required. These approvals set policy. G03 closure depends on reproducible evidence.

## 2026-11-27 operational envelope and feature release approvals

| Decision | Status | Approved policy |
| --- | --- | --- |
| PO-11 | APPROVED · Option A | Initial Catalog operations support 20,000 Courses, 24 Levels per Course and 256 Lessons per Level. Dedicated pools have three reader and two writer connections with no waiting queue. The API limits are page size 50, page index 99 and 100 Unicode scalar values in search. Normal HTTP must meet PO-09. Overload must meet PO-10. These are operational limits and the existing API bounds. No new database cardinality constraints were authorized. |
| PO-12 | APPROVED · Option A | After all release gates pass, create a reviewed checkpoint on the designated integration feature branch, push to GitHub, verify the exact remote SHA and publish the acceptance documentation. Main merge, production deployment, production provisioning and public route activation require separate approval. |

## 2026-11-29 M2.3 inventory, benchmarks and implementation approvals

Source is the Product Owner's M2.3 Integration Owner Master Execution Directive supplied on 2026-11-29.

| Decision | Status | Scope and acceptance |
| --- | --- | --- |
| PO-13 | APPROVED · Option A | Inventory imported frozen Passage editions against an authoritative import manifest and a consistent read-only snapshot. Export only edition identity, provenance and counts. Classify the accepted 32-paragraph and two-translations-per-paragraph boundaries. Record BLOCKED if the source, principal or edition mapping is unavailable. |
| PO-14 | APPROVED · Option A | Initial M2.3 benchmark and validation baseline is 20 groups, 100 questions, 100 total points and 512 KiB canonical graph. Measure normal, maximum and one-over cases with the approved HTTP latency budgets where applicable. Evidence fan-out requires a proposal and measured evidence. No automatic database cardinality constraint. |
| PO-15 | APPROVED · Option A | Implement M2.3 on a dedicated feature branch after reviewing dependencies and allocating migration ownership. Acceptance requires PostgreSQL 17.12 migration, exact membership, authorization, transaction and rollback, independent review, G03 and regression evidence. Publication and production remain gated. |

The Product Owner's subsequent confirmation on 2026-11-29 lifts the discovery-only restriction for implementation in the isolated M2.3 worktrees. Agent B owns V20. Agent A and the Integration Owner own V21 and V22. Acceptance and feature release require a separate final decision. PO-13 permits collecting source and relationship metadata, including paragraph and translation record identities, for review before any import or transformation. It requires verified source provenance and read-only access. Development and synthetic fixtures do not establish source authority.

## 2026-11-30 final execution decisions

| Decision | Status | Scope |
| --- | --- | --- |
| PO-16 | APPROVED · Option A | Start Docker Desktop when safe for disposable PostgreSQL 17.12 verification. Inspect the environment before startup, preserve unrelated workloads and volumes, and verify fixture identity, Flyway history and checksums. |
| PO-17 | APPROVED · Option A | Defer PO-13 and exclude legacy frozen Reading imports from M2.3 acceptance. Preserve all historical editions and test exact Passage edition pinning with isolated fixture data. |
| PO-18 | APPROVED · Option B | Normal Exercise PUT keeps p95 ≤100 ms and p99 ≤200 ms. Maximum Exercise PUT at 512 KiB and Passage list GET each use p95 ≤150 ms and p99 ≤250 ms. All other budgets, Catalog PO-09 and Catalog PO-10 remain in effect. Apply the revised budgets to fresh measurements of the final candidate. |

The subsequent database remediation used the same PO-18 limits. The proposed V23 single-pass validator failed its conditional performance check and remains unallocated. [Migration ledger](M2.1-MIGRATION-OWNERSHIP.md#proposed-m23-database-remediation-allocation)

### 30 November 2026 · PO-19 feature release directive

**PO-19 · APPROVED · Option A.** The Product Owner's M2.3 Final Acceptance & Feature Release directive supersedes only the maximum 512 KiB Exercise PUT budget, from 150/250 ms to 220/300 ms p95/p99. Each PostgreSQL 17.12 history, fresh through V22 and V17.3-to-V22 upgrade, must meet both limits independently with 120 measured authenticated HTTP requests at concurrency two and zero failed requests. Normal Exercise PUT stays at 100/200 ms, Passage list GET at 150/250 ms, and Catalog reads at 100/200 ms. PO-10 overload, authorization, CAS, typed audit, Evidence integrity and rollback remain required. V23 has no allocation. [Performance report](M2.3-PERFORMANCE-REPORT.md)

PO-13 is **DEFERRED** under PO-17. Its original approval and provenance requirements remain recorded above for the deferred work. [Deferred inventory work item](M2-OPEN-QUESTIONS.md#deferred-po-13-inventory)

## M2.4 execution directive

The Product Owner authorized implementation and a conditional feature release for M2.4 from the accepted M2.3 checkpoint. F03 receipt-only reconciliation and F04 protected reads govern the implementation. The directive requires explicit forward migration allocation and measured G03 approval for new publication limits. [M2.4 acceptance record](M2.4-ACCEPTANCE.md)

### 1 December 2026 · PO-20 through PO-22

| Decision | Approval | Scope and acceptance |
| --- | --- | --- |
| PO-20 | APPROVED, conditional | Allocate V23 only after a reviewed forward-only necessity demonstration. V1–V22 byte hashes and checksums stay fixed. V18/V19 stay reserved. Fresh V1–V23 and V22-to-V23 upgrade, Flyway validation, zero-change rerun, rollback, authorization and concurrency are mandatory. |
| PO-21 | APPROVED | A bundle contains at most four Exercises. Each Exercise may use up to 512 KiB. Total canonical stored payload for the Passage plus all included Exercises may use up to 2 MiB. Stable-root locking serializes publication per root. Reject oversized or invalid graphs without partial writes. Preserve receipt and audit history, frozen editions, exact edition pins and Evidence integrity. |
| PO-22 | APPROVED | p95/p99 budgets in ms are 150/250 for single Exercise publication, 250/400 for bundles, 100/200 for reconciliation, and 200/350 for archive or withdrawal. The final PostgreSQL 17.12 benchmark requires at least 120 successful HTTP requests per workload and history at concurrency two, zero normal failures, and separate contention and overload results. Earlier Catalog and Reading budgets remain effective. |

The Integration Owner reviewed Agent A's inventory and approved `V23__content_publication.sql` under PO-20. V22 has authoring predicates and pointer integrity but lacks a global durable publication receipt, typed publication audit linkage, and guarded publish, archive, withdrawal, history and reconciliation entry points. The V11 credential-reset receipt belongs to identity and cannot provide those contracts. [Migration ownership](M2.1-MIGRATION-OWNERSHIP.md#m24-publication-allocation)

## M2.5 approval · 1 December 2026

| Decision | Status | Approved scope |
| --- | --- | --- |
| PO-23 | APPROVED | Catalog exposes id, slug or code, title or name, description and displayOrder. Passage exposes stable id, slug, title, summary, approved topic and original detail text. Exercise metadata exposes id, slug, title, summary, modes and examDurationSeconds. Omit derived reading metrics and all samples, marking, correct answers, scores, feedback, Evidence, author/lifecycle data, receipts, audits and identity/session data. |
| PO-24 | APPROVED | Original authored text only. Translations and locale fallback are excluded. |
| PO-25 | APPROVED | Literal case-insensitive q, 1–100 Unicode scalars. Zero-based page 0–99, default size 20 and max 50. Catalog order displayOrder then UUID ascending. Canonical Reading order frozenAt descending then UUID ascending. Lesson placement order position then UUID ascending. Empty eligible collection 200, concealed parent or detail 404. Canonical Reading eligibility independent of Catalog status. |
| PO-26 | APPROVED | Normal p95/p99 100/200 ms. Large Passage, four-member visibility and anonymous mix 150/250 ms. Eight reader connections, no queue, 768 KiB response, 500 ms statement and one-second transaction bounds. Saturation returns generic pre-checkout 503 with zero SQL/waiters and no session changes. Verify recovery and rejection p95 ≤50 ms. |

M2.5 authorizes the projection foundation and isolated verification. V24 is exclusively allocated to Agent A. V25 is unallocated. Public discovery, production principal provisioning, public pages and sample delivery retain their separate gates. [Frozen cross-layer contract](M2.5-PROJECTION-HANDOFF.md)

## Forensic remediation checkpoint

The forensic directive retains PO-23 through PO-26 and their approved thresholds. The V24 fixture-bootstrap split remains pending Product Owner approval. [Gate matrix](M2.5-ACCEPTANCE.md)

## 2026-12-01 Product Owner decision on the V24 isolated bootstrap

The Product Owner selected **Approve the documented isolated bootstrap** in the final verification conversation on 2026-12-01. The approval is for dedicated disposable PostgreSQL fixtures. It covers the fixture bootstrap identity `postgres`, exact `content_public_projection_owner` NOLOGIN owner, dedicated `content_public_reader` login, the exact grants applied after Flyway, the unchanged NOCREATEROLE `base_ielts_migration` principal, and the documented revocation and recovery procedure. The decision was recorded by this confirmation rather than assigned a new PO number. G02 production provisioning and live route activation remain separately gated. [Exact fixture ACL](../../backend/src/test/postgresql/m25-public-grants.sql) · [Revocation and recovery](M2.5-SECURITY-REVIEW.md#forensic-remediation-checkpoint)
