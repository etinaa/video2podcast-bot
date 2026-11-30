# TD20 audit (read from the code; no Maven run by the Architect)

Rules R1-R4 are in `api.md`. Fixes are ordered by how likely they are to explain the known failures.
"Owner" is who changes the file. Maven evidence from the orchestrator's baseline runs decides the
order and which "conditional" items are needed; this list does not wait for it.

## A. `OllamaLlmClient` timeout classification (revised after the baseline run)

Earlier version of this section blamed a late-waking test thread and said the transport timeout covers
only the headers. Both are wrong or unproven: see `components.md` (C1-C4 confirmed, H1-H3 hypotheses).

What happens: `SummaryConfig` gives the JDK request factory the same read timeout as `callWithin`'s
`Future.get`. Spring's `TimeoutHandler` closes the response body at that deadline, so a stalled body fails
with a plain `IOException` (`RestClientException: Error while extracting response`), which `failure()`
classifies `OTHER`. Whichever timer acts first decides; under load the Spring timer wins. It is a production
defect: `SummaryService.failureOf` gives the user a different failure for `TIMEOUT` and `OTHER`.

Step 1 for the Developer, before any code change (H1-H3): a temporary diagnostic test (not committed) builds
the real stack with a stub that sends headers and a partial body and then stays silent, Spring read timeout
300 ms, client timeout 60 s (so only the Spring timer can fire), and prints the cause chain and the elapsed
time of the failure. Expected: `IOException` chain without `HttpTimeoutException`/`SocketTimeoutException`,
elapsed about 300 ms (H1). Also loop the real stall test 50 times under load and log the chain of every
OTHER (H2). If the chain holds a timeout type, or a failure comes earlier than the deadline, stop and
report to the architect: the rule in `api.md` needs another form.

Fix: `api.md` (`OllamaLlmClient`, "a failure at or after the deadline is a TIMEOUT", injectable clock) with the
deterministic tests T1-T4. The real-stack stall test keeps its stub; it is the acceptance (50 runs under
load), not the guard.

## B. Candidates for the unnamed PIT baseline failure ("1 tests did not pass without mutation")

Ranked. PIT runs the unit tests in 4 parallel minions (`<threads>4`), so it adds CPU load of its own.

| # | Candidate | Why |
|---|---|---|
| B0 | `JobQueueTest.closeStopsATaskThatNeverFinishesWhenInterrupted` and the other `close*` tests | **Seen** in the PIT hunt (run 2, 16 busy processes): `abandonUnfinished` interrupted before it cancelled, so a fast task ended and completed its future with the interrupt's exception, not as cancelled. A real race in `JobQueue`, fixed by D26 (cancel first, then `shutdownNow`; test W10). Not the TD13 message ("1 tests did not pass without mutation" came from B2 in runs 7, 8, 12). |
| B1 | `JobQueueTest.aRuntimeFailureIsLoggedOnceAsAnErrorWithTheOriginalThrowable` | It attaches an appender to the `JobQueue` logger and asserts exactly one ERROR event. Other tests in the same JVM (`JobQueueTest.close*`, `DeferredJobRunnerTest`, `UrlMessageHandlerTest`) interrupt a stuck task with `close()`; the worker then throws `IllegalStateException` and `JobQueue.run` logs "Queued task failed" **asynchronously**, so the event can land in this test's appender. Order and timing differ in PIT, so it fails there and not in Surefire. It also fits "JobQueueTest printed a boom stack trace". |
| B2 | `OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut` | Section A. **Seen** in all four failed hunt runs and alone in three of them, with PIT's "1 tests did not pass without mutation": very likely the TD13 failure (the test exists since TD12), not provable because the TD13 log did not name the test. The PIT acceptance rests on the 5 mutation runs after the fix, not on this attribution. |
| B3 | `EgressProxyTest.anUpstreamThatKeepsAnsweringAfterAClientHalfCloseIsNotCut` (100 ms gaps vs 300 ms idle), `aSlowTunnelDoesNotTimeOutAfterTheHead` (300 ms head timeout) | 3x margins. |
| B4 | `DefaultProcessRunnerTest` (`lingeringPipeHolder...`: 3 s < took < 9 s with a 5 s cleanup budget; others `<10 s`, `<12 s`) | Process start and tree kill under load. |
| B5 | `TranscriptionAssembledTest.theRetryAndTheNextChunkEachGetAFreshAnswerBudget` | 700 ms answers against a 1 s timeout. |

The baseline did not reproduce the PIT failure in 5 runs, so B1 is only a candidate (the hunt did not see the logger failure). Forcing a foreign
ERROR event shows that the test is fragile; it does **not** show that this test was the one that failed PIT's
baseline in TD13. Nobody may report the PIT acceptance as met by it. To find the real one the orchestrator
runs PIT's coverage baseline many times with a tiny `targetClasses`, under load, with verbose output (plan);
the test it names goes to the Developer as a new item.

The Developer still makes B1 robust deterministically (no waiting): in `JobQueueTest`, first write the red
test: before the `failing` task of `aRuntimeFailureIsLogged...`, run a task that throws a different
`RuntimeException` on a second `JobQueue` and wait for its future; the appender attached by the test then
holds two ERROR events and the old `hasSize(1)` fails every time. Then apply F3 (filter by
`isSameAs(thrown)`): the same test turns green. Keep that "foreign error is ignored" test as a permanent regression. If the old assertion does not go red,
B1 is not even fragile: say so. Then fix the rest of B (B3-B5) on the same terms: fragile, not proven.

## C. Fixes

### Developer (`src/main`: `OllamaLlmClient` only; `src/test`)

- **F1** `OllamaLlmClient` (`src/main`) and its unit tests T1-T4 of `api.md`. Then the real stall test (T5):
  **required**, not optional: the stub holds the connection open until the client closes it (cap 60 s), the
  accepted socket is closed in `finally`, no 2.5 s sleep; bound 15 s. Without it, raising the bound from 2 s
  would let a client that waits for the server's close at 2.5 s pass (it also reports TIMEOUT under rule 3b).
  Acceptance: 50 runs in a row under load.
- **F2** `aSlowAnswerTimesOutAfterTheConfiguredTimeout`: 300 ms against a 3 s WireMock delay. After F1 this is
  also classified correctly when late; still make the late answer unreachable (R1): held-open raw-socket stub
  or a 60 s delay if `server.stop()` does not wait for it (**required**: the bound 15 s must be below the peer's own end, R2).
- **F3** (B1) `JobQueueTest.aRuntimeFailureIsLogged...`: keep only events whose throwable is
  `isSameAs(thrown)` and assert exactly one of them; ignore other ERROR events (R4). Check the other
  `ListAppender` users (`HealthChecksTest`, `UrlMessageHandlerTest`, `DefaultProcessRunnerTest`/`LogCapture`)
  for the same sharing and filter them the same way where the logger is shared with a background thread.
- **F4** `HealthChecksTest` upper bounds `<3500 ms` and `<5 s` become 15 s (the probe holds for ever,
  so any bound below the 30 s test timeout detects a hang).
- **F5** `DefaultProcessRunnerTest` (revised after the final series, Q-orchestrator-5). The product's own worst
  case is about 6 s (1 s timeout + the 5 s `CLEANUP_BUDGET`, a single deadline for kill, wait and joins), so R2's
  10x gives **60 s**, not the 20 s of the first draft (it failed once, 21.95 s, in a loaded run with sleep and
  thermal throttling around it; the cause is not proven). Three tests change: `timeoutKillsTheWholeTree`,
  `lingeringPipeHolderReturnsWithinTheCleanupBudget` and the watchdog test `aWatchdogFailureKillsTheProcessAndIsThrown`
  (the one with `sleep 30` and the `< 20 s` bound, line about 291): the peer sleeps **120 s**, the upper bound is
  **60 s** (below the peer's end by 2x, above the worst case by 10x). The lower bound (`> 3 s` in the lingering
  test) and the tree-death assertion (50 x 100 ms poll) stay. A leaked peer must not outlive the test: each of the
  three kills its child in a `finally` (`killOrphan(pidFile)`; for the watchdog test use `sh("sleep 120 & echo $! > pid; wait")` so a pid file exists), and
  `interruptKillsTheWholeTreeAndKeepsTheFlag` (peer `sleep 60`, run timeout 60 s) gets the same `finally`. A runner bug that
  waited for the child would take 120 s and fail the 60 s bound; no wall-clock bound is immune to a stall of 60 s.
  PIT: a mutant that makes the runner wait for the child hangs for the peer's 120 s only in theory: PIT's default
  test timeout (about 1.25x the normal time plus 4 s, `pom.xml` sets none) ends it as TIMED_OUT, which counts as
  killed, so a longer peer does not slow the mutation run beyond that timeout; the orphan `sleep 120` of such a
  mutant ends by itself after at most 120 s. Not raised: `aSlowProcessIsWatchedAboutEveryQuarterSecondAndStillTimesOut`
  (`calls.get()` between 2 and 5 in a 1 s run) is a count in a time window, not a plain lower bound: a stall of
  half a second inside the 1 s gives fewer polls and fails it (R2's "a lower bound is safe" does not hold for a
  count). Developer: make it stall-tolerant, either timeout 4 s with `isBetween(8, 20)` or a lower bound of 1 if PIT
  still kills the interval mutants with it; check with a mutation run.
- **F6** `TranscriptionAssembledTest.theRetryAndTheNextChunkEachGetAFreshAnswerBudget`: timeout 3 s, the two
  answers 300 ms (10x), the first attempt held open (R1, 60 s delay or raw socket); lower bound
  `timeout + 600 ms`. The meaning (a fresh wait per attempt) stays. `twoDelayedAnswers...` (300 ms vs
  1500 ms): late delay 60 s.
- **F7** ratio sweep, same rule (delay at least 10x the timeout): `WhisperClientTest` (lines about 324,
  379, 419: 200 ms vs 1500-2000 ms), `OllamaProbeTest` (200 ms vs 1500 ms): late delay 60 s or held open (R1).
  `EgressProxyTest`: half-close test idle 1 s with 100 ms gaps; head test `aSlowTunnel...` head
  timeout 2 s and the sleep 2.5 s.
- **F8** `UrlMessageHandlerTest.aStatusMessageThatNeverArrives...`: wait on a latch set when the gateway
  enters `send` before the 300 ms sleep (a descheduled sender thread must not get past its 50 ms).
  Low risk; do it if the baseline shows it.
- **F0** (all of the above): no test is skipped, deleted, or retried; PIT/JaCoCo gates unchanged.

- **F12** (D26, production defect found by the baseline, T11 flake) `JobQueue.withdraw` and the
  `UrlMessageHandler` catch as in `api.md`, tests W1-W5. Files: `src/main/.../job/JobQueue.java`,
  `bot/UrlMessageHandler.java`, `src/test`. Update the Javadoc of `size()`. Do not change `DeferredJobRunner`.
  The Developer waits for the approvals of Developer, Tester and orchestrator before touching these two files.

### Tester (`src/it`)

- **F9** T9 "Each attempt receives a fresh answer wait": WHISPER_TIMEOUT PT1S against 700 ms answers
  leaves 300 ms of margin; this is the T19 failure. The harness cannot widen it without changing the
  numbers in the scenario. Order: (1) the Tester runs that scenario 20 times under load; (2) if it
  fails, **the orchestrator calls the Analyst for numbers only**, see below.
- **F10** `FailureModeSteps` deadline checks (`HEALTH_TIMEOUT + 1500 ms`): the 1500 ms is the scenario's own
  tolerance ("plus 1 second and a 500 millisecond test scheduling tolerance"). Same order: measure
  first; widen in the feature only if it fails under load.
- **F11'** (Tester) the T11 scenario "Stop before media work when Telegram rejects the queued acknowledgement": no change to its steps; 20 runs under load after F12.
- **F11** check, no change expected: `PipelineWorld.WAIT` 30 s and `TranscriptWorld.WAIT` 15 s are hang
  guards (fine); `BoundedDownloadSteps` `<20 s`, `DeferredSupport` 1 s registration check (compares two
  `Instant.now()` calls taken together, no wait), `DeliveryConcurrencySupport.remainsAbsent` (a
  "nothing happens" check, R3). Raise `TranscriptWorld.WAIT` to 30 s for parity if any load run times out there.

### Feature numbers (only if F9 or F10 fails under load; meaning stays, no scenario removed)

`src/features/T9-transcription.feature`, scenario "Each attempt receives a fresh answer wait" (line 209):

- `WHISPER_TIMEOUT is "PT1S"` becomes `"PT5S"`;
- the two `after 700 milliseconds` become `after 500 milliseconds` (10x below the timeout, R1; the first
  attempt is "exceeds the answer timeout": it must be held open or delayed far beyond 5 s, Tester's choice);
- `despite total elapsed time exceeding 1 second` becomes `exceeding 5 seconds`
  (`MediaAssertionSteps.freshWait`, `Duration.ofSeconds(1)` becomes 5).

Check: total about 5 + 0.5 + 0.5 = 6 s, more than one timeout, so the scenario still shows that the
total exceeds one answer timeout while each attempt gets its own wait. Cost: the scenario runs about 5 s
longer. (An earlier draft used PT4S and 1500 ms: 2.7x, which broke R1.)

F10, if needed (three steps in `T16-failure-modes.feature`, lines 32, 103, 191): the tolerance "500 millisecond"
in `HEALTH_TIMEOUT plus 1 second and a 500 millisecond test scheduling tolerance` grows, the step regex and the
`plusMillis(1500)` constants (4 places in `FailureModeSteps`) follow. No other `.feature` number changes.

Does the scenario still prove its point? The scenarios check that a probe that does not answer is cut at
`HEALTH_TIMEOUT` (PT1S) and the user is told within about that time, not after an unbounded wait. The bound
is `timeout + 1 s + tolerance`. With 500 ms it is 2.5 s; with 5 s it is 7 s. Both separate "cut at the
deadline" from "never cut" (a hang or the 10-minute service timeouts), so the point stands. The wider
bound no longer catches an overrun of a few seconds (a probe cut at 3 s would pass). So widen as little
as the load runs need: try "2 second" (bound 4 s) first and "5 second" only if that still fails; the
Tester reports the largest observed lateness in `comms/` so the number is justified by data.

## C2. Check of every raised bound (R2: the peer must not end the call before the bound)

| Test | Raised bound | Peer's own end | Verdict |
|---|---|---|---|
| F1 stall test | 15 s | stub sleep 2.5 s then close; product worst case 0.5 s, 10x = 5 s | **change the stub**: hold until client close, cap 60 s |
| F2 slow answer | 15 s | WireMock delay 3 s | **change**: held open / 60 s delay |
| F4 `HealthChecksTest` | 15 s | probe waits on a latch released only in `finally`; product worst case timeout 0.2 s + `GRACE` 1 s = 1.2 s, 10x = 12 s | ok |
| F5 `timeoutKillsTheWholeTree` | 60 s | child `sleep 120`; product worst case about 6 s (10x = 60 s); leaked child killed in `finally` | **change from 20 s / `sleep 60`** |
| F5 `lingeringPipeHolder...` | 60 s upper, 3 s lower | orphan `sleep 120`; the shell exits at once; worst case 5 s budget | **change** |
| F5 watchdog test (line about 291) | 60 s | `sleep 120` (with a pid file for the `finally` kill); worst case about 6 s | **change** |
| F5 `aSlowProcessIsWatched...` | count 2..5 in 1 s | none: it is a count in a time window | **exposure**, make stall-tolerant (see F5) |
| F6/F7 Transcription, Whisper, OllamaProbe | lower bounds, no upper | late attempt 60 s / held open | ok |
| F7 `EgressProxyTest` half-close | `assertTimeoutPreemptively` 5 s stays | upstream sleeps 10 s; product worst case idle 0.3 s, 10x = 3 s, bound 5 s | ok, do not raise (the peer ends at 10 s) |

## D. Final runs (unchanged from the brief)

Five mutation runs and three full `./mvnw verify` runs without load; three full runs under 16 busy
processes; `OllamaLlmClientTest` 50 times in a row under load; no overlap of Maven runs.
