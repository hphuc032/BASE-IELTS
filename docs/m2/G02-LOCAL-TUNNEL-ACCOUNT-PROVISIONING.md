# G02 Local Tunnel account provisioning

The target Demo contains one Staff account and two active Student accounts, all synthetic. Provision verified identities with the accepted local registration, explicit verification and supported Staff-grant procedures before external startup. Preserve PENDING until verification succeeds. Confirm Staff capability through actual authentication and check that each Student lacks Staff permissions. Keep the local verification mailbox and any administrative endpoint outside the BFF allowlist.

Seed at least two Courses, three Levels, six Lessons, six Reading Passages and six Exercises through the approved fixture or authoring workflow. Include published, draft and withdrawn examples with exact Passage edition and Evidence relationships. Demo credentials and verification tokens stay in the local operator channel.

The backend launcher is designed to provision `staff@local-demo.invalid`, `student-one@local-demo.invalid` and `student-two@local-demo.invalid`. Generated passwords are held in the Windows user's DPAPI-encrypted `demo-accounts.xml` in the dedicated state directory. Use that file from the same Windows user context and keep it private. Never include it in logs, screenshots, evidence archives or Git. The gateway key is generated per stack start and exists only in the affected process environment.

Provisioning passed. The integrated read-only inventory after the first full Edge run counted three active designated accounts, five Courses, six Levels, seven Lessons, nine Passages and eleven Exercises. It contained draft and frozen Passage and Exercise editions. Both Students signed in over the public HTTPS connection, accessed published projections, and were denied Staff data.
