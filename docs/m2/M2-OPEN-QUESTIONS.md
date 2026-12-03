# M2 remaining technical gates

M2 Design v1.2 · 2026-11-27. Product Owner decisions and release authorization recorded. See the [sign-off package](M2-DESIGN-SIGNOFF.md) and [Decision Register](M2-DECISION-REGISTER.md).

## Approved decisions with implementation verification

- F03: Approved receipt-only publication reconciliation. T16 verifies primary routing, concealment, same-intent replay and the UNKNOWN boundary at M2.4/M2.6. [Outcome contract](M2-ARCHITECTURE.md#publication-outcome-and-replay)
- F04: Approved scoped staff-reader fence privilege contract. T08/T11 verify effective grants, fence order and full materialization before first protected GET acceptance at M2.1/M2.2. [Privilege and transaction contract](M2-SECURITY-DESIGN.md#protected-staff-read-boundary)
- F05: The paragraph UUID contract is specified. Atomic reorder and Evidence serialization remain implementation verification in [T14](M2-TEST-PLAN.md#targeted-acceptance-contracts).

## Remaining technical gates

| ID | Decision required | Responsible | Latest gate | Acceptance and safe progress |
| --- | --- | --- | --- | --- |
| G01 | Version the canonical publication encoder and digest. Define fields, ordering, byte representation, absence/normalization, and compatibility with older committed receipts. Retain receipts through M2; non-identity TECH-12 gates disposal policy. | Backend lead with database reviewer | Before M2.4 implementation of publish/replay | Fixed cross-layer vectors give the same digest for equivalent sorted bundles, different digests for changed intent and compatible replay after encoder upgrades. Independently authorized catalog/draft work may proceed. |
| G02 | Name environment-specific provisioning principal lifecycle, bootstrap, authenticated grantor mapping, rotation and recovery, with audit responsibilities. | Deployment owner with security/database lead | Before real grant provisioning, including the first staff-route acceptance in M2.1 or M2.2 | T11/T17 verify mappings from session_user, fail closed for invalid mappings, no self grant or role assumption, correct atomic audit/revision and tested recovery/rotation. After separate M2 authorization, isolated schema/DTO work can proceed. Real grant provisioning and staff acceptance wait. |
| G03 | Set the aggregate graph/bundle size and cardinality caps before locks, and bounded query, lock and transaction budgets. Bound expensive search/count/page depth and test representative access paths. | Backend and database leads | Before implementing each affected path: staff catalog queries M2.1, graph edits M2.2–M2.3, publication M2.4 and public fixtures M2.5 | Boundary tests reject cap+1 without mutation, prove lock/query/transaction bounds under contention, and use measured fixture plans and times. Unaffected authorized work may proceed. M2.8 verifies the final budgets. |

## Later activation gates

M3 separately approves public discovery and TECH-06 sample policy. TECH-07 feedback, TECH-09 scoring/expiry, TECH-11 integrations and non-identity TECH-12 remain gated. The M4 expiry-worker gate remains open. No activation in M2.

The Product Owner authorized implementation after the documentation release is verified. The open technical gates above remain in force. Previously closed M1 decisions and v1.6 remain unchanged.

## 2026-11-27 scope clarification

[PO-07 and PO-08](M2-DECISION-REGISTER.md#2026-11-27-implementation-scope-approvals) confirm M2.2 backend Passage authoring and Passage-to-Lesson placement, M2.3 Exercise/Evidence, and M2.6 staff editors. V18 stays reserved and unimplemented in M2.2. The placement contract uses the existing Catalog ReadingLesson identity and requires an approved forward-only migration order.

## 2026-11-27 G03 evidence still required

PO-09 closes the normal HTTP threshold decision at p95 ≤ 100 ms and p99 ≤ 200 ms. PO-10 closes the Catalog saturation policy decision at fail-fast HTTP 503 with no protected SQL on rejection. G03 implementation verification remains open. Report HTTP route, data size, workload mix and concurrency, sample count, p95/p99, status counts, checkout and transaction timing, and security invariants. In a separate saturation run prove bounded admission, no accumulating queue, no SQL for rejected work, and success after release. Treat Reading workload and graph bounds as their own acceptance evidence. [Approved decisions](M2-DECISION-REGISTER.md#2026-11-27-performance-and-overload-approvals)

## Final integrated G03 disposition

Measured Catalog and Reading workloads meet PO-09 at the documented fixture sizes, and Catalog rejected the measured overload before acquiring a connection. The Catalog release workload envelope remains open because a 40,005-course diagnostic exceeded PO-09. Reading still needs explicit aggregate paragraph/translation cardinality limits and cap-plus-one proof, response/workload envelope evidence and create/clone/preview performance coverage. Those operations were covered functionally. Keep routes disabled pending the applicable decisions and verification. G02 remains a separate production-provisioning gate.

PO-11 now resolves the Catalog workload selection at 20,000 Courses, 24 Levels per Course and 256 Lessons per Level, with pools of three readers and two writers. The 40,005-Course outlier remains diagnostic evidence outside the initial envelope. PO-12 authorizes release after verification. The Reading aggregate cardinality disposition remains separate. G01 and G02 stay open. Exercise/Evidence persistence remains M2.3, with V18 and V19 reserved.

## Reading operational cardinality disposition

The initial staff authoring envelope is 32 paragraphs per draft and two translations per paragraph. The HTTP authoring input checks both counts before the database graph mutation and retains the existing byte limits. V17.3 remains byte-identical, so these counts are application and operational limits. They do not alter database constraints or exact historical edition visibility. Before activating authoring with imported or restored data, verify that eligible frozen clone sources fit the same graph envelope. Preserve historical sources outside the envelope and require an explicit scope decision before making them eligible for cloning. Publication and production provisioning remain gated.

Initial feature G03 verification is complete for the PO-11 Catalog envelope and the documented Reading HTTP graph envelope. Broader operating profiles require remeasurement. Imported frozen clone sources require the graph inventory before activation. G01 and G02 remain open and public discovery remains M3. The feature release does not authorize them.

## M2.3 verification and release

**PO-19 · APPROVED · Option A.** Maximum Exercise PUT at 512 KiB uses 220/300 ms p95/p99. Fresh and upgrade both passed 120 measured requests at concurrency two with zero failures. V22 is the feature implementation. Other HTTP budgets and PO-10 passed at their existing limits. PO-18 experiment verdicts below record their original thresholds. [Decision register](M2-DECISION-REGISTER.md) · [Acceptance matrix](M2.3-ACCEPTANCE.md#final-po-19-acceptance-matrix)

- **PO-13 · DEFERRED under PO-17.** Legacy frozen Reading imports are outside M2.3 acceptance. Exact-edition pinning and Evidence validation still require isolated Passage fixture data.

The 30 November remediation search checked local import-related filenames, all local Git refs and history, GitHub issues for `import manifest`, and default-branch code for `PO-13`. It located no authoritative source, read-only principal or exact-edition mapping. Snapshot SHA-256, cardinality and invalid-reference results remain unavailable.

The final intake repeated the local search and checked project GitHub issues and code for frozen import references and a Passage edition manifest. No authoritative source surfaced. The Product Owner approved deferral in PO-17.

### Deferred PO-13 inventory

Before legacy imports resume, the Integration Owner must identify the authoritative custodian and obtain read-only access or a verifiable export. Capture a transactionally consistent PostgreSQL snapshot, record its SHA-256, and generate a manifest that maps every imported graph to its exact frozen Passage edition and paragraph identities. Assess paragraph and translation cardinality, duplicate identities and invalid references before any import or transformation. The work item remains deferred.
- **PO-14 · OPEN.** Measure Exercise HTTP at the approved graph limits. Record Evidence fan-out as a separate observation. The four-per-question and 200-per-edition shapes are benchmark proposals and do not authorize rejection at either threshold.
- **PO-18 · APPROVED · Option B.** Maximum Exercise PUT at 512 KiB and Passage list GET have p95/p99 limits of 150/250 ms. Normal Exercise PUT remains 100/200 ms. Earlier benchmark verdicts are retained with the budget that applied at the time. Final HTTP evidence is required on the integrated V22 candidate. Catalog PO-09/PO-10 and the other Reading budgets remain in force.
- **M2.3 maximum Exercise PUT · FAIL.** The revised gate did not pass on unchanged V22. Fresh returned HTTP 503 during the corrected run and upgrade exceeded p95. Profiling places the largest costs within PostgreSQL graph replacement and projection. A forward-only routine change would require a separate Product Owner allocation. [Final performance evidence](M2.3-PERFORMANCE-REPORT.md#corrected-po-18-measurements)
- **M2.3 database remediation · OPEN.** The current V22 control reproduced the p95 failure on both histories. The single-pass validator and set-based projection passed their respective fixture equivalence checks and failed end-to-end maximum PUT. The conditional V23 validator proposal did not qualify. [Database remediation report](M2.3-DATABASE-ROOT-CAUSE.md)
- **PO-15 · IMPLEMENTATION AUTHORIZED.** V20 is owned by Agent B. V21 and V22 are owned by Agent A and the Integration Owner. The PO-18 execution directive authorizes the feature-branch push once every mandatory gate passes. G01, G02, publication and dependent milestones remain gated.
- **Security diff scan · BLOCKED.** Codex Security's diff-scan preflight returned `Review changes requires a non-bare Git worktree with a resolvable HEAD` for this checkout. Shell Git resolves `c58bc782b4d303294b7552d9d1f7c6b40d04e00b`. The independent manual review and fixes have been recorded, while a final scan of the eventual candidate remains unverified. Daybreak access is not granted for the connected account.

## M2.4 publication gates

- **G01.** Version 1 Java and PostgreSQL encoders match the same 12 byte and SHA-256 vectors. Release verification still needs the installed publication and scoped replay paths. [Encoding specification](M2.4-G01-INTENT.md)
- **G02.** Production privilege provisioning remains gated.
- **G03.** Publication, bundle, withdrawal, history and reconciliation need measured endpoint and contention evidence. Existing per-graph and per-query decisions apply where applicable. PO-21 set the aggregate/cardinality bounds and PO-22 set four endpoint budgets. Exact installed measurements and contention and overload evidence remain open.
- **Migration allocation.** The Integration Owner allocated `V23__content_publication.sql` to Agent A on 1 December 2026 under PO-20, after confirming V22 cannot provide the receipt and guarded database contracts. Its scope is receipt storage, typed audit linkage, guarded pointer operations and exact reader projections. V18 and V19 remain reserved.
- **PO-13.** Deferred. Imported frozen Reading inventory remains outside this feature.

- **M2.4 freeze validation.** New Passage freezes enforce the accepted Reading draft cardinalities. PO-13 remains deferred. PO-21 bounds the installed M2 authoring graph in the accepted M2 field registry. TECH-09 remains gated and owns the complete v1.6 §7.1 grading representation, including Evidence excerpt bytes and pinned normalized variants. No grading or learner contract is introduced. [Performance report](M2.4-PERFORMANCE-REPORT.md)
- **M2.4 protected history and admission.** Set the G03 bounds after measuring high-retention exact counts, full-size bundles and contention. Verify overload recovery. The T08/T11 reader/revoke ordering and exact fence-grant failure tests passed on both disposable histories. Repeat them and complete the full privilege regression on the installed candidate. [Independent review](M2.4-SECURITY-REVIEW.md)

- **M2.4 T16 response loss and reconciliation.** Installed HTTP T16 passed for early and late TCP disconnect, uncertainty, rollback, original UUID retry and concealment. Reload behavior is exercised by a test client. The staff browser dialog remains deferred to M2.6. [Installed checks](M2.4-ACCEPTANCE.md#po-20-through-po-22-installed-implementation)

## M2.5 current gate reconciliation

- **G01 · CLOSED** for the accepted V23 encoder and durable replay. The latest installed M2.4 evidence supersedes earlier notes.
- **G02 · OPEN** for any real provisioning. The M2.5 candidate binds the public reader and no-login owner in disposable setup. Product Owner confirmation of that bootstrap/Flyway split is pending because the migration runner is NOCREATEROLE.
- **G03 · approved envelope, acceptance pending.** PO-26 fixes budgets and capacity. Proof requires each independent public history, fail-fast saturation and separate recovery.
- **TECH-06 · DEFERRED.** Sample membership and sample output are absent from M2.5.
- **PO-13 · DEFERRED.** No imported content inventory or migration.

## Forensic remediation checkpoint

PO-26 requires successful measurements on both independent histories. The original connection-loss cause remains open because neither forensic baseline reproduced the disconnect. PO-19 and the Product Owner decision on V24 bootstrap remain release blockers. [Gate matrix](M2.5-ACCEPTANCE.md)

## Final M2.5 authorization update

The Product Owner approved the isolated V24 owner/bootstrap split on 2026-12-01. G02 remains open for real provisioning. Completion requires the final installed privilege and integration evidence. [Decision](M2-DECISION-REGISTER.md#2026-12-01-product-owner-decision-on-the-v24-isolated-bootstrap)

## M2.9 operational decisions

- **Closed for M2.9 feature scope.** Boot 4.1.3 was selected and qualified without Enterprise entitlement. Track the vendor's later removal of Jackson 2 compatibility before the next upgrade that requires Jackson 3. [Dependency report](M2.9-DEPENDENCY-REPORT.md#selected-qualification-candidate)
- Identify the staging owner, approved private topology and secret custodian. Approve backup retention, RPO and RTO using the isolated recovery results. Select monitoring consumers and on-call responsibilities. [Infrastructure](M2.9-INFRASTRUCTURE-READINESS.md) · [Database operations](M2.9-DATABASE-OPERATIONS.md) · [Observability](M2.9-OBSERVABILITY-PLAN.md)
- G02 remains open for production. PO-13 and TECH-06 remain deferred under their existing authority.
