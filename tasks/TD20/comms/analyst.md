# TD20 Analyst — feature numbers only

Read analyst/common role rules, SPEC.md, tasks/plan.md, TD20 in todo.md, and TD20 working documents. Brief answer 3 authorizes this limited change after F9's loaded failure (baseline.md: both 700 ms answers missed the 1 s deadline). The requested numbers agree with audit.md "Feature numbers" and R1.

Changed only T9 scenario "Each attempt receives a fresh answer wait": WHISPER_TIMEOUT PT1S → PT5S; both 700 ms answers → 500 ms; total elapsed assertion exceeding 1 second → exceeding 5 seconds. The scenario still proves that the timed-out first attempt, successful retry and next chunk get separate answer waits: nominal total exceeds 5 + 0.5 + 0.5 = 6 s while each successful answer takes a tenth of its timeout. No scenario was added or removed; no requirements.md was created.

Checked all feature timing references and the F9/F10 evidence: no other scenario needs a number change. Other T9 timeout/failure scenarios do not use the two 700 ms successful answers. F10's maximum observed lateness was 87 ms against its existing 1.5 s allowance, with all four measured cases passing; its three feature steps remain unchanged. T11 keeps its position-1 assertion; its queue fix belongs to the Developer.

Tester handoff: MediaAssertionSteps.freshWait currently matches "exceeding 1 second" and checks Duration.ofSeconds(1); update both to 5 seconds. Keep the first attempt held open or delayed far beyond 5 s (the former 2 s stub cannot implement this scenario after the change). These src/it changes belong to the Tester, as specified in audit.md.

Verification: static comparison against HEAD confirms exactly the four requested value edits in this scenario, identical scenario names/count/order, and no other feature diff. git diff --check for the feature passed. No Maven command was run; runtime/load verification remains with the Tester/orchestrator.
