# M2 implementation roadmap

M2 Design v1.2 · 2026-11-27. Product Owner decisions and release authorization recorded. See the [sign-off package](M2-DESIGN-SIGNOFF.md) and [Decision Register](M2-DECISION-REGISTER.md).

The Product Owner authorized M2 after verification of the documentation release. Track technical decisions in the [register](M2-DECISION-REGISTER.md). Migration numbers below are relative, assigned after inspecting current Flyway history. No V1–V12 modifications.

| Stage | Scope, dependencies and deliverables | Exit tests and gate |
| --- | --- | --- |
| M2.0 Design sign-off | Review the [sign-off package](M2-DESIGN-SIGNOFF.md) with P01–P06 and the F03/F04 design approvals recorded. Keep the M2 interpretation of D04 and the [technical gates](M2-OPEN-QUESTIONS.md#remaining-technical-gates). | Approved design release pushed to main and remote SHA verified before creating the implementation branch. |
| M2.1 Catalog foundation | After M2.0 and separate authorization, add catalog and staff REST. Apply the approved F04 reader boundary and complete T08/T11 before first protected GET acceptance. Apply G02 before provisioning and G03 before catalog queries. Staff pages wait for M2.6. | T01, T08, T09, T11, T13, T15. Catalog cannot update content pointers. |
| M2.2 Reading passage/lesson authoring | After M2.0 and separate authorization, canonical authoring may proceed independently of catalog. Placement waits for both. Staff reads implement the approved F04 boundary and require G02, plus G03 on affected paths. Add exact edition staff projection and identity-preserving draft saves. | T02, T05, T08, T09, T11, T14. Paragraph UUIDs persist through reorder and invalid changes roll back atomically. |
| M2.3 Question graph and protected answer data | After M2.2, add Exercise editions, groups, questions, options, marking, explanation and Evidence. Use exact paragraph identity and version-owned modes/duration. PO-16 permits disposable PostgreSQL 17.12 verification. PO-17 defers legacy frozen Reading imports. | T02–T03, T05, T07–T09, T11, T14–T15, T18 save cases. |
| M2.4 Publication and withdrawal | After M2.2–M2.3, apply P02/P04/P06 and the approved F03 receipt-only reconciliation. Resolve G01 and affected G03 before implementation. History and reconciliation use the approved F04 boundary. | T04–T05, T08, T11, T14, T16–T18, including primary lookup, concealment, replay, rollback/UNKNOWN and mode cases. |
| M2.5 Public projection contract | After M2.4. Safe views/read routines and public DTO tests isolated behind disabled M3 route wiring. No sample membership migration until TECH-06. | T06–T07, T12. Independent DB role denied all answer data. Release of live public discovery belongs to M3. |
| M2.6 Staff frontend | After staff APIs pass. Workspace, catalog, scoped editors and preview, history and publish/withdraw dialogs. Follow draft paragraph UUID and confirmed outcome semantics. | T08–T10, T14, T16 and T18 UI coverage, including unknown-result recovery, session expiry and CSRF. |
| M2.7 Public UI contract | Specify or fixture-render browse and reading screens after safe projection. No site navigation change or endpoint activation during M2. Live feature implementation/enablement belongs to M3. | T07/T10/T12 for isolated fixtures if authorized. M3 remains gated. |
| M2.8 Integrated acceptance | Run M1 regressions, fresh and upgrade PostgreSQL with least-privilege roles, backend/frontend builds and Edge flows. | Applicable T01–T18 and M1 tests pass. Document deferred work and production gates. |

Content migrations are forward-only under separate ownership. A feature can land disabled only if explicitly in the authorized implementation scope, with public access denied by default and permission tests proving the disabled state. No assessment schema or execution in this roadmap.

## Reconciled sequencing

M2.1 and canonical M2.2 can proceed independently after authorization within their respective gates. M2.3 uses exact Passage edition and paragraph IDs. M2.4 adds receipts and lookup under F03/F04 after the applicable technical decisions. See the [remediation crosswalk](M2-DECISION-REGISTER.md#v12-remediation-crosswalk) for work package dependencies. M2.5 verifies a safe fixture. Public discovery remains disabled until M3 and samples remain gated by TECH-06. The recorded M2 authorization takes effect after the design release is verified.

## 2026-11-27 scope clarification

[PO-07 and PO-08](M2-DECISION-REGISTER.md#2026-11-27-implementation-scope-approvals) confirm M2.2 backend Passage authoring and Passage-to-Lesson placement, M2.3 Exercise/Evidence, and M2.6 staff editors. V18 stays reserved and unimplemented in M2.2. The placement contract uses the existing Catalog ReadingLesson identity and requires an approved forward-only migration order.

## 2026-11-27 G03 verification after PO-09 and PO-10

M2.1 and M2.2 must show HTTP p95 ≤ 100 ms and p99 ≤ 200 ms under representative normal workload. M2.1 must independently verify fail-fast Catalog pool admission, HTTP 503 at saturation, no protected SQL on rejection, a bounded queue, and recovery after release. Keep overload observations separate from normal latency percentiles. Preserve the M1 staff transaction and security checks. [Approved decisions](M2-DECISION-REGISTER.md#2026-11-27-performance-and-overload-approvals)

PO-11 sets the initial Catalog operating envelope. PO-12 authorizes the feature checkpoint after all applicable acceptance gates pass. The release does not change the M2.3 Exercise/Evidence, M2.4 publication, M2.6 staff UI or M3 public-discovery sequencing. [Decision register](M2-DECISION-REGISTER.md#2026-11-27-operational-envelope-and-feature-release-approvals)

## 2026-11-30 M2.3 final performance gates

PO-19 Option A sets maximum 512 KiB Exercise PUT to 220/300 ms p95/p99. Normal Exercise PUT remains 100/200 ms. Passage list GET uses the 150/250 ms PO-18 limit. Catalog retains 100/200 ms and the separate PO-10 overload and recovery checks. Both Exercise fixture histories must meet all applicable limits with zero failures. G02 and later publication and public discovery gates remain outside this feature release. [Decision register](M2-DECISION-REGISTER.md)

## M2.4 execution intake

The publication feature uses `codex/m2.4-publication` based on the verified M2.3 release. Work proceeds with G01 vectors, disposable receipt and security fixtures, and an isolated disabled HTTP adapter. The migration allocation and publication performance budgets are release dependencies. [M2.4 acceptance record](M2.4-ACCEPTANCE.md)

## 2026-12-01 · M2.4 final implementation

PO-20 allocates V23 to Agent A after the reviewed database necessity finding. PO-21 fixes the publication size and serialization bounds. PO-22 fixes the performance budgets for four workloads. Agent B owns Java, T16 and application security evidence. Installed acceptance and conditional feature release follow integration. G02 remains gated and PO-13 remains deferred. [Approval record](M2-DECISION-REGISTER.md#1-december-2026--po-20-through-po-22)

## 2026-12-01 M2.5 implementation

PO-23 through PO-26 resolve sample-free DTO fields, original text, query semantics and public read limits. V24 belongs to Agent A. SQL/DTO implementation is isolated from M3 route activation. The exact PostgreSQL ACL and snapshot tests, public wire workloads and retained regressions govern feature acceptance. [Decisions](M2-DECISION-REGISTER.md#m25-approval--1-december-2026) · [Frozen handoff](M2.5-PROJECTION-HANDOFF.md)

## Forensic remediation checkpoint

M2.5 remains at its acceptance gate. The public workload failure, protected PO-19 check and V24 bootstrap decision are active release dependencies. PO-13 and TECH-06 remain deferred. [Gate matrix](M2.5-ACCEPTANCE.md)

## Final M2.5 environment verification

The final WSL PostgreSQL 17.12 integration completed the fresh and populated V23 upgrade database checks, PO-26 in both histories, and the protected backend regressions. The final browser and independent release evidence remains in the gate matrix. PO-13 and TECH-06 remain deferred. [M2.5 gates](M2.5-ACCEPTANCE.md)

## M2.6 staff frontend

The Product Owner authorized the staff workspace, Catalog hierarchy, Reading and Exercise draft editors, and exact publication receipt recovery against existing staff APIs. The demo uses a separate loopback fixture. Production provisioning remains gated by G02. Acceptance and feature release are governed by the M2.6 gate matrix. [Plan](M2.6-IMPLEMENTATION-PLAN.md) · [Acceptance](M2.6-ACCEPTANCE-REPORT.md)

## M2.8 integrated acceptance

Use accepted M2.7 as the parent and verify the full Staff-to-Student lifecycle on one disposable database per PostgreSQL history. Rerun PO-09, PO-10, PO-19, PO-22 and PO-26 with their existing workloads and budgets. Require current M1, Frontend and Edge regressions, manual accessibility, independent security review and exact migration integrity before the dedicated feature branch can release. Production routes, provisioning and public discovery remain separately gated. [M2.8 readiness audit](M2.8-READINESS-AUDIT.md)

The M2.8 feature gates passed on 2026-12-03, including fresh and populated V23 upgrade histories. Production dependency disposition and activation remain open. [M2.8 acceptance](M2.8-ACCEPTANCE-REPORT.md)

## M2.9 production readiness

The Product Owner authorized dependency remediation, security and environment verification, isolated PostgreSQL 17.12 recovery, observability and infrastructure planning, CI/staging preparation and operational runbooks. The release depends on the current thirteen-gate matrix. Target provisioning and activation require the separate G02 authorization. [M2.9 audit](M2.9-READINESS-AUDIT.md) · [Gate matrix](M2.9-ACCEPTANCE-REPORT.md)

M2.9 selected and qualified Spring Boot 4.1.3. The feature package includes the compatible platform changes, offline CI preparation and tested operational evidence. Hosted staging, production credentials, target operating policies and G02 remain separate. [Final qualification](M2.9-ACCEPTANCE-REPORT.md#boot-413-qualification)
