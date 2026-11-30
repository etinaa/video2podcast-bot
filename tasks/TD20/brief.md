# TD20 brief

## Owner's words

2026-11-30: "начни TD20" (the task was already in the backlog).

## Questions and answers

1. Task type? Owner: "Technical + Tester": Architect, Developer, Tester, both reviewers; no Analyst, no new Gherkin.
2. What is "CPU load"? Owner: 16 busy processes (one per core); under them three full `./mvnw verify` runs in a row pass, and the OllamaLlmClientTest test passes 50 times in a row. Maven runs do not overlap. The five mutation runs and three full verify runs without load stay.
3. May numbers in `.feature` files change (T9 "Each attempt receives a fresh answer wait": PT1S vs 700 ms)? Owner: call the Analyst only if the Architect or the Tester shows there is no other way, only to change numbers; the meaning stays, no scenario is removed.
4. The task entry below, including the orchestrator's addition (no skipped, deleted or auto-rerun tests, no lowered gates). Owner: "да, записывай".
5. 2026-11-30, during implementation: the T11 flake found by the baseline looks like a production defect (a rejected submission keeps counting in the queue, Q-tester-2). Where is it fixed? Owner: "Исправить в TD20": JobQueue and UrlMessageHandler are added to the files; only the accuracy of the position changes for the user.

## Type and roles

Technical task. Roles: Architect, Developer, Tester, reviewer-claude, reviewer-codex. Analyst only on demand (answer 3). Design approvals: developer, tester, orchestrator. Evidence: the Developer and the Tester collect commands and results in `comms/`; the orchestrator writes `evidence.md`.

## Agreed task

- [~] **TD20 [debt]: Find and fix flaky tests** (S)
  - Why: in TD13 the first mutation run stopped on "1 tests did not pass without mutation" (PIT did not name the test; `JobQueueTest` printed a "boom" stack trace). In T19 the T9 scenario "Each attempt receives a fresh answer wait" timed out once while two Maven runs overlapped, and passed alone.
    In TD16 the full `./mvnw verify` failed once on `OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut` (expected TIMEOUT, got OTHER after 2.54 s: the 500 ms read timeout did not fire before the stub server closed the socket at 2.5 s); it passed 8 runs alone and the next full verify.
    The same Ollama test failed again in a TD17 unit run.
  - Type: technical task (owner, 2026-11-30): Architect, Developer, Tester, both reviewers; no new Gherkin. The Analyst joins only if numbers in a `.feature` must change; the meaning of scenarios stays, none is removed.
  - Acceptance:
    - The test that failed PIT's baseline is identified (repeated `./mvnw verify -Pmutation -Dno-it` and repeated unit runs) and fixed, or shown to be caused by parallel runs.
    - `aStallAfterTheHeadersAndPartialBodyTimesOut` passes 50 times in a row under CPU load: the cause is found and the client or the test is fixed, so that a timeout firing late still classifies as TIMEOUT or the stub holds the socket open until the client gives up.
    - (added by the owner, 2026-11-30) A submission whose queued message Telegram rejected stops counting toward the queue position at once, also while a long job runs ahead of it; the T11 scenario "Stop before media work when Telegram rejects the queued acknowledgement" keeps its assertion.
    - Time-based waits in functional tests that fail under CPU load are made independent of machine speed, or the cause is recorded in `docs/decisions.md`.
    - CPU load means 16 busy processes (one per core). Maven runs do not overlap.
    - On the final code, in a row: five mutation runs and three full `./mvnw verify` runs pass without load, and three full `./mvnw verify` runs pass under the load.
    - No test is skipped, deleted or rerun automatically, and no gate (JaCoCo, PIT) is lowered.
  - Verify: the runs above, recorded in `tasks/TD20/evidence.md`.
  - Depends on: TD2, TD6, T19
  - Files: `src/test`, `src/it` (Tester), `pom.xml` if needed, `summary/OllamaLlmClient.java` if the cause is in the client, `job/JobQueue.java`, `bot/UrlMessageHandler.java`, `docs/decisions.md`, `src/features` (Analyst, numbers only, if needed)

