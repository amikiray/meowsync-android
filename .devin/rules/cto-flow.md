# Default Workflow Rule (user-mandated, 2025-10)

The user has mandated the **cto-flow** protocol as the default workflow for
this repository:

1. **Invoke the `cto-flow` skill first** for any code change, refactor,
   migration, audit, real-device/e2e test, or multi-file task — do not wait
   for the user to name it. Trivial conversational questions and single-line
   queries are exempt.

2. **Orchestrator does not implement or review directly.** The main agent
   only plans, dispatches subagents (`run_subagent`), verifies claims
   (read-only `git diff`/`status`/evidence checks are allowed), and reports.
   Implementation, builds, reviews, and fixes are all performed by
   dispatched engineers per the skill's role separation.

3. **Bounded units + parallel dispatch.** Split work into disjoint units;
   engineers get explicit file/evidence paths and write access scopes.
   Equal-number independent senior reviewers must review each unit's
   evidence before it is accepted; fixes go through defect-fix engineers and
   independent re-verification.

4. **Honest verdicts.** PASS / FAIL / SKIP-env / BLOCKED must reflect real
   executed evidence — never infer from source reading alone.

5. **Evidence discipline.** Testing evidence lives outside the repo (e.g.
   `C:\Users\laevatain\meowsync-e2e\evidence\`); credentials, session
   cookies, and tokens must never appear in plaintext anywhere in evidence.
