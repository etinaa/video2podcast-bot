# TD20 tester — Step 1 design review

Reviewed the tester/common role rules, SPEC.md, tasks/plan.md, TD20 in tasks/todo.md, brief.md, baseline.md, components.md, data-flow.md, flows.md, api.md, audit.md, and D25. Checked the relevant existing functional steps and feature numbers for F9-F11. Technical task: brief.md is the acceptance source; no requirements.md or new scenarios are needed.

Design finding Q-tester-1 is resolved by the architect's answer and document updates: connection causes take precedence over the elapsed deadline. api.md now defines a testable ordered contract, including the exact-deadline boundary, an early failure, late connection causes, early typed timeout, the Future.get path, and caller interruption. The package-private clock seam supports deterministic developer regression tests without changing the public client contract.

Acceptance coverage and later evidence:

- PIT baseline: repeated unit/mutation investigation remains required. Five passing baseline mutation runs and the forced foreign-log regression do not identify the historical failure or prove parallel runs caused it. audit.md explicitly keeps this acceptance open and requires further diagnosis; do not claim it met from B1 alone.
- Ollama stall: baseline.md supersedes the original late-socket-close explanation. Confirm the cause chain and timing (H1-H3) before applying the rule; reopen design if the observations contradict it. Keep the real-stack test and obtain the required 50 consecutive passes under 16 busy processes. Deterministic boundary/precedence tests guard the fix independently of that acceptance loop.
- Functional timing: F9 requires 20 load repetitions of the existing fresh-answer-wait scenario before a feature-number change. F10 requires observed load failures and recorded lateness before any tolerance change. Only the Analyst may change feature numbers, through the orchestrator; scenario meaning and all scenarios remain. If F9 changes to PT5S, the generic first-timeout stub currently delays only 2000 ms: the Tester must hold it open or delay it beyond the new timeout, as audit.md already requires, and update the elapsed assertion with the Analyst's number. Existing held-response support makes this testable without a new scenario.
- F11: retain hang guards and negative-observation semantics; change TranscriptWorld.WAIT only if load evidence warrants it. No integration-test change is required merely to approve this design.
- Final-code evidence must still include five consecutive mutation runs and three consecutive full verifies without load, three full verifies under 16 busy processes, and the 50-run Ollama check. Maven runs must not overlap. Record commands, code revision, load state, outcomes and logs in comms for the orchestrator's evidence.md. Earlier baseline passes do not replace final-code runs.
- No skips, deletions, automatic reruns, or lowered JaCoCo/PIT gates are allowed.

Design APPROVED. Approval covers the design and testability, not completed acceptance or confirmed hypotheses. No Maven command was run (orchestrator holds the slot). No tests, features, production code or build configuration were changed. Await orchestrator instruction before Step 2.

## Step 1 re-review after approval reset — Q-orchestrator-1

Reviewed Q-orchestrator-1 and its answer, revised api.md T5/R2 and audit.md F1-F7/C2 against brief.md. Checked the existing stall/slow-answer test peers, HealthChecksTest latch peers, DefaultProcessRunnerTest child lifetimes, and EgressProxyTest's half-close guard by source inspection.

APPROVED revised design. T5/F1 now require the partial-body peer to remain open until client closure (60 s cap), with the accepted socket closed in finally and the client-return assertion below 15 s. Therefore waiting for the former 2.5 s server close cannot satisfy the test. F2 likewise requires a held peer or 60 s delay beyond its 15 s bound, with nonblocking teardown. R2 now explicitly preserves this distinction when raising any bound. C2 accounts for F4's held latches and F5's 60 s/30 s children, whose natural completion remains beyond the new 20 s bound; F6/F7 use held/delayed late attempts, and the EgressProxy 5 s guard remains below its 10 s peer close.

Implementation review must check that timing assertions measure client return before finally releases the peer, and that cleanup closes the accepted socket and releases worker resources even on assertion failure. The revised design supplies the required contracts; no open design question remains. Previous acceptance caveats and the H1-H3 diagnosis requirement remain. No Maven was run and no test or production source was changed.
