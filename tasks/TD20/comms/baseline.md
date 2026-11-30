# TD20 baseline (orchestrator, commit ed4eff0, separate worktree)

- Unit runs (`verify -Dno-it`) under 16 busy processes: 5/5 pass.
- Mutation runs without load: 5/5 pass, 1478-1480 of 1607 killed (92%). The PIT baseline failure did not reproduce.
- Full `verify` under 16 busy processes, run 1 (unit phase done, IT phase still running when this was written): `OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut` FAILED, expected TIMEOUT but was OTHER, 2.536 s. Log excerpt (surrounding WARN lines of OllamaLlmClient, all on `main`):

      10:50:40.881 ... HTTP/1.1 header parser received no bytes      (an earlier test)
      10:50:41.431 ... RestClientException: Error while extracting response for type [OllamaApi$ChatResponse]   (0.55 s later)
      10:50:43.452 ... ResourceAccessException: I/O                  (the next test; 2.02 s later)

## What this says about the hypothesis in audit.md section A

The OTHER was logged about 0.5 s after the previous line and 2.0 s before the next test: at the 500 ms deadline, not at the stub's close at 2.5 s. The 2.5 s is the test's executor `close()` waiting for the stub's sleep; a passing run has the same duration, so the elapsed time proves nothing.
So "the thread woke after the stub closed the socket" does not fit. What fits: two 500 ms timers race inside the client. `SummaryConfig` sets `factory.setReadTimeout(config.timeout())`, the same value as `callWithin`'s `Future.get`. Spring's `JdkClientHttpRequest$TimeoutHandler` (spring-web 7.0.10) acts on the body too (see the class); when it closes the body first, the read fails with an IOException wrapped in RestClientException, and `failure()` finds no timeout type: OTHER.
Consequences if so: F1 (holding the socket open) would not fix it, D25 is wrong, and it is a production defect too (a real Ollama stall can be reported as SUMMARY failed instead of TIMEOUT). This inference still needs confirmation by the cause chain of the exception (a focused loop under load).

Checked by bytecode (spring-web 7.0.10): the TimeoutHandler runs completeOnTimeout(read timeout) and then, if the response already arrived, calls body().close(). So the body IS bounded by the read timeout; audit.md section A "Not a cause" and the Javadoc of callWithin are wrong on this point. The two-timer race as the cause of this failure is still an inference until a run shows the cause chain.

Full `verify` under load, run 1 finished (599 s): the Ollama test is the only failure (1 of 1234 unit tests); 689 IT with 0 failures, 593/593 scenarios. T9 "Each attempt receives a fresh answer wait" passed in this one run.

Full `verify` under load, run 2 finished (592 s): 1234 unit tests pass (Ollama test included); 689 IT with 1 failure: scenario "Stop before media work when Telegram rejects the queued acknowledgement" (T11, 0.967 s): `expected: "Queued: position 1" but was: "Queued: position 2"` at PipelineAssertionSteps.java:630, step T11-summary-flow.feature:234. Likely the second submission arrived before the rejected one had left the queue; whether that is a test race or a product race is not established. T9 "fresh answer wait" passed again. Log: scratchpad td20/base-verify-load-2.log lines 11198-11216.

## Measurements F9, F10 (orchestrator, worktree at ed4eff0, 16 busy processes, tester's measure.py)

- F9: the T9 scenario failed in run 1 of the planned 20 (the script stops at the first failure): "Whisper did not answer in time" for both attempts of chunk-000, i.e. the 700 ms answer missed the 1 s timeout in a cold JVM; then the job had failed and the step waited 30 s for the transcript. It had passed in both loaded full verify runs.
- F10: 5 samples, bound 1.5 s over the timeout; lateness 12, 12, 87, 37, 15 ms. Maximum 87 ms, 1.41 s under the bound. All 4 cases passed (one run). No change needed for F10.
- measure.py rejects the F10 run and would reject a passing F9 run because the report lists the 594-597 filtered scenarios as skipped; the samples above are taken from the log. The check needs fixing before it is used again.

## PIT coverage baseline hunt (orchestrator, worktree at ed4eff0, targetClasses = StderrClassifier, 16 busy processes)

21 completed runs of the planned 25 (then stopped to free the slot; the 10 runs without load were not made): 17 pass, 4 fail (runs 2, 7, 8, 12).
- `OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut` is in all four; in 7, 8 and 12 it is the only one, with PIT's "1 tests did not pass without mutation", the TD13 message. The test exists since c5e0e3a (TD12, 2026-11-24), before TD13's failed run. The TD13 log did not name its test, so that this was the one is very likely but cannot be proven.
- `JobQueueTest.closeStopsATaskThatNeverFinishesWhenInterrupted` also failed in run 2: `stuck` was completed with IllegalStateException(InterruptedException), not cancelled. Cause by the code: `abandonUnfinished` interrupts (`shutdownNow`) before it cancels, so a fast task ends and completes its future with the interrupt's exception first. Breaks JobQueue's contract ("cancelled if the queue is stopped before the task could finish"); candidate B1 (logger) was not seen.
- "boom" in JobQueueTest output is printed in every run by a test that throws an Error on purpose; it is not a symptom.

## Final series, attempt 1 (4558570): STOPPED, not valid as acceptance

Passed: mutation 5/5 (1507-1509 of 1639, 92%), verify 3/3, loaded verify 1 and 2. Failed: loaded verify 3, `DefaultProcessRunnerTest.timeoutKillsTheWholeTree`, 21.95 s against the new 20 s bound (normally about 1 s; the bound was 12 s before TD20). The 50 stall runs were not reached.
Environment: the orchestrator did not keep the Mac awake. `pmset -g log` shows idle and maintenance sleeps inside the series (13:36-14:02, in mutation-3, 2058 s; 15:14-15:36, in verify-load-2, 1892 s), and the failed run (15:40:24-15:41:43) ran wholly in DarkWake, which ended at 15:41:57 with "Dark Wake Thermal Emergency". No sleep falls inside the failed test (about 15:41:11-15:41:43). So heavy throttling is a likely cause, NOT a proven one. Runs with sleep in them do not count: the whole series is repeated under `caffeinate`, after the test is examined.

Follow-up: DefaultProcessRunnerTest 50 times under 16 busy processes with sleep prevented (caffeinate): 50/50 pass; timeoutKillsTheWholeTree min 1.13 s, median 1.15 s, max 3.82 s. The 21.95 s did not reproduce in a machine that stays awake; the cause stays unproven (developer.md).
