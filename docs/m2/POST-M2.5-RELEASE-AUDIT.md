# BASE IELTS post-M2.5 release audit

Audit date 2026-12-01, Asia/Saigon. Scope is repository and retained test evidence at accepted commit `6694d209ffe6e1a7c42cdeb13dd59820a5eb710e`. **Ready to plan M2.6 for Product Owner review.** The feature release is verified. Production readiness is blocked by environment-specific provisioning and operational evidence. Independent reviews and the reconciliation appear below.

## 1. Repository identity and Git verification

Canonical worktree `C:/Users/Phuc/.codex/worktrees/m25-public-integration/BASE-IELTS`. Repository `hphuc032/BASE-IELTS` with fetch and push remote `https://github.com/hphuc032/BASE-IELTS.git`. The root [AGENTS.md](../../AGENTS.md), [README](../../README.md), [M1 progress](../MILESTONE-1-PROGRESS.md), [authority record](../DOCUMENT-AUTHORITY.md), and M2 design, ownership, test and release documents govern this audit. A repository instruction search found the root AGENTS and no nested AGENTS or RULEMULTIAGENT file in scope. The root instruction and README describe an M1-era starting scope. Later explicit M2 approvals and feature acceptance establish current scope.

| Check executed | Result before adding the audit documents |
| --- | --- |
| `git status --short --branch`, `git status --porcelain=v1 -uall` | `## codex/m2.5-public-projection...origin/codex/m2.5-public-projection`. Porcelain empty. |
| `git branch --show-current`, `git rev-parse HEAD`, `git log -1 --oneline` | `codex/m2.5-public-projection`, `6694d209ffe6e1a7c42cdeb13dd59820a5eb710e`, `6694d20 feat(content): release M2.5 public projection foundation`. |
| `git remote -v`, `git branch -vv` | Verified origin for both directions. M2.5 tracks the corresponding remote branch. Local main and M2.4 track matching remotes. Owner and agent worktree refs retain earlier baselines. |
| `git fetch origin`, `git show-ref` | Exit 0, matching tracking refs. Fetch refreshed Git metadata only. `refs/codex/*` are tool snapshot/capture refs. |
| `git ls-remote --heads origin` with the three exact release refs | M2.5 `6694d209ffe6e1a7c42cdeb13dd59820a5eb710e`, M2.4 `12f136aa51e04f35ee413ee3c470369c8ff624ea`, main `35bd9b95e2d99098f8ed9477a7ed79d4763ad4f3`. |
| `git diff`, `git diff --cached`, `git rev-list --left-right --count HEAD...origin/codex/m2.5-public-projection` | Both diffs empty and divergence 0/0. No unexplained change or extra commit on the audited branch. |

History is linear from the accepted Catalog/Reading checkpoint through Exercise, Publication and Public Projection. Main stops at M2 design sign-off and predates those feature commits. Historical local branch names and agent worktrees are not release refs. The intended end state is the same HEAD, an empty index and exactly these three untracked audit reports in the canonical checkout. No build, browser, database connection or migration was initiated by this audit. Git SHA and run evidence do not establish the state of an external production environment.

## 2. Source inventory

| Area | Actual location | Current implementation | Evidence |
| --- | --- | --- | --- |
| Backend and build | `backend/pom.xml`, `backend/.mvn`, `backend/src/main/java/com/baseielts/platform` | Java 21, Maven Wrapper 3.9.11, Spring Boot 3.5.16, MVC, Security, Actuator, JPA schema validation plus JDBC/Flyway routines. | [POM](../../backend/pom.xml) · [Wrapper pin](../../backend/.mvn/wrapper/maven-wrapper.properties) |
| Identity and staff | `backend/src/main/java/com/baseielts/platform/identity`, `config`, `content` | M1 session/CSRF, dev/test verification and admin CLI. Separate conditional Catalog, Reading, Exercise and Publication controllers and fence-aware DB boundaries. | [Security chain](../../backend/src/main/java/com/baseielts/platform/config/SecurityConfiguration.java) · [Staff seam](../../backend/src/main/java/com/baseielts/platform/identity/StaffAuthentication.java) |
| Public projection | `backend/src/main/java/com/baseielts/platform/content/publicprojection`, `backend/src/test/java/.../PublicProjectionFixtureHttp.java` | Projector, strict DTO decoder and bounded pool. HTTP transport is an isolated test servlet. | [Projection contract](M2.5-PROJECTION-HANDOFF.md) · [Default-disabled verification](../../backend/src/test/java/com/baseielts/platform/content/publicprojection/PublicProjectionDisabledTest.java) |
| Persistence | `backend/src/main/resources/db/migration` | PostgreSQL 17.12, 25 installed versions including V17 subversions. Identity, Catalog, Reading, Exercise/Evidence, Publication and public projection schemas. | [Ownership ledger](M2.1-MIGRATION-OWNERSHIP.md) · [V24](../../backend/src/main/resources/db/migration/V24__public_projection_contract.sql) |
| Backend tests | `backend/src/test/java`, `backend/src/test/postgresql`, `backend/src/test/resources` | JUnit/Surefire, real fixture PostgreSQL and HTTP; SQL grants, failure, upgrade and load fixtures. | [Test plan](M2-TEST-PLAN.md) · [Fixture runner](../../scripts/test-m25-public-projection.ps1) |
| Frontend | `frontend/src/app`, `frontend/public`, lockfile and configs | Next.js 16.4.6, React 19.2.7, TypeScript 5.9.3, Tailwind 4.1.18, ESLint 9.39.5, npm/Node 24 workflow. Same-origin API rewrite. | [Package](../../frontend/package.json) · [Lockfile](../../frontend/package-lock.json) · [Next config](../../frontend/next.config.ts) |
| Browser acceptance | `frontend/tests`, `frontend/playwright.config.ts` | Playwright 1.61.1 using Edge and an isolated HTTPS fixture. | [Config](../../frontend/playwright.config.ts) · [Identity tests](../../frontend/tests/identity.spec.ts) |
| Environment and scripts | `compose.yaml`, `.env.example`, `application*.yaml`, `scripts/` | Loopback development PostgreSQL with pinned image, named volume and health check; separate dev bootstrap/migrator/runtime. PowerShell fixture launchers, including guarded WSL support. | [Compose](../../compose.yaml) · [Environment template](../../.env.example) · [Runtime defaults](../../backend/src/main/resources/application.yaml) · [Development migration profile](../../backend/src/main/resources/application-dev.yaml) |
| CI and deployment | Tracked repository root and `scripts/` | Local verification commands and fixture ingress. Git tree contains no tracked CI workflow directory, deployment containerfile, production ingress manifest or pipeline. | [Local workflow](../../README.md) · [Fixture ingress](../../frontend/tests/acceptance-ingress.mjs) |
| Authority and evidence | `docs/`, `docs/m2/`, ignored local test and receipt logs | E-03 architecture authority, M2 Design v1.2 and owner decisions, released milestone evidence, separate local run artifacts. | [Authority](../DOCUMENT-AUTHORITY.md#current-approved-architecture-and-separate-implementation-authorization) · [Sign-off](M2-DESIGN-SIGNOFF.md) · [Final gate matrix](M2.5-ACCEPTANCE.md) |

The repository workflows are `backend/mvnw.cmd -B -f backend/pom.xml verify`, locked frontend `npm ci`, lint, TypeScript and build, plus named fixture launchers for installed SQL, performance and browser flows. Start with the relevant fixture and authorization requirements. These commands were inspected and were not rerun here.

## 3. Migration integrity and M1/v1.6

Independently hashed each raw file and HEAD blob and recomputed the signed Flyway CRC32 over logical line bytes. Compared the 24 previous raw/Git digests and checksums with the accepted handoff and M2.4 Git blobs. V24 matches raw and Git SHA-256 and is pinned `-text` in .gitattributes. The list below is numeric Flyway order. V18 and V19 are reserved. V25 is unallocated. Retained PostgreSQL 17.12 evidence covers fresh install, populated V23 upgrade, validation and no-op reruns. The Agent A upgrade test separately proved rollback of a disposable SQLSTATE 22012 fault before applying the exact V24 bytes. [Database handoff](M2.5-AGENT-A-DATABASE-HANDOFF.md) · [Final acceptance](M2.5-ACCEPTANCE-REPORT.md#final-independent-postgresql-verification)

| Exact migration filename | Raw SHA-256 | Git blob SHA-256 | Flyway CRC32 |
| --- | --- | --- | ---: |
| `V1__identity_schema.sql` | `5c2de66c45b6d6dd1274e5c499afd417588ccc5121f5d171fe6ddf12c0ed991b` | `88c87ad24ee11fead027586bfcbe5f5e203412462c5eec126ea7fcf79ef93acc` | 163797691 |
| `V2__account_fencing.sql` | `22b64d1bbadd5be676329d76b287906d1053695beed84d247dfd1a57466e4e2e` | `2718b144f619dc984b61eafb96121237ceb756ddf1f9dc65d89fba871db954bc` | -1732981579 |
| `V3__verification_routines.sql` | `06292bd6612d5d20581a9bd73c6bb9302164987907a893a1291ea8d8a6ab4b3b` | `ef077b880b44c3b03ab8110d7828f689eca6f441cb310ba48ebe4c5e07991c83` | 1993754834 |
| `V4__login_and_profile_routines.sql` | `53f898d154caeb791cc1db3dcbf1fa18cc2173b851828976bb777a6851de91ba` | `2b5b87eac9ec261233e0a49a39ac1d16e3591fd12a1db9d2b02e73917f2bfa8d` | -1801631601 |
| `V5__verification_retention.sql` | `df89d107b8e740995ddf975cb94810c79791413172a154e75114b8953e1f11ea` | `40be8a2d6034731249efc4507cbfd8ac349b482b5d5b192d92d5096b3bc5378d` | -1279815290 |
| `V6__governance_denial_audit.sql` | `8997d24bca76d0b840f6bbe6885bf8a9f5b32eb8aa690e8a0bf6fb9cdcb0043f` | `ae62896d53862e54c2ef87898ede34a757712f64f4671e7c7e564cce43ee1b9d` | -886709519 |
| `V7__admin_bootstrap_and_approval_cancellation.sql` | `29dfa266fd9f38b0936322bf20c5c5f25dc84ba6a29e61135020dd6ef5849e2d` | `62d5f2ec0193cf80a2682c53f7819c58285bcadb41fc2f9f1be60d1a0fc7f563` | -1783085774 |
| `V8__identity_lifecycle.sql` | `1aa50a9c9a452f30d4475586af6e1144f9e1b833e71bf2c7981a0fc2abd4ef81` | `e172e2e7e9ab684e1b9fe10f9c54902f0b1811478f06bdc1ac0fccae9e400b4f` | -570006040 |
| `V9__separate_approver_scope.sql` | `9daec246342b78ebd6c3c708acb7485d90f11f43cd8d98509f2eb81026557627` | `67baa9e7d7024ab75cef760d3a9e9d520a1a6bf5573e3d67b93b4398a02bd860` | -284914247 |
| `V10__idempotent_profile_display_name.sql` | `da8ae330c3c90f519f80c4291b29ad7f301723af0f2b254a0519515a1cd9de0c` | `a4dc1b1b20a8e56e29a8fb14d811342daf8b6f8527fe3b2b2be84a186053584a` | -450877184 |
| `V11__management_reconciliation.sql` | `3b03e299c05566de8d431666d11f478d3657d92ca4628e0e277bfb03a5fe696a` | `5d3c907c7b44e2c80c1933c856dee5a87b93dbbe5cbf663a92a05656793a0399` | 2147179451 |
| `V12__recovery_expiry_outcome.sql` | `7b3a57ef24c022b11e5385ba94a2f0166a0e87a0e8383abcc162fba23024e5d7` | `04a4637ef50bbbecd20a4313063c288766be2bb645ac119436eb10d542108049` | -616686050 |
| `V13__content_catalog_schema.sql` | `cc10d478eab70ed1d3b3d3205ce221efa575b1274f1cc7941d2850c5b7401c25` | `2b4807eba222c4b070f8601a7a4cbb574def651c422516bbdbc41a576192f078` | -1101706893 |
| `V14__catalog_authority_and_audit_storage.sql` | `0445872bfd3b5c2ca5c7b99517f8c2cf96f493ae2ddf8e1a0f6deee9347b81e6` | `645f97b4bd04fc6667cb7dd0f4bf2e3d0a0f41c3df5aa162e846156d7db8b3dd` | -542092545 |
| `V15__reading_passage_storage.sql` | `4c11a0dac147c48cf64e9a1d77de64be21fe686b828fe6eeb9551cf1c8d3f714` | `2099d85e5a090bba3a81bcdcb836f2b7ceb032bc35668aa0d07529e286ffa3df` | -570604612 |
| `V16__staff_catalog_routines.sql` | `2e488fc22aba5df1af34fb73de0118d46e155d0fd4bd90a85f0f4b0a12810c81` | same | 957144442 |
| `V17__catalog_point_lookups.sql` | `e76b48517190d1e8e76d5bf83e429ab62f16b279245cf7986c920c1511a8445c` | same | -1839450935 |
| `V17_1__catalog_parent_lookups.sql` | `ca40cc120dfb8a157638e702c2bf5c10bc54b9e67742fd268c3e04398fd66945` | same | -849333919 |
| `V17_2__reading_lesson_placement.sql` | `72cae4c69f59638be913a3b85152a52ad0af0cfcd750160a6d1fce1a74b609e4` | same | 596848059 |
| `V17_3__reading_staff_authoring.sql` | `2d32eafaf4a7889c8d1add753e9f24224296295606be0b8dcf056667575c31e1` | same | -574889560 |
| `V20__reading_exercise_storage.sql` | `0fdc0e6fcdf98c2cefa980a32c54b8aaa348fdbf7e322161f94dd88cd828bbca` | same | -2093780442 |
| `V21__exercise_audit_and_passage_evidence.sql` | `1ffbc93418571eeeeba2167c57391ee24be3973340d5e0964b05dc97705e5d9b` | same | 1011605651 |
| `V22__exercise_staff_authoring.sql` | `2dcc012ec23a682330c27a6621d3f2852dda40f720fe2c0557bba804aeb8471c` | same | -1743238524 |
| `V23__content_publication.sql` | `7597a97c5147068c14606e9e3779f1f43111a9e1b4556051c00bcc5490e32cfd` | same | -2017238199 |
| `V24__public_projection_contract.sql` | `a6bddea80ff31983bbd7942128fc08d99c7beb9fc459a16f8c77f63fb04ec314` | same | 2117271771 |

| Allocation | Object and ownership summary |
| --- | --- |
| V1–V12 · M1 | Identity users/roles, governance/audit, credential and retention/reconciliation routines and nonmutating account fence. M1 blobs match original accepted M1 commit `a21337d2f447a6aaa13ce4c32f121230adaa8ea0`. |
| V13–V14, V16 · Catalog | Catalog hierarchy, capability and typed audit, scoped `catalog_staff` routines. V17 and V17.1 are Integration Owner/Catalog corrections for point and parent queries. |
| V15, V17.3 · Reading | Passage root, exact edition/paragraph/translation storage and scoped `reading_staff` operations. V17.2 is Integration Owner placement linking exact Catalog ReadingLesson identity. |
| V20 · Agent B, V21–V22 · Agent A/Integration Owner | Exercise graph and Evidence composite FKs, typed Exercise audit/shared Passage deletion arbitration, scoped `exercise_staff` authoring. |
| V23 · Agent A, integration by Integration Owner | `content_publication.receipts`, `receipt_members`, canonical intent and receipt guards, `content_publisher`/ `publication_staff` operations. |
| V24 · Agent A | `public_projection`, four security-invoker views and ten effective scoped reader signatures after the separately approved fixture setup. No migration-side reader role provisioning. |

E-03 v1.6 HEAD blob SHA-256 `9a7e1e0812c8c26b8828e627289f183a1a9103955bd408a9ab7a76b8a1bff602` and manifest blob `5f7c77d55a6bacd81159a8463abc239a1a59452811081ee697f03a6f78bbd425` match original M1. Windows raw CRLF architecture hash `4974586a875f891608481537cfaca70e8a4089e0cae9f9f648c247d44a71ec34` and manifest raw hash `534f34e3e5b237faf8367c0abb76314b3a899033ce8654740cd46ef13a73cf92` normalize to those Git bytes. V1–V12 and M1 acceptance report match the original base. M2 historically extended `AuthenticationService.authorizedStaff`, added `StaffAuthentication`, and expanded the identity fixture test/launcher and local bootstrap wiring. The M2.5 commit itself adds no change to those inherited identity paths or the frontend. The M1 regression is supported by recorded real fixture results and G02 is separate. [Authority](../DOCUMENT-AUTHORITY.md#current-approved-architecture-and-separate-implementation-authorization) · [M1 acceptance](../MILESTONE-1-ACCEPTANCE-REPORT.md)

## 4. Milestone acceptance history

All five rows below are implemented in their stated **backend/fixture scope**, functionally verified at the accepted scope, Product Owner-authorized for their stated checkpoint, and feature released. None of those checkpoints is in current main ancestry. Git and retained acceptance support feature release only. Repository evidence provides no production deployment attestation.

| Milestone and accepted commit | Scope | Main accepted tests | Outstanding conditions |
| --- | --- | --- | --- |
| M2.1 · `c58bc782b4d303294b7552d9d1f7c6b40d04e00b` | Catalog, course/level/lesson navigation and guarded staff CRUD. Earlier intake `860fbea…` is a source branch. | PO-11 declared 20,000-course envelope, PO-10 overload, F04 effective grants, CAS and audit; jointly 62 verified PostgreSQL executions. | Staff UI M2.6 and real provisioning G02; larger workload separately measurable. |
| M2.2 · same combined `c58bc782b4d303294b7552d9d1f7c6b40d04e00b` | Canonical Passage versions, paragraph identity/translation, placement and exact-edition staff views. Earlier `483b9d0…` is an agent input. | Fresh, V15 and V17.2 upgrades; 32-paragraph/two-translation HTTP bounds, over-limit rollback, placement race and privacy. | Editor UI M2.6; PO-13 legacy inventory deferred; create/clone/preview earlier verified functionally, production-shaped measurements separate. |
| M2.3 · `4d3353fb3bc386f185e4f1d1a892c5e5c093a63a` | Exercise/Evidence, typed marking, separate preview, exact Passage pinning and atomic CAS. | V22 fresh and V17.3 upgrade, bridge and Unicode/bounds, PO-19 512 KiB/normal HTTP, M1/Edge. | G02 and PO-13; staff UI M2.6, grading and learner work later. |
| M2.4 · `12f136aa51e04f35ee413ee3c470369c8ff624ea` | V23 publish/withdraw/archive and durable actor-scoped receipt and history. | Fresh and populated V22 upgrade, G01 cross-layer encoder, PO-21/22, T16 lost response and replay, T18 contention; preserved regressions. | Staff browser reconciliation M2.6; operational G02 and target envelopes. |
| M2.5 · `6694d209ffe6e1a7c42cdeb13dd59820a5eb710e` | Fixture-only, sample-free public projection, no frontend discovery or deployed reader. | V24 fresh/populated V23 upgrade, exact ACLs, 56 PO-26 series, 6,720 expected requests, overload/recovery, protected PO-19, genuine PENDING Edge plus all M1 regressions. | M2.7 public UI contract; M3 live activation separately approved; TECH-06 and PO-13 stay deferred; production operational evidence. |

[Combined M2.1/M2.2](M2.1-M2.2-ACCEPTANCE.md) · [Catalog history](M2.1-ACCEPTANCE-REPORT.md) · [Reading history](M2.2-ACCEPTANCE-REPORT.md) · [Exercise acceptance](M2.3-ACCEPTANCE-REPORT.md) · [Publication acceptance](M2.4-ACCEPTANCE-REPORT.md) · [Projection acceptance](M2.5-ACCEPTANCE.md)

## 5. Documentation consistency and decision status

| Document | Current status | Conflicts or chronological qualification | Required follow-up |
| --- | --- | --- | --- |
| [README](../../README.md), [AGENTS](../../AGENTS.md) and [Authority](../DOCUMENT-AUTHORITY.md) | Local build and safety rules remain useful; E-03 and prior explicit decisions anchor authority. | Identity-only status and some M0/M1 pending wording precede later M1 and M2 approvals. | Add a current-status pointer in a separately authorized documentation change; retain historical evidence. |
| [Decision Register](M2-DECISION-REGISTER.md) | P01–P06 and approved F03/F04, PO-07/08 sequencing, PO-11/12, PO-17–26 and 2026-12-01 disposable bootstrap control their recorded scopes. | The earlier pending V24 split is superseded solely for the fixture roles by the explicit later approval. | Keep deployment scope under G02 and M3 activation under P05. |
| [Open Questions](M2-OPEN-QUESTIONS.md) | G02 operational; G03 locally closed for approved envelopes and broader evidence open. | Earlier G01 and PO-26 pending paragraphs are historical. V23 installed cross-layer proofs meet the recorded feature G01 contract, and final M2.5 WSL verifies PO-26. F03 browser UI remains pending. | Label historical snapshots and track M2.6 and target-environment checks separately. |
| [Roadmap](M2-IMPLEMENTATION-ROADMAP.md) | M2.6 staff UX, M2.7 public contract fixture, M2.8 integrated acceptance, M3 live discovery. | Forensic PO-19/26 and browser evidence lines precede final accepted reruns. | Link to the current release and keep mobile, keyboard, CSRF and lost-response acceptance explicit. |
| [Progress](M2-IMPLEMENTATION-PROGRESS.md) | Final entry closes M2.5 feature checks. | Earlier M2.1/2, V22 and publication blocked entries were snapshots. | Keep failures as history and reference the final matrix. |
| [Migration Ownership](M2.1-MIGRATION-OWNERSHIP.md) | V23 allocated under PO-20, V24 scoped to Agent A, V18/V19 reserved and V25 unallocated. | V23 text-validation proposal was rejected; early V24 bootstrap pending is superseded by the final allocation/approval. | Preserve immutable history and reassess allocation only if a demonstrated schema gap appears. |
| [Integration Checkpoint](M2-INTEGRATION-CHECKPOINT.md) | Contains historical failures, final WSL evidence/manifest and approved boundary. | Earlier candidate baselines and pending/G03 statements are not current release status. | Keep stable Git and evidence anchors. |
| [M2.1 and M2.2 individual reports](M2.1-ACCEPTANCE-REPORT.md) · [Reading report](M2.2-ACCEPTANCE-REPORT.md) · [Combined acceptance](M2.1-M2.2-ACCEPTANCE.md) | Combined later record closes feature acceptance under PO-12. | Individual early blocked graph/cardinality wording predates PO-11 and final combined graph tests. Observed bounds are operational. | Retain latest scope and separately track legacy graph compatibility. |
| [M2.3 report](M2.3-ACCEPTANCE-REPORT.md) · [Status](M2.3-ACCEPTANCE-STATUS.md) · [Matrix](M2.3-ACCEPTANCE.md) | PO-19 and final accepted SHA govern. | PO-18 max graph failures are historical. V23 was unallocated at M2.3; the later M2.4 allocation is current. | Keep different budgets labeled and preserve failed measurements. |
| [M2.4 report](M2.4-ACCEPTANCE-REPORT.md) · [Matrix](M2.4-ACCEPTANCE.md) | Installed V23, G01 and T16/T18 verified. | Earlier fixture-only prototype and pending allocation wording precede the final install. | Close T16 staff **browser** evidence in M2.6; confirm target retention and G02. |
| [M2.5 report](M2.5-ACCEPTANCE-REPORT.md) · [Matrix](M2.5-ACCEPTANCE.md) · [Performance](M2.5-PERFORMANCE-REPORT.md) · [Security](M2.5-SECURITY-REVIEW.md) | Final WSL matrix and remote Git evidence support release. | Intake paragraph still describes uncommitted M2.4-based candidate and absent feature upstream. Old Docker results are historical and do not establish a root cause. Scoped Semgrep passed, SDK preflight produced no scan. | Retain diagnostic runs and distinguish target evidence, paired HTTP histories, scratch PENDING and the exact pushed SHA. |
| [M2.5 Agent A handoff](M2.5-AGENT-A-DATABASE-HANDOFF.md) · [Agent B handoff](M2.5-AGENT-B-APP-HANDOFF.md) · [Frozen cross-layer contract](M2.5-PROJECTION-HANDOFF.md) | Authoritative interface evidence with candidate hashes and explicit fixture scope. | Intermediate source and timing records differ from the final runner/evidence manifest. | Use exact final manifest when reproducing a release claim. |

Completed feature decisions include hierarchy and staff scope, version-preserving draft/placement semantics, F04 staff transactions, F03 receipt-only publication reconciliation, PO-21/22 publication limits and PO-23–26 public DTO/search/load limits. The latest bootstrap approval settles only the exact disposable roles. Approved but unimplemented contracts include M2.6 staff browser flows and M2.7 fixture UI. PO-13 remains deferred under PO-17 because authoritative import identity and compatibility evidence is missing. TECH-06 sample membership/output remains deferred. G02 deployment-role ownership, TECH-07 feedback, TECH-09 grading and M4 expiry worker, TECH-11 integration and non-identity TECH-12 retention decisions remain separate. Public activation requires M3 approval. The current audited scope supplies no approval to change these dispositions.

## 6. Exact skipped backend tests

The 42 local Surefire XML reports from each run reconstruct all 166 detected cases. `C` is the released clean verify with 97 passes/69 skips. `M` is the final M1 opt-in with 108 passes/58 skips. Both had zero failures/errors. The 58 are a subset of the 69; the 11 different outcomes are the nine verification methods, governance race and production-verification-disabled cases executed by M1 opt-in. All 69 unique methods below are environment-dependent **A**, and their other classifications appear per method.

**B** optional diagnostic, **C** related or exact coverage in separate authoritative release evidence, **D** exact method execution missing from final retained acceptance evidence, **F** relevant to the applicable production-like boundary requalification. **E** no method proven obsolete. The older MockMvc and JDBC diagnostics are possible consolidation candidates after a separately approved coverage review. An F marker maps a risk boundary to target-shaped testing and implies no permission to execute against production. Final retained logs show exact execution for 59 of these 69 methods. Four older diagnostics have final contract coverage via related tests. Six legacy methods lack exact final retained logs and do not overturn the accepted feature matrix. Skips in either original job remain skips.

Conditions below are written without the common `BASE_TEST_` prefix. XML captures the first gating reason; source annotations add method conditions. Full test IDs include the JUnit-rendered parameter suffix where present. Logs from the final protected Catalog/Reading, PO-19, Publication retry, Agent A, HTTP and M1 runs were matched to exact class counts and explicit method selectors. [Test plan](M2-TEST-PLAN.md) · [Final run evidence](M2.5-ACCEPTANCE-REPORT.md) · [Supplements and SDK scope](M2.5-SECURITY-REVIEW.md)

| Exact class | Exact method | Required gates | Skipped in | Command key | Other classification | Reason and release/production disposition |
| --- | --- | --- | --- | --- | --- | --- |
| `CatalogPostgresTest` | `freshDatabaseMigratesThroughV17_3AndEnforcesCatalogBoundary` | `CATALOG=true` | C, M | L | C/D | Legacy direct fixture method. Final Catalog and migration suites cover related behavior. |
| `CatalogPostgresTest` | `upgradeFromV15PreservesIdentityAndAddsStaffCatalogRoutines` | `CATALOG=true` | C, M | L | C/D | Legacy direct fixture method. Final Catalog and migration suites cover related behavior. |
| `ExerciseFixtureMigrationTest` | `validatesFreshOrAcceptedUpgradeAndNoOpRerun` | `EXERCISE_MIGRATION=fresh\|upgrade` | C, M | X | C/D | Exact V22 launcher method absent in final logs. V22 historical acceptance and final V23/V24 use different migration verifiers. |
| `PublicationFixtureMigrationTest` | `validatesFreshOrV22UpgradeThroughV23AndRepeatsWithNoChanges` | `M24_PUBLICATION_INSTALLED=fresh\|upgrade` | C, M | PUB | C/F | Final V23 migration/validation both histories |
| `PublicProjectionDbMigrationTest` | `v24InstallsWithNormalFlywayRoleAndRollsBackFailedUpgrade(Path)` | `M25_MIGRATION_PASSWORD nonempty` | C, M | DB | C/F | Final isolated ACL and migration runs, both histories |
| `PublicProjectionDbPerformanceTest` | `capturesExactHttpProjectionDatabaseForensics` | `M25_PUBLIC_TIMING=true` | C, M | DT | C | Final exact-route JDBC diagnostic, both histories |
| `PublicProjectionDbPerformanceTest` | `capturesProjectorAndNestedPostgresPlansSeparately` | `M25_PUBLIC_TIMING=true` | C, M | DT | B/C | Earlier local timing logs ran the two diagnostics; final exact-route and wire tests cover the gate. |
| `PublicProjectionDbPerformanceTest` | `recordsJdbcAndTransactionQuantilesByHistoryAndConcurrency` | `M25_PUBLIC_TIMING=true` | C, M | DT | B/C | Earlier local timing logs ran the two diagnostics; final exact-route and wire tests cover the gate. |
| `PublicProjectionPostgresTest` | `catalogsConcealInactiveAncestryAndKeepPlacementSeparate` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | DB | C/F | Final Agent A effective ACL/snapshot and four tests on each history |
| `PublicProjectionPostgresTest` | `publicLoginHasOnlyTheApprovedProjectorBoundary` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | DB | C/F | Final Agent A effective ACL/snapshot and four tests on each history |
| `PublicProjectionPostgresTest` | `readingAndExerciseExposeOnlyCurrentAllowlistedValues` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | DB | C/F | Final Agent A effective ACL/snapshot and four tests on each history |
| `PublicProjectionPostgresTest` | `snapshotsKeepFourExercisePointersAndNestedCountsCoherentAcrossCommits` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | DB | C/F | Final Agent A effective ACL/snapshot and four tests on each history |
| `PublicProjectionPostgresHttpTest` | `exactPublicLoginHasNoStaffIdentityOrDirectDataAccess` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | PH | C/F | Final HTTP all four tests on both histories |
| `PublicProjectionPostgresHttpTest` | `measuresPublicWireWorkloadsAndOverloadRecovery` | `M25_PUBLIC_MODE=fresh\|upgrade; M25_PUBLIC_TIMING=true` | C, M | PH | C/F | Final HTTP all four tests on both histories |
| `PublicProjectionPostgresHttpTest` | `projectsEligibleRowsThroughAllElevenPathsAndConcealsHiddenRows` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | PH | C/F | Final HTTP all four tests on both histories |
| `PublicProjectionPostgresHttpTest` | `statementTimeoutRollsBackAndReturnsTheLeaseForSuccessfulRecovery` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | PH | C/F | Final HTTP all four tests on both histories |
| `PublicProjectionFixtureMigrationTest` | `validatesFreshOrPopulatedV23UpgradeAndRerunsWithoutChanges` | `M25_PUBLIC_MODE=fresh\|upgrade` | C, M | PH | C/F | Final HTTP runner migration evidence, both histories |
| `ExerciseStoragePostgresTest` | `migratesAndEnforcesExerciseGraph` | `EXERCISE_MIGRATION=fresh\|upgrade` | C, M | XS | C | Final V20 isolated storage, both histories |
| `StaffFixtureMigrationTest` | `provisionsAndValidatesTheRealFlywaySequence` | `STAFF_MIGRATION=fresh\|upgrade\|placement\|identity` | C, M | CR/M1 | C/F | Final staff and two V12 fixture runs |
| `AdminRacePostgresTest` | `cancellationAndRecoveryEachWinOnceUnderSeparateAuthenticatedConnections` | `GOVERNANCE=true` | C | M1 | C/F | M1 opt-in class 1/1 |
| `CatalogG03PostgresTest` | `meetsPo09ForSearchParentsAndMixedWrites` | `CATALOG_G03=true; CATALOG_G03_WIRE ≠ true` | C, M | CM | B/C | Older MockMvc/pool diagnostic. Final wire suite covers release behavior. No exact final execution found. |
| `CatalogG03PostgresTest` | `meetsPo10ForAuthenticatedPoolExhaustionAndRecovers` | `CATALOG_G03=true; CATALOG_G03_WIRE ≠ true` | C, M | CM | B/C | Older MockMvc/pool diagnostic. Final wire suite covers release behavior. No exact final execution found. |
| `CatalogG03PostgresTest` | `verifiesPo09AndPo10OverAnEmbeddedHttpServer` | `CATALOG_G03=true; CATALOG_G03_WIRE=true` | C, M | CW | C | Final approved wire profile |
| `CatalogStaffApiPostgresTest` | `catalogCrudUsesScopedRolesExactPagingAndRevisionPrecedence` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `CatalogStaffApiPostgresTest` | `concurrentRevisionHasOneWinnerAndAuditFailureRollsBack` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `CatalogStaffApiPostgresTest` | `expiredAndDisabledEditorsCannotReadOrWriteCatalog` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `CatalogStaffApiPostgresTest` | `fixturePrivilegesAndRevocationFailClosed` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `CatalogStaffApiPostgresTest` | `measuresConcurrentAuthenticatedCatalogPagesOnFourConnectionPool` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `CatalogStaffApiPostgresTest` | `measuresStaffPointAndParentRoutesDuringCatalogWrites` | `CATALOG_STAFF_API=true` | C, M | CR | C/F | Both final protected suites ran all six cases |
| `ExerciseG03WirePostgresTest` | `measuresAuthorizedExerciseGraphOnLoopbackAtApprovedBounds` | `EXERCISE_WIRE=true` | C, M | PE | C | Final PO-19 wire class, both histories |
| `ExercisePassageBridgePostgresTest` | `auditInsertPermissionLossRollsBackGraphAndRevision` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `clonesOnlyExactFrozenSourceAndRemapsPrivateGraph` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `concurrentEditsToSameExerciseCommitOnlyOneRevision` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `concurrentRepinsRetainOnlyTheWinningExactPassageEdition` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `directWriterCountsUtf8BytesAndPreservesUnicodeAtTheGraphLimit` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `directWriterEnforcesCanonicalGraphLimitAndNestedTypes` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `evidenceCommitSerializesBeforeParagraphDeletion` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `paragraphDeletionSerializesBeforeEvidenceCommit` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `rejectsDuplicateAndNoncanonicalEvidenceWithoutChangingDraft` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `staleDisabledUnprivilegedAndDirectWritersCannotChangeExercise` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `storesTypedMarkingWithSeparatePrivacySafePreviewAndAtomicAudit` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ExercisePassageBridgePostgresTest` | `unrelatedExerciseEditsCommitWhileAnotherExerciseEditRemainsOpen` | `M23_BRIDGE=true` | C, M | PE | C/F | All 12 cases passed on both final protected histories |
| `ProductionVerificationDisabledTest` | `productionRegistrationAndResendStayDisabledEvenWithCaptureFlag` | `POSTGRES=true` | C | M1 | C/F | Production guard case exercised by M1 opt-in |
| `PublicationDatabaseContentionPostgresTest` | `independentRootCommitsWhileTheOtherRootStillHasAnActivePublication` | `M24_PUBLICATION_HTTP=true` | C, M | PUB | C/F | Final V23 publication suite both histories |
| `PublicationDatabaseContentionPostgresTest` | `publicationSerializesItsRootWithPublishArchiveAndWithdrawal` | `M24_PUBLICATION_HTTP=true` | C, M | PUB | C/F | Final V23 publication suite both histories |
| `PublicationStaffApiPostgresTest` | `actualStaffHttpPreservesCommitReplayConcealmentAndWithdrawal` | `M24_PUBLICATION_HTTP=true` | C, M | PUB | C/F | Final V23 HTTP reconciliation/integrity both histories |
| `ReadingStaffPersistencePostgresTest` | `auditFailureRollsBackPassageAndPlacementAndCasRetainsTheTombstone` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `catalogRollbackReleasesNavigationLocksAndKeepsReadingPlacementAtomic` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `clonesFrozenGraphWithNewParagraphIdsAndCannotEditItsSource` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `competingFencedWritersAndRevocationSerializeOnRealPostgresRows` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `exerciseReadUsesTheSameAccountFenceUntilMaterialization` | `READING_COMBINED=true; M23_BRIDGE=true` | C, M | PE | C/F | Combined intentionally skipped here; exact case passed under PO-19. |
| `ReadingStaffPersistencePostgresTest` | `fencedPassageAuthoringKeepsParagraphIdsAndProjectsAnAllowlistedPreview` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `interveningPlacementMoveInvalidatesNavigationLocksEvenIfExpectedRevisionMatches` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `loopbackStaffHttpUsesRealRoutinesAndMeasuresConcurrentDraftReads(String)` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `overBudgetDraftCommandLeavesRevisionGraphAndAuditUnchanged` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `ReadingStaffPersistencePostgresTest` | `requiresAuthCsrfActiveAdminAndCapabilityAndKeepsRuntimeAwayFromTables` | `READING_COMBINED=true` | C, M | CR/PE | C/F | All final Reading cases ran under combined and protected PO-19 |
| `StaffAuthenticationTest` | `usesSameFenceForMaterializationAndRejectsStaleRevisionAndWrongPool` | `STAFF_AUTH=true` | C, M | CR | C/F | Exact case passed in protected Catalog/Reading and Publication |
| `VerificationPostgresTest` | `boundedConcurrentIssuanceCoexistsWithAuthenticatedTraffic` | `POSTGRES=true; VERIFICATION_LOAD=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `committedDisablementFencesExistingAndRacingLogins` | `POSTGRES=true; LIFECYCLE=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `concurrentIssuanceWithLockedPendingAccountDoesNotDispatchUncommittedTokens` | `POSTGRES=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `dedicatedRecoveryInvalidatesActualLoginAndProfilePaths` | `POSTGRES=true; ADMIN_HTTP=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `definitiveRollbackPreservesBindingAndUncertainCommitRequiresReauthentication` | `POSTGRES=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `resetRollbackAndCommitFenceRealLoginAndProfile` | `POSTGRES=true; LIFECYCLE=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `retentionAndIssuanceShareTheAccountLockWithoutDeletingLiveTokens` | `POSTGRES=true; VERIFICATION_LOAD=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `scopedPostCreatesPendingAccountAndConsumesOnlyItsToken` | `POSTGRES=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `VerificationPostgresTest` | `verificationSuppressesMailWhenDurableCommitReplyIsDelayedAndLost` | `POSTGRES=true; VERIFICATION_COMMIT_FAULT=true` | C | M1 | C/F | All nine exact cases ran in final M1 opt-in |
| `PassageStoragePostgresTest` | `editionMembershipAndOrderedParagraphsPreserveIdentity` | `READING_STORAGE=true` | C, M | L | C/D | Legacy pure storage method. Final Reading suite covers related guarded storage/integrity behavior. |
| `PassageStoragePostgresTest` | `frozenEditionBlocksChildWritesAndRuntimeHasNoDirectAccess` | `READING_STORAGE=true` | C, M | L | C/D | Legacy pure storage method. Final Reading suite covers related guarded storage/integrity behavior. |
| `PassageStoragePostgresTest` | `paragraphInsertWaitsForFreezeAndRechecksState` | `READING_STORAGE=true` | C, M | L | C/D | Legacy pure storage method. Final Reading suite covers related guarded storage/integrity behavior. |

### Exact fixture command keys

Run from the repository root in PowerShell only after authorization and after confirming disposable PostgreSQL 17.12 and its guarded identity. Commands with angle brackets require the indicated disposable fixture value; use the method column with `-Dtest=Class#method` for selective manual runs. None was executed in this audit.

| Key | Command and required environment |
| --- | --- |
| M1 | `pwsh -NoProfile -File scripts/test-m1-on-wsl-fixture.ps1 -FixtureRoot <guarded-Wsl-root> -Port <port> -JdbcPort <loopback-port>`. It provisions two V12 fixture databases and invokes `test-admin-recovery.ps1 -FixtureDatabase <base_ielts_m1test_digits> -Full`, which supplies the source-defined flags, identities and synthetic accounts. Existing Docker fixture alternative is `-FixtureContainer <guarded-container>`. [M1 runner](../../scripts/test-m1-on-wsl-fixture.ps1) · [Opt-in assignment](../../scripts/test-admin-recovery.ps1#L48) |
| CW / CR | `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -Combined`. Prepares fresh, V15 upgrade and placement staff fixtures and sets the approved Catalog wire method explicitly. The runner also accepts `-WslFixtureRoot <root> -WslPort <port> -WslJdbcPort <port>` with an already authorized throwaway cluster and its fixture bootstrap password. [Staff runner](../../scripts/test-m2-staff-auth.ps1#L302) |
| CM | Load the same exact staff schema and fixture ACL using the approved staff setup. In a dedicated terminal set `$env:BASE_TEST_CATALOG_G03='true'`, remove any process value of `BASE_TEST_CATALOG_G03_WIRE`, and supply authorized fixture-only `BASE_TEST_STAFF_DB`, `BASE_TEST_STAFF_OWNER_PASSWORD`, `BASE_TEST_STAFF_READER_PASSWORD`, `BASE_TEST_STAFF_WRITER_PASSWORD`. Run `backend/mvnw.cmd -B -f backend/pom.xml '-Dtest=CatalogG03PostgresTest#<method>' test`. Select each MockMvc method separately on an isolated seed. [Method gates and fixture inputs](../../backend/src/test/java/com/baseielts/platform/identity/CatalogG03PostgresTest.java#L59) |
| L | `pwsh -NoProfile -File scripts/test-m2-catalog.ps1 -IncludeReading -ComposeRoot <isolated-compose-project-directory>`. The launcher creates named Catalog and Reading fresh/upgrade databases. It requires prepared identity roles in that disposable Compose stack and the matching connection at literal Windows loopback port 5432, enforced by both legacy test classes. Do not substitute a development database. [Legacy runner](../../scripts/test-m2-catalog.ps1) |
| PE | `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -ExerciseWire -ExerciseRegression -RegressionOnV23` or append the CR WSL connection options for an attested isolated cluster. The exercise-read Reading case requires the bridge flag from this path. [Exercise branch](../../scripts/test-m2-staff-auth.ps1#L275) |
| X | `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -ExerciseMigrations` with disposable Docker or the CR WSL options. Omitting `-RegressionOnV23` selects the exact V22 migration method. [Selection](../../scripts/test-m2-staff-auth.ps1#L223) |
| XS | `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -ExerciseStorage` with disposable Docker or guarded WSL as above. It targets fresh and upgraded V20 storage. [Selection](../../scripts/test-m2-staff-auth.ps1#L184) |
| PUB | `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -PublicationInstalled` with disposable Docker. The committed command requires Docker for vector transport. The final WSL evidence uses the reviewed, checksum-pinned temporary adapter only, with immutable vectors and protected scripts. [Publication entry](../../scripts/test-m2-staff-auth.ps1#L14) · [Final adapter evidence](M2.5-ACCEPTANCE-REPORT.md#final-publication-regression) |
| DB / DT | `pwsh -NoProfile -File scripts/test-m25-public-db.ps1` for migration and ACL/functional; add `-Timing` to run the three DB diagnostics with the pinned disposable image, safe fixture credentials and exact timing seed. In final WSL evidence, Agent A ran the exact-route DB method against both attested independent histories. JDBC direct timings are separate from PO-26 HTTP budgets. [DB runner](../../scripts/test-m25-public-db.ps1) · [Agent A review](POST-M2.5-AGENT-A-AUDIT.md) |
| PH | `pwsh -NoProfile -File scripts/test-m25-public-projection.ps1 -History <fresh-or-upgrade> -Timing -Diagnostics -AdditionalTests PublicProjectionPostgresHttpTest`. On WSL add `-WslFixtureRoot <guarded-root> -WslPort <port>` and use a separate attested fixture per history. Leave selectors unfiltered for release evidence. Migration case runs before seeded HTTP; app and DB role env are supplied by the launcher. [Canonical runner](../../scripts/test-m25-public-projection.ps1) |

## 7. Security architecture and demonstrated boundaries

| Principal or surface | Observed implementation and verification | Remaining condition |
| --- | --- | --- |
| Anonymous | Default Spring chain permits exact health GET and configured identity bootstrap paths; unknown routes are denied. Public projection has no main entrypoint. Test servlet proves no store, no session touch, hidden/absent equivalence, bounds and fail-fast 503. | G02 and separate M3 transport/ingress activation. |
| PENDING | PREAUTH is scoped and bounded; unverified account has no AUTH or credentials. Synthetic cookie tests and separate retained genuine PREAUTH browser probe support identical fixture public reads. | Scratch browser probe is not versioned as a reusable release runner. Preserve it and reproduce at activation boundary. |
| Authenticated account | Opaque AUTH cookie, server-managed in-memory binding, 60-minute idle/seven-day absolute, one active binding, secure HttpOnly Lax /api/v1. DB account/revision fence plus local current-binding check on protected request. | Target HTTPS ingress, single-serving-process/cutover and real revocation on that topology. |
| Staff | Catalog, Reading, Exercise and Publication feature switches default off. Route chain delegates binding, exact method and scoped write CSRF to explicit controllers and StaffAuthentication; transaction validates principal, takes database fence before JVM guard, materializes under the same fence and limits time. Scoped SQL adds capability/state checks, CAS and typed audit. | G02 real role mapping, exact T08/T11/T17 and M2.6 browser tests for expiry, stale state and forbidden actions. |
| Administrator, operator, approver | DevelopmentAdminCommand is limited to synthetic/authorized fixture mode. Dedicated roles, distinct approvals, recovery and revision/audit behavior in M1 tests; ordered governance mutation. No browser admin surface. | Real operator/approver onboarding, issuance, rotation, escalation and recovery drills. |
| Database migrator and non-login owner | Dev Flyway defaults disabled. Separate migrator uses controlled SET ROLE to migration owner for versioned schema. Fixed privileged search paths, scoped grant fixture roles and no runtime schema-owner credential. | G02 approved production role lifecycle and exact effective diagnostics. |
| Public database reader and projection owner | V24 security-invoker views feed fixed-path wrappers; guard/applied ACL files define precise owner reads and ten exact reader calls, with PUBLIC EXECUTE revoked. Dedicated read-only repeatable-read transaction; no marking, keys, translations, answer/Evidence, audit or identities in public DTO. | In-target ACL, separate credentials and public route wiring under later approval. |
| Publication and audit | V23 receipt/history, exact current parent/child editions, atomic typed audit, withdraw/archive and preserved frozen graph. Public eligibility excludes hidden/archived/stale editions and distinguishes navigation ancestry from canonical eligibility. Negative role, replay and concurrency evidence exists on fixtures. | Staff browser COMMITTED/UNKNOWN and protected history capacity. Target audit retention, alerting and ownership remain operational work. |

Verified public limits are PO-25 literal search, stable order and exact counts with bounded pagination; PO-26 capped responses at 768 KiB with an eight-lease no-queue reader, 500 ms statement and one-second transaction. Both HTTP histories returned expected generic overload 503 without checkout, protected SQL or Hikari waiters, followed by recovery. Scoped Semgrep checked eight files with no findings, including V24 and fixture ACL. Codex Security SDK stopped at worktree preflight and generated no scan result. This audit found no supported new High/Critical vulnerability claim in reviewed source, and excludes target production privileges, network and providers. [Agent B security detail](POST-M2.5-AGENT-B-AUDIT.md) · [Public limits and DTO](M2.5-PROJECTION-HANDOFF.md) · [Final security evidence](M2.5-SECURITY-REVIEW.md)

## 8. Frontend completeness

| Workflow or screen | Actual implementation | Gap and exact source |
| --- | --- | --- |
| Home and site navigation | Static home and Account navigation; no content feed or mocked course collection. | [Home](../../frontend/src/app/page.tsx) · [Layout](../../frontend/src/app/layout.tsx) contains only home/account in site nav. |
| Account index, register, pending/resend and login | Real same-origin M1 endpoints behind identity configuration, PREAUTH CSRF acquisition, busy submit, safe status/error feedback. | [Account index](../../frontend/src/app/account/page.tsx) · [IdentityForm](../../frontend/src/app/account/identity-form.tsx#L9). Production email delivery is an external gate. |
| Profile and expiry/logout | Real GET/PATCH profile and AUTH logout, 401 redirect to expired page, form feedback, tab auth change signaling. | [IdentityForm](../../frontend/src/app/account/identity-form.tsx#L29) and [expired route](../../frontend/src/app/account/expired/page.tsx). No explicit initial profile loading panel or distinct 403 workflow. |
| Verification landing | Static no-store GET wrapper with CSP and no-referrer; page bootstrap clears URL token representation and deliberately posts verification with PREAUTH CSRF and user-entered password. | [Verify route](../../frontend/src/app/auth/verify-email/route.ts) · [Browser flow](../../frontend/public/verification-bootstrap.js). |
| Staff workspace, Catalog and Lesson placement | No staff App Router pages or consuming API client. Backend staff contract covers scoped lists/status and placement. | [App route tree](../../frontend/src/app) · [Catalog API](../../backend/src/main/java/com/baseielts/platform/content/CatalogStaffApi.java) · [Reading API](../../backend/src/main/java/com/baseielts/platform/content/reading/ReadingStaffApi.java). Planned loading, empty, validation, forbidden and stale-write states are in M2.6. |
| Passage/Exercise editors, preview, Publication/history | No frontend editors, readonly preview or recovery dialog. Conditional backend supports these contracts by fixture. | [Exercise API](../../backend/src/main/java/com/baseielts/platform/content/exercise/ExerciseStaffApi.java) · [Publication API](../../backend/src/main/java/com/baseielts/platform/content/publication/PublicationStaffApi.java) · [M2 UX](M2-UX-SPECIFICATION.md). |
| Public browse/search/pagination and visibility | No public content page, client search state, list/detail, or frontend publication visibility component. Backend projection/test transport exercises query and concealment. | [App route tree](../../frontend/src/app) · [Public query](../../backend/src/main/java/com/baseielts/platform/content/publicprojection/PublicQuery.java). M2.7 spec/fixture and M3 live activation separate. |
| Admin governance, learner assessment/progress | No pages for capability provisioning, bootstrap/recovery UI, Learning/Exam attempts, results or progress. Governance runs through the dev/test CLI. | [Layout](../../frontend/src/app/layout.tsx) · [DevelopmentAdminCommand](../../backend/src/main/java/com/baseielts/platform/identity/DevelopmentAdminCommand.java) · [Approved v1.6 UX and architecture](../MILESTONE-0-FINAL-v1.6.md#10-ux-blueprint). |

The existing pages have skip navigation, focus-visible styling, responsive spacing and width-limited identity cards. Edge passing traces cover identity desktop fixture paths; there is no evidence of editor viewport, keyboard dialog behavior or public search state tests. Identity UI uses real APIs, with static shells and text. No mocked product data screen was found. [CSS](../../frontend/src/app/globals.css) · [Browser fixtures](../../frontend/tests/identity.spec.ts)

## 9. Operational readiness

| Area | Classification | Evidence and dependency |
| --- | --- | --- |
| Environment contract and local defaults | PASS for fixture/local | Ignored .env examples, loopback backend and PostgreSQL; dev startup requires explicit opt-ins. [README](../../README.md) · [Config](../../backend/src/main/resources/application.yaml) |
| Secret handling | PARTIAL | Separate env keys and disposable credentials, source examples only checked. Managed target secret storage and rotation unverified. [Template](../../.env.example) |
| Database connection and role lifecycle | BLOCKED for production | Pinned PostgreSQL and isolated SCRAM/role evidence pass. G02 owns real role mapping, grants, privileges, onboarding and revocation. [Ownership ledger](M2.1-MIGRATION-OWNERSHIP.md) · [Fixture ACL](../../backend/src/test/postgresql/m25-public-grants.sql) |
| Migration execution | PASS for fixtures, PARTIAL for target | Explicit dev profile/runner and forward-only checksum chain. No target deployment execution, data rehearsal or migration operator runbook verified. [Dev profile](../../backend/src/main/resources/application-dev.yaml) |
| Reverse proxy, HTTPS and process exclusion | PARTIAL | Fixture TLS ingress and standard/forced/graceful Edge checks pass. Default backend disables forwarded headers; request admission owns validation. Target ingress, certificates and single-serving-process procedure require evidence. [Fixture ingress](../../frontend/tests/acceptance-ingress.mjs) · [Runtime setup](../MILESTONE-1-ACCEPTANCE-REPORT.md) |
| CORS | NOT APPLICABLE to current same-origin feature path | Next rewrites /api/v1; no cross-origin application config found. Any later cross-origin target needs explicit policy and tests. [Next config](../../frontend/next.config.ts) |
| Cookies and CSRF | PASS within fixture boundary | Verified AUTH/PREAUTH secure attributes and token scopes, PENDING proof and browser regressions. Target proxy and cookie behavior remain linked above. [Cookie support](../../backend/src/main/java/com/baseielts/platform/identity/CookieSupport.java) |
| Rate limits, timeout and admission | PASS for scoped envelopes, PARTIAL for real traffic | Bounded identity/server pools and protected/public overload/transaction tests. Target abuse, retention, dataset and broader latency evidence unverified. [Public performance](M2.5-PERFORMANCE-REPORT.md) |
| Logging and monitoring | PARTIAL | Generic errors, bounded safe diagnostics, identity Micrometer instrumentation and health only. Production collection, access control, alerting, metrics export and response procedures unverified. [VerificationService](../../backend/src/main/java/com/baseielts/platform/identity/VerificationService.java) · [Config](../../backend/src/main/resources/application.yaml) |
| Backup and restore | NOT IMPLEMENTED in tracked operational source | A named development volume and disposable seeds are data persistence/test setup. No production backup policy, RPO/RTO or restore-drill evidence located. [Compose](../../compose.yaml) |
| Admin recovery, email and credential lifecycle | BLOCKED for production | M1 audited fixture recovery and dev/test mailbox pass. Requires approved operator identities, delivery, role rotation and recovery drills. [M1 production gates](../MILESTONE-1-ACCEPTANCE-REPORT.md) |
| Health checks | PASS for local | Actuator exposes only health with details suppressed; Compose pg_isready. Target readiness, probes and dependencies unverified. [App config](../../backend/src/main/resources/application.yaml) · [Compose](../../compose.yaml) |
| Deployment and rollback | NOT IMPLEMENTED as a tracked production workflow | Fixture cutover and fault rollback tests pass; target deploy/rollback, backup restore and forward-only data repair require operational ownership and proof. [Local instructions](../../README.md) · [Migration rules](../../AGENTS.md#6-database-and-migration-rules) |

## 10. Independent reviews and reconciliation

Both agents inspected the same accepted SHA in separate managed detached worktrees. The initial checkouts were clean. Their only worktree additions were their own audit Markdown. Canonical copies were byte-verified.

- Agent A checked the 25 hashes, Edition/paragraph/Evidence keys, indexes, role grants and native WSL plans and compared archived ACL/runtime evidence. His outstanding findings A-01–A-05 map to G02, real data scale, browser F03 behavior, PO-13/TECH-06 and historical wording. [Agent A audit](POST-M2.5-AGENT-A-AUDIT.md)
- Agent B checked actual controllers, DTO and scoped identity chains, complete App Router and fixture ingress coverage. Findings AB-01–AB-05 map to absent staff UI, production ops and email, portable security/evidence gaps and historical wording. [Agent B audit](POST-M2.5-AGENT-B-AUDIT.md)

The conclusions agree on release correctness within the fixture contract, current disabled route boundary, G02, and M2.6 sequence. No conflicting severity conclusion required resolution. A's operational exposure and B's deployment finding are the same G02 dependency and are tracked together below. I independently checked V24 and the fixture ACL sources; the ten Java/SQL routine names, current edition predicates and no production registration corroborate both data-boundary conclusions. T16 verifies server receipt and a test client's reload behavior, while the actual staff UI is absent from the route tree. The public PENDING scratch evidence complements the repository's synthetic-cookie unit tests. The two results have different reproducibility. The latest approved fixture bootstrap supersedes earlier pending language; no deployment rights follow from it. Runtime database/browser checks belong to existing retained release runs; neither agent nor the Integration Owner executed them here.

## 11. Reconciled risk register

| ID | Finding | Severity | Evidence | Impact | Recommendation | Owner |
| --- | --- | --- | --- | --- | --- | --- |
| R01 | G02 real role mapping, provisioning, deployment ingress, secret lifecycle and rollback proof open | HIGH | [Open questions](M2-OPEN-QUESTIONS.md#remaining-technical-gates), [ACL](../../backend/src/test/postgresql/m25-public-grants.sql), [Agent A](POST-M2.5-AGENT-A-AUDIT.md), [Agent B](POST-M2.5-AGENT-B-AUDIT.md) | Live staff/public activation lacks approved privilege lifecycle and target boundary proof. | Require a named deployment owner and separate target authorization/role matrix, exact denial, cutover, backup and restore drills. | Deployment owner, security/database leads, Product Owner |
| R02 | Production email, operator/approver onboarding and production recovery not evidenced | HIGH | [M1 gates](../MILESTONE-1-ACCEPTANCE-REPORT.md), [Mailbox and CLI scope](POST-M2.5-AGENT-B-AUDIT.md#evidence-and-operational-risks) | Registration/delivery and administrative recovery cannot be approved from synthetic fixtures. | Retain existing guarded paths; seek operational identity/provider/security approval for real activation. | Deployment owner, Product Owner |
| R03 | Staff UX and browser-level F03/F04/T16 integration absent | MEDIUM | [M2 UX](M2-UX-SPECIFICATION.md), [Current route tree](../../frontend/src/app), [Open T16 UI line](M2-OPEN-QUESTIONS.md#2026-11-27-g03-evidence-still-required) | Incorrect unknown-result presentation, unsafe retry or clearing the wrong draft could undermine backend guarantees. | Plan browser acceptance for receipt/UNKNOWN, optimistic revision, retained intent, preview isolation, session expiry and scoped CSRF. | Agent B and Integration Owner |
| R04 | Performance accepted only within fixture data and environment; Docker disconnect cause unverified | MEDIUM | [PO-26 WSL evidence](M2.5-PERFORMANCE-REPORT.md#final-wsl-po-26-runs), [Database plans](POST-M2.5-AGENT-A-AUDIT.md#runtime-evidence-and-limits) | Real network, retention, counts and hot Catalog/publication roots can change resource use. | Requalify G03 on approved target-shaped data. Capture server/client diagnostics on recurrence and preserve reduced-scope distinctions. | Agent A, operations |
| R05 | Authoritative frozen Reading import inventory missing; samples deferred | MEDIUM | [PO-13/PO-17](M2-DECISION-REGISTER.md), [Open evidence](M2-OPEN-QUESTIONS.md#deferred-po-13-inventory), [V24 handoff](M2.5-PROJECTION-HANDOFF.md) | Cloning or enabling incompatible imported content, or exposing samples prematurely, could violate graph/freeze or privacy contracts. | Keep deferred. Request custodian, verified snapshot/read-only provenance and exact-edition mapping only when activating imported content. Separate TECH-06 design and approval. | Product Owner, Agent A |
| R06 | Portable evidence and scan gaps | MEDIUM | [Security review](M2.5-SECURITY-REVIEW.md), skipped-method inventory, local Surefire XML | SDK preflight has no result, some diagnostics/legacy methods lack exact final logs, and genuine PENDING helper is scratch. | Retain test output/hashes and require reproducible portable evidence for the next affected release. Attempt broader approved security coverage before production. | Integration Owner, Agent B |
| R07 | Superseded checkpoint wording can be read as current | LOW | Section 5, [Decision register](M2-DECISION-REGISTER.md), [Final matrix](M2.5-ACCEPTANCE.md) | Planning may repeat granted approval or mistake feature acceptance for real activation. | Add a current-state index in a future approved documentation change while retaining original timestamps. | Integration Owner |

Severity reflects potential readiness impact and scope. No Critical finding was substantiated by this audit.

## 12. Next work recommendation and dependency graph

The approved work-package order is **M2.6 Staff frontend → M2.7 Public UI contract/fixture → M2.8 Integrated acceptance**. M3 separately owns live public discovery and activation. M4 covers verified learner starts, Assessment, reveal/grading/deadline behavior under TECH-07/09, including the still-open expiry-worker contract. Vocabulary and progress remain later-domain work under the architecture and current roadmap gates. M2.5 acceptance supports M2.6 planning immediately; implementation starts once the Product Owner authorizes the execution slice. Production-like staff activation additionally requires G02 approval and evidence. [Roadmap](M2-IMPLEMENTATION-ROADMAP.md#work-packages) · [PO-08 scope](M2-DECISION-REGISTER.md#2026-11-27-implementation-scope-approvals) · [V1.6 requirements](../MILESTONE-0-FINAL-v1.6.md#11-m1-foundation-and-production-gates)

~~~mermaid
flowchart LR
  subgraph A[Already implemented]
    ID[M1 identity and fence]
    CAT[Catalog and Lesson V13-V17.1]
    READ[Placement and Passage V15 and V17.2-V17.3]
    EX[Exercise and Evidence V20-V22]
    PUB[Publication and receipts V23]
    PROJ[Sample-free fixture projection V24]
  end
  subgraph B[Approved roadmap scope pending implementation and verification]
    UI[M2.6 staff workspace and editors]
    PC[M2.7 public contract and isolated UI]
    ACCEPT[M2.8 integrated acceptance]
    M3[Later M3 public discovery]
    M4[Later M4 Assessment]
  end
  subgraph C[Proposed sequencing]
    SLICE[Staff shell and Catalog first as a delivery tranche]
  end
  subgraph D[Product Owner and operational dependencies]
    GO[M2.6 implementation authorization and fixture scope]
    G02[G02 deployed role lifecycle and ingress]
    G03[Target-shaped G03 performance and retention]
    PO13[PO-13 authoritative imported graphs]
    TECH06[TECH-06 sample decision]
    OPS[Secret custody backup restore observability]
    TECH09[TECH-07 and TECH-09 Assessment gate]
  end
  ID --> UI
  CAT --> READ
  READ --> EX
  READ --> PUB
  EX --> PUB
  PUB --> PROJ
  CAT --> UI
  READ --> UI
  EX --> UI
  PUB --> UI
  GO --> UI
  GO --> SLICE
  SLICE -. optional .-> UI
  PROJ --> PC
  UI --> ACCEPT
  PC --> ACCEPT
  ACCEPT --> M3
  G02 --> M3
  G03 --> M3
  OPS --> G02
  PO13 -. imported content only .-> UI
  TECH06 -. samples only .-> M3
  M3 -. public attempt eligibility .-> M4
  TECH09 --> M4
~~~

| Dimension | Recommended A, complete M2.6 fixture-bound staff UX | Option B, staged M2.6 delivery under the same gate |
| --- | --- | --- |
| Business and technical objective | Enable real staff workflows in the approved acceptance environment using existing bounded backend contracts. | Deliver workspace and Catalog first to reduce feedback cycle; complete Passage, Exercise and Publication before M2.6 acceptance. |
| Scope | Staff landing, scoped course/level/lesson management, Passage and Lesson placement, Exercise/Evidence editor and protected preview, publish/withdraw/archive, history, COMMITTED/UNKNOWN recovery. | Begin with staff shell and bounded Catalog work, then adopt the same approved remaining scope and evidence. This is a proposed delivery tranche, not a separate approved milestone. |
| Exclusions | Production role provisioning, public routes/navigation, samples, imports, learner attempts/grading, progress, v1.6 changes, deployment and unrelated redesign. | Same exclusions. No partial milestone/feature release by inference. |
| Database and dependencies | Use V13–V23 routines and identity fencing with disposable PostgreSQL 17.12. V24 is a checked regression baseline. No schema change justified. Report proven backend contract gaps first and request separate allocation only if required. | Same backend, with less cross-module exposure initially and a later combined gate for editor/publication dependencies. |
| Agent A | Role/routine/fixture contract, data integrity, plans and evidence; analyze any needed backend compatibility change independently. | Same ownership with Catalog/statistics first, then exact Edition/Evidence and receipt support. |
| Agent B | Staff UX/HTTP client, strict projections, request/error flows, keyboard/mobile and browser acceptance. | Same ownership; maintain a single bounded client/UX approach across tranches. |
| Integration Owner | Reconcile approved contracts and ownership, verify aggregate diff, regression, Playwright and release records under authorized branch rules. | Track explicit per-tranche evidence and prevent claiming final acceptance until all M2.6 tests pass. |
| Security and performance | Preserve F04 scope/fences, exact CSRF, secure session behavior, no answer leak outside authorized editing, privacy-safe preview. Maintain G03 and PO-09/10/11/19/21/22 scopes; measure real UI request patterns including admission/recovery on 17.12. | Same unchanged contracts; new traffic patterns validated at each tranche and final integration. |
| Tests and acceptance | Apply T08–T11, T14, T16 and T18 as relevant, CAS/412 and state/409, cap-plus-one, unknown commit receipt-only behavior, no silent retry, role revocation during request, keyboard/mobile/error/empty/loading, integrated M1/Edge and stable fixture bounds. | Scope tranche evidence to what actually ran, plus same full test gates at completion. |
| Release and decisions | Product Owner authorizes isolated M2.6 work, acceptance slice and feature-release conditions. Already approved P01–P06, PO-08 and F03/F04 need no reopening. G02 target deployment remains separate. | Product Owner can explicitly choose staged review cadence if desired. Full release conditions otherwise match A. |

Choose **A** for Product Owner review. B is suitable if staff workflow feedback is needed before implementing the editing and publication screens; both retain the same final gate. Parallel live public discovery is outside approved M2 sequence. M2.7 may plan a fixture-only public contract after safe projection without altering user navigation. Public, Assessment and Progress implementations require their own approved scope and dependencies.

## 13. Final audit status

The accepted M2.5 feature release is verified. The repository is **ready to plan M2.6** and **ready for its isolated implementation after Product Owner authorization**. Operational dependencies and missing target evidence block production provisioning and activation. The absence of final logs for selected older diagnostic/legacy methods, noncompleted SDK scan, and unexplained Docker-era disconnect are disclosed scope limitations and do not reverse the final WSL feature release. Existing evidence and historical reports were preserved. PO-13, TECH-06, M3 live routes, and later learning, Assessment, grading and Progress work stay outside this audit.

POST-M2.5 AUDIT COMPLETE — NEXT MILESTONE READY FOR PRODUCT OWNER REVIEW.
