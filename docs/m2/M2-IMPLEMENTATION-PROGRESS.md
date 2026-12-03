# M2 implementation progress

## M2.3 PO-19 final acceptance

The Product Owner approved 220/300 ms p95/p99 for maximum 512 KiB Exercise PUT only. The integrated V22 candidate passed all 120 measured requests at concurrency two on both histories. Normal PUT, Passage list GET, the Catalog workload and overload, PostgreSQL, M1, frontend, Edge and independent manual security passed. [PO-19 decision](M2-DECISION-REGISTER.md) · [Acceptance matrix](M2.3-ACCEPTANCE.md#final-po-19-acceptance-matrix)

## M2.3 database remediation

The V22 maximum PUT control and three disposable SQL prototypes failed the PO-18 gate. The combined option achieved 170.501 ms fresh and 183.682 ms upgrade p95. Agent B's recovered checks passed for the text predicate, and projection byte comparisons passed. The release gate remains open. [Root cause](M2.3-DATABASE-ROOT-CAUSE.md)

## M2.3 PO-18 Option B

For the final M2.3 rerun, maximum Exercise PUT at 512 KiB and Passage list GET each use p95 ≤150 ms and p99 ≤250 ms. Normal Exercise PUT retains 100/200 ms. Catalog PO-09/PO-10 and the other operation budgets remain in force. Earlier G03 outcomes are historical. [Decision register](M2-DECISION-REGISTER.md)

The corrected rerun passed functional PostgreSQL regression, normal Exercise PUT, Passage list GET and the 20,000-Course Catalog envelope on both V22 histories. Maximum PUT remains a release blocker. Fresh encountered a PostgreSQL statement timeout and returned HTTP 503. Upgrade p95 was 177.672 ms with 120 successful requests. Production source and V20–V22 retain the reviewed bytes. [PO-18 acceptance record](M2.3-ACCEPTANCE.md)

## M2.0 design release

Main was advanced to `35bd9b95e2d99098f8ed9477a7ed79d4763ad4f3`. Both fetch and the live GitHub main ref returned that SHA. `feature/m2-content-foundation` began at that commit. [Design sign-off](M2-DESIGN-SIGNOFF.md) · [Roadmap](M2-IMPLEMENTATION-ROADMAP.md)

## M2.1 catalog schema checkpoint

V13 adds Course, CourseLevel and ReadingLesson tables with scoped uniqueness, restrictive foreign keys, positive position and revision constraints, and ordered indexes. The existing migration owner owns the schema. The checkpoint adds no content logins, grant administration, staff routes or public endpoints. Passage placement depends on the later Passage identity work. Runtime writes and projections wait for the bounded, fenced routines. The migration is additive and transactional. If correction is needed after application, use a forward-only migration.

| Command | Result |
| --- | --- |
| `pwsh -NoProfile -File scripts/test-m2-catalog.ps1` | PostgreSQL 17.12, exit 0, two passed, zero failed, errors or skipped. Empty database applied V1–V13, rerun applied zero. V12 upgrade applied only V13 and retained the PENDING identity fixture and revision. Both checked catalog uniqueness, restrictive FKs, validation, index presence, migration ownership and effective denial for the identity runtime. |
| `backend/mvnw.cmd -B -f backend/pom.xml verify` with MAVEN_BASEDIR set to backend | Host rerun exited 0. Six passed, zero failed or errors, 13 opt-in tests skipped, including the two catalog tests exercised by the dedicated run above. Initial sandbox run stalled after Windows denied a JVM attach named pipe, and was interrupted. No build or security configuration was changed. |
| `npm --prefix frontend run lint` | Exit 0. |
| `npm --prefix frontend run build` | Initial run exited 1 with EPERM on a generated .next directory. Same command with host access exited 0, including TypeScript and static page generation. No frontend changes. |
| `java -jar backend/target/identity-foundation-0.1.0-SNAPSHOT.jar --spring.profiles.active=dev` on port 18092 and the fresh V13 fixture, with BASE_DB_MIGRATE=false | Smoke sequence exited 0. curl confirmed health 200 UP without Set-Cookie and the JDBC pool connected. Anonymous profile, staff catalog, public catalog and Reading requests each returned 401. The test JVM was stopped. |

The PostgreSQL fixtures were `base_ielts_m2test_fresh_20261127034055697` and `base_ielts_m2test_upgrade_20261127034055697`. They were created on local Compose PostgreSQL using existing M1 roles. The standard development database and volumes were preserved. No production deployment or migration.

## Remaining acceptance

M2.1 is in progress. G02 needs a deployment owner to confirm the provisioning principal lifecycle, authenticated mapping, credential ownership, rotation and recovery. G03 needs measured catalog page/search/count and transaction budgets before implementing those operations. Staff REST, F04 effective read grants and concurrency, revision CAS, audit and end-to-end T01/T08/T09/T11/T13/T15 remain open. G01 gates M2.4 publication and does not block the schema checkpoint. M3 discovery and sample activation remain disabled. [Technical gates](M2-OPEN-QUESTIONS.md#remaining-technical-gates)

## M2.1 authority storage and input checkpoint

V14 adds private capability and typed catalog audit storage. The staff runtime remains disabled. The typed input parser and fresh/V13-upgrade PostgreSQL suite passed five cases without skips. The suite also measured a literal course page/count on 10,000 synthetic rows. See the [M2.1 checkpoint report](M2.1-ACCEPTANCE-REPORT.md) for exact commands, fixtures, G02/G03 boundaries and the unresolved authorization integration. [M2.2 status](M2.2-ACCEPTANCE-REPORT.md)

## Parallel M2.1 and M2.2 checkpoint

Decision A is implemented as a narrow shared AUTH transaction seam with scoped CSRF, dedicated DB principal checks and the original M1 account guard. A bounded servlet parser handles the catalog request contract. The staff HTTP routes remain disabled pending G02/G03 and the scoped business routines. Decision B keeps staff UI in M2.6. Under decision C, Agent B prepared private V15 Passage storage independently and verified it against PostgreSQL. The before/after identity regression and focused staff suite passed. Combined catalog/Reading storage also passed. [Intake](M2-PARALLEL-INTAKE-MANIFEST.md) · [M2.1 evidence](M2.1-ACCEPTANCE-REPORT.md) · [M2.2 evidence](M2.2-ACCEPTANCE-REPORT.md)

## 2026-11-27 · Integration owner checkpoint

Both M2.1 and M2.2 acceptance remain blocked. Recovered and checksum-verified V16, tested V17's Catalog point access correction, repaired the isolated staff fixture's routine source, and reserved migration ownership for Reading storage and placement. See [integration checkpoint](M2-INTEGRATION-CHECKPOINT.md) for exact commands, results and open gates.

## 2026-11-27 scope clarification

[PO-07 and PO-08](M2-DECISION-REGISTER.md#2026-11-27-implementation-scope-approvals) confirm M2.2 backend Passage authoring and Passage-to-Lesson placement, M2.3 Exercise/Evidence, and M2.6 staff editors. V18 stays reserved and unimplemented in M2.2. The placement contract uses the existing Catalog ReadingLesson identity and requires an approved forward-only migration order.

### PO-07 and PO-08 execution checkpoint

The staff runner now applies the full Flyway sequence before fixture grants and HTTP tests. V17.1 improves scoped Catalog list plans, and V17.2 adds the private placement relation before reserved V18. The Reading staff route candidate remains disabled pending PostgreSQL routines, atomic audit and acceptance. Both milestone acceptance decisions remain blocked. [Integration evidence](M2-INTEGRATION-CHECKPOINT.md#2026-11-27-integrated-verification)

## 2026-11-27 integrated verification through V17.3

Catalog admission and the Reading V17.3 routines are composed in the isolated integration worktree. The combined 57-test run passed on PostgreSQL 17.12, including fresh and upgrade migration paths, real HTTP fixture measurements, shared audit and cross-module lock/rollback. The separate storage regression passed eight cases. M1 clean verify passed with opt-in skips recorded in the checkpoint. Both milestone release decisions remain open on the G03 workload and graph bounds documented in their acceptance reports. V18 and V19 remain reserved. [Integration results](M2-INTEGRATION-CHECKPOINT.md#2026-11-27-final-integration-phase)

PO-11 and PO-12 are recorded. The integrated launcher now selects the approved Catalog shape and separate overload fixtures. Local clean verify and frontend build passed. Docker engine control timed out before isolated database startup, and Reading graph cardinality remains a documented release gate. [Baseline manifest](M2-INTEGRATION-BASELINE-MANIFEST.md) · [Release evidence](M2-INTEGRATION-CHECKPOINT.md#po-11-and-po-12-release-gate)

### Dedicated PostgreSQL acceptance complete

The PO-11, PO-10, graph-boundary and combined regression gates passed on separate source-built PostgreSQL 17.12. The M1 opt-in, frontend and all three Edge checks also passed. The approved local operational envelopes and fixture commands are recorded in the module reports. PO-12 covers the feature checkpoint; G01, G02 and later content milestones remain gated. [Final acceptance record](M2.1-M2.2-ACCEPTANCE.md)

## 2026-11-29 M2.3 implementation intake

**PASS · Passage HTTP boundary.** Offline backend Maven Wrapper `test` for `ReadingRouteBoundaryTest,PassageAuthoringContractTest` with cached Mockito 5.17.0 configured as the Surefire Java agent exited 0. Nine tests ran with zero failures, errors or skips. The tests verify the `RD010` response and the generic foreign-key failure response. The initial restricted Wrapper invocation failed before running tests.

**BLOCKED · Migration composition.** Automatic approval review rejected Agent B’s V20 write in the isolated worktree, citing the earlier read-only discovery restriction. Agent A’s V21 candidate is isolated and awaits V20 for composition. V22 routine integration is pending.

**NOT TESTED · Acceptance.** M2.3 PostgreSQL migrations, authorization, concurrency and rollback, PO-14 workload and Evidence fan-out, and the full release regression remain unexecuted.

GitHub and the clean local checkout agreed on accepted M2.1/M2.2 SHA c58bc782b4d303294b7552d9d1f7c6b40d04e00b. V16 and V17.3 recomputed Flyway checksums are 957144442 and -574889560. All V16–V17.3 file bytes match their accepted SHA-256 pins. M2.3 uses local branch codex/m2.3-exercise. PO-13, PO-14 and PO-15 are recorded. V20–V22 ownership is in the migration ledger. Imported-Passage inventory is BLOCKED pending an authoritative snapshot/read-only principal and the import manifest with exact edition mapping. The earlier loopback probe was refused. Synthetic fixture development proceeds independently.

### Product Owner implementation confirmation

The Product Owner explicitly lifted the discovery-only restriction. Agent B then wrote V20 and verified that storage independently on PostgreSQL 17.12. `ExerciseStoragePostgresTest` passed once each on fresh `exercise_fresh_448fb3fdc7e9` and populated V17.3 upgrade `exercise_upgrade_448fb3fdc7e9`, with zero failures, errors or skips. V20 SHA-256 is `0fdc0e6fcdf98c2cefa980a32c54b8aaa348fdbf7e322161f94dd88cd828bbca`. Agent A and the Integration Owner own V21 and V22. V18 and V19 remain reserved.

The 17.12 fixture uses Docker image `sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7`, temporary in-memory storage, a random loopback port and generated fixture credentials. The pre-Exercise `test-m2-staff-auth.ps1 -Combined -FixtureImageId <image>` run in `base-ielts-staff-test-66a10f6bd0ff4a53a19f6d8db5873502` passed 62 test executions with zero failures, errors or skips. The preliminary `-ExerciseMigrations` run in `base-ielts-staff-test-650349594cb348de80c156b7b52f9299` migrated fresh and V17.3 upgrade databases to V22, validated and reran as a no-op. It predates the final V22 review changes.

Review removed the unapproved four-per-question and 200-per-edition rejection limits from the guarded SQL. Agent B's preliminary independent review found no Critical or High issue on the inspected sources. Two Medium findings require rerun evidence after correction: guarded nested input validation and parity between the compact 512 KiB HTTP and SQL graph bounds. The first bridge run passed both blocking race tests and failed on a PostgreSQL boolean display mismatch. The corrected fresh run passed four bridge tests. Combined regression must also run on V22.

An initial M1 opt-in run reached the V12 fixture but failed two tests because their observer still selected the default Compose endpoint. A test-only fixture selector correction enabled `clean verify` (114 tests discovered, 82 passed and 32 unrelated opt-in skips), four verified committed recoveries and Edge standard acceptance. Forced and graceful acceptance needed the same isolated observer in the Playwright harness. Frontend lint and production build passed. No fixture evidence establishes PO-13 source provenance.

### Composed V22 regression and performance observation

The corrected V22 candidate SHA-256 `2dcc012ec23a682330c27a6621d3f2852dda40f720fe2c0557bba804aeb8471c` passed `pwsh -NoProfile -File scripts/test-m2-staff-auth.ps1 -ExerciseRegression -FixtureImageId sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7` on fresh and V17.3-upgrade PostgreSQL 17.12 databases in container `base-ielts-staff-test-057edf96dbb145efa253368c5e1cd8f9`. The command exited 0 with 56 test executions, zero failures, errors or skips. It includes ten Reading tests on V22 and an Exercise read with a held account fence. This evidence applies to the recorded candidate and fixture privileges.

The first `-ExerciseWire` run in `base-ielts-staff-test-daf2ad46629542fc8050e003b53c657f` failed at the 512 KiB maximum PUT: p95 186.728 ms and p99 220.097 ms for 120 requests at concurrency two. Normal PUT p95/p99 was 44.570/74.103 ms. The run overlapped the combined regression and is retained as preliminary evidence. Normal GET and preview p95/p99 were 27.060/31.381 and 30.818/38.171 ms. Maximum GET and preview p95/p99 were 62.929/66.213 and 30.123/54.831 ms. The four cap-plus-one cases returned 400 without revision, graph or audit drift. An uncontended reproduction is pending. Neither M2.3 G03 nor acceptance is complete.

The independent `-ExerciseWire` reproduction in `base-ielts-staff-test-98cd52db168647d0a610a5d126eacfe4` also failed maximum PUT at p95 172.439 ms and p99 201.590 ms. Normal PUT, GET and preview p95/p99 were 37.587/42.732, 45.699/98.696 and 32.656/59.967 ms respectively. The maximum GET and preview were 69.933/77.654 and 32.282/33.814 ms. Each used 120 samples and two concurrent authenticated workers. All four cap-plus-one requests returned 400 and retained the graph, revision and audit. Maximum PUT spent p95 131.577 ms in observed SQL round trips. The failure is under investigation; no workload limit has been reduced.

An Edge rerun stopped before migration tests in `base-ielts-staff-test-924c3e6a88324262883e698b0b50d078` because the local Maven output contained a stale compiled Exercise projection after copying updated sources. Current source signatures match. A clean rebuild and isolated rerun are required. The prior Edge standard pass remains valid only for its earlier fixture; forced and graceful results from the interrupted run are not available.

The clean rerun in `base-ielts-staff-test-5ef01b36faad4bcfaaa7f37546853638` verified both V12 fixture databases and passed M1 `clean verify`: 118 discovered, 84 passed, zero failures or errors, and 34 opt-in skips. Four committed recoveries and their audit attribution passed. Frontend lint and production build passed. Edge standard, forced cutover and graceful cutover each passed one test with no skips. The skipped M2 PostgreSQL suites were exercised separately in the composed regression above. The Exercise performance failure remains open.

On 30 November the remediation verified the candidate manifest, added direct SQL Unicode and UTF-8 byte boundary tests, and reran V20 storage and the combined V22 suite. Both passed on PostgreSQL 17.12. An isolated ASCII validation candidate still missed the maximum PUT p95 limit. The next isolated prototype stopped at fixture startup after Docker Desktop's Linux engine pipe disappeared. No PostgreSQL 17.12 binary or source cache was available and the official archive connection failed. The [acceptance report](M2.3-ACCEPTANCE-REPORT.md) records both test runs and the blocked gates.

Final intake added verified fixture-free tests for canonical byte equivalence, authored answer text and strict nested Admin decoding. Agent A confirmed there was no approved local PostgreSQL 17.12 fallback and preserved the unverified performance prototype in isolation. Frontend lint, TypeScript and the webpack production build exited 0. The final G03, M1 opt-in and Edge reruns still require an isolated PostgreSQL fixture. [Performance report](M2.3-PERFORMANCE-REPORT.md)

Under PO-16, Docker Desktop started and restored disposable PostgreSQL 17.12 verification. The integrated fresh and V17.3-upgrade suites passed 70 test executions, including the new simultaneous same-Exercise CAS, competing repin, disjoint-root and audit privilege-loss cases. PO-17 defers the authoritative legacy Reading inventory outside M2.3 acceptance. The genuine 512 KiB integrated wire runs still failed G03 p95 in both migration histories. The tested Java-only variant missed G03 and regressed normal PUT, so the integrated production source remains at the reviewed hashes. [Acceptance report](M2.3-ACCEPTANCE-REPORT.md)

## M2.4 baseline and disposable fixture evidence

The integration branch started at accepted M2.3 SHA `4d3353fb3bc386f185e4f1d1a892c5e5c093a63a`. The source manifest captures 203 paths. Fresh and upgrade V22 validation and no-op reruns passed. The first M2.4 fixture round verifies canonical bytes, receipt scope and storage integrity, input parsing and the dedicated publisher account fence. [M2.4 acceptance record](M2.4-ACCEPTANCE.md)

The integrated prototype passed publication, withdrawal, rollback, replay and G01 fixture tests. The full V22 compatibility run passed 81 tests, including the existing Catalog and Exercise HTTP workloads. M1, frontend and Edge passed. M2.4 release remains blocked by permanent migration allocation, G03 and completion of the independent security findings on the installed candidate. [Acceptance record](M2.4-ACCEPTANCE.md)

The first corrected integrated V23 run exited 0 on PostgreSQL 17.12 fixture `base-ielts-staff-test-1796915afc0b49df9bbfcfd169b53018`. Fresh and V22-upgrade histories applied, validated, and reran with zero migrations. Installed G01 matched 12 vectors. SQL passed lifecycle, rollback, the 4/5 bundle limit, 524288/524289 Exercise bytes, 2097152/2097153 aggregate bytes and over-cardinality Passage. The combined HTTP suite passed 48 Java checks across the two histories, with zero skips. Logs `backend/m2.4-v23-installed-combined.log`. Retained-data upgrade, final contention and T18 test additions, PO-22, and regressions are tracked separately in the acceptance record.

Final installed M2.4 feature acceptance passed on 1 December 2026. Both PostgreSQL histories met every PO-22 budget at 120 successes per measured workload. Installed T16, T18, PO-21, concurrency/rollback, cross-module, M1, frontend and Edge passed. [Acceptance report](M2.4-ACCEPTANCE-REPORT.md)

## M2.5 isolated installation

Reverified accepted M2.4 SHA 12f136aa51e04f35ee413ee3c470369c8ff624ea against GitHub and all 24 prior migration hashes and checksums. Agent A's candidate V24 raw SHA is a6bddea80ff31983bbd7942128fc08d99c7beb9fc459a16f8c77f63fb04ec314. Flyway checksum 2117271771 on PostgreSQL 17.12. Fresh and populated V23 upgrade validated and reran with zero changes. Upgrade preserved typed audit, Passage pointers and Evidence. Fixture-only grant and seed SQL executed on both histories. No release is claimed pending app, SQL privilege, benchmark and regression evidence. [Frozen handoff](M2.5-PROJECTION-HANDOFF.md)

## Final release disposition

PO-26 failed on fresh PostgreSQL and passed on populated V23 upgrade. Protected PO-19 failures reproduced on the exact accepted M2.4 fresh control. The V24 fixture-bootstrap approval is open. The feature remains unreleased. [Final measurements and gate evidence](M2.5-PERFORMANCE-REPORT.md#final-measured-release-gates)

## Forensic remediation checkpoint

M2.5 forensic reproduction completed on separate PostgreSQL 17.12 fixtures and confirmed a large Passage p95 miss on both histories. Fresh also missed the deep search and Lesson reading p95 budgets. Both overload and recovery checks passed. [Forensic measurements](M2.5-PERFORMANCE-REPORT.md#independent-container-forensic-reproduction)

## Final M2.5 verification checkpoint

The approved isolated V24 bootstrap applied after Flyway. Final database checks passed on both histories. The final HTTP runs completed 56 workload series and 6,720 measured expected-status requests. PO-19, Catalog, Reading, Exercise storage and Publication passed on the same PostgreSQL 17.12 runtime. [Evidence and gate status](M2.5-ACCEPTANCE-REPORT.md)

Final M1 opt-in, frontend and all Edge cases passed on the pinned final source. The acceptance matrix records all feature gates as passed. [Final M2.5 gate matrix](M2.5-ACCEPTANCE.md)

## M2.6 staff frontend integration

M2.6 implementation is authorized against the accepted M2.5 feature release. Staff Edge passed against the isolated Spring Boot and PostgreSQL 17.12 fixture, including Catalog hierarchy, both draft editors, exact Evidence, scoped authentication and publication receipt recovery. All four protected backend suites passed. The acceptance and security records contain the measured workloads, browser evidence and limitations. [Acceptance](M2.6-ACCEPTANCE-REPORT.md) · [Security review](M2.6-SECURITY-REVIEW.md)

## M2.8 integrated verification

Accepted M2.7 is the parent. M2.8 adds a test-only shared database fixture, guarded launchers, HTTPS ingress, a Staff-to-Student Edge journey and an independent read-only SQL observer. The final shared lifecycle passed on both PostgreSQL histories, and the retained regression, performance, security and manual accessibility gates passed. Production source and migrations match the accepted parent. [M2.8 acceptance](M2.8-ACCEPTANCE-REPORT.md) · [Integration checkpoint](M2-INTEGRATION-CHECKPOINT.md)

## M2.9 production readiness

The Product Owner authorized M2.9 against accepted M2.8 `4cefc3f99857499daa7c8a33fb8f3facf8d04614`. The candidate includes compatible dependency updates, isolated restore and CI validation, and operational procedures. The acceptance report records actual gate outcomes. G02 still controls production activation. [M2.9 audit](M2.9-READINESS-AUDIT.md) · [Gate matrix](M2.9-ACCEPTANCE-REPORT.md)

The M2.9 restore rehearsal and current integration and targeted repeats completed on 2026-12-04. Release is blocked by the supported Spring dependency choice. Compatible patches and the evidence remain in the dedicated worktree. [Dependency disposition](M2.9-DEPENDENCY-REPORT.md#residual-spring-and-runtime-support-decision)

The earlier dependency hold is resolved by Boot 4.1.3. The exact candidate passed the full required regression and budgets, Maven/npm audits, isolated PostgreSQL restoration and a verified Flyway 11.7.2-to-12.4.0 history transition. [Current gate matrix](M2.9-ACCEPTANCE-REPORT.md#current-feature-release-decision)
