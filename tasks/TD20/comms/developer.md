H1-H3 diagnostic ready: src/test/java/com/video2podcast/summary/Td20DiagnosticTest.java (temporary, untracked). Run: ./mvnw test -Dtest=Td20DiagnosticTest -Dno-it (check flags; jacoco/pmd may need skipping)

# H1-H3 diagnosis (developer, code at ed4eff0 + design commit, diagnostic test removed)

Stub: headers + 24 body bytes of Content-Length 1000, then silence (6 s).
Without load: springTimerOnly (Spring read timeout 300 ms, client timeout 60 s): reason=OTHER elapsedMs=307.
Cause chain (identical in every OTHER, 11 in total: 2 without load, 9 under load):
  LlmException(OTHER) <- ExecutionException <- RestClientException "Error while extracting response ..."
  <- HttpMessageNotReadableException "JSON parse error: closed" <- JacksonIOException "closed"
  <- IOException "closed" <- IOException "fixed content-length: 1000, bytes received: 24" <- IOException "subscription cancelled"
  No HttpTimeoutException / SocketTimeoutException anywhere.
Real stall loop (500 ms): without load 1 OTHER in 20 (run 19, 505 ms); under 16 `yes` (3 x 20 runs) 6 OTHER in 60
  (504-507 ms) + 3 of 3 H1 OTHER (305-309 ms).
Elapsed of every OTHER is >= the configured timeout (300/500 ms) by 4-9 ms; none earlier.
Verdict: H1 holds (no timeout type in the chain), H2 holds (flaky also without load, more often under load),
H3 holds on 11 failures (never earlier than the deadline; the Spring timer is created after `start`).
Nothing to reopen. Slot released: no Maven, no `yes` process left (pgrep -x yes = 0), Td20DiagnosticTest deleted.

# F1-F8 implemented (no Maven run: not compiled, not formatted, no test executed)
- F1 OllamaLlmClient: package-private ctor with LongSupplier; failedAt recorded by the call thread (AtomicLong, Long.MIN_VALUE = none); failure(e, atDeadline): connection type first, then at/after deadline, then timeout type, then OTHER; Javadoc corrected. Tests T1-T4 in OllamaLlmClientTest (fake clock; boundary 0/SECOND, SECOND-1, SECOND+5, start offset 5 s, Connect/HttpConnectTimeout late, HttpTimeout early). T5: stub held open until `release` (cap 60 s, counted down in finally), bound 15 s.
- F2 60 s WireMock delay, bound 15 s (if server.stop() waits for the delay the run will show it).
- F3 JobQueueTest: a foreign failure on a second JobQueue before the real one; filter by throwable identity. UrlMessageHandlerTest: first log test filters by its own job id.
- F4 HealthChecksTest bounds 15 s. F5 DefaultProcessRunnerTest bounds 20 s (peers sleep 60/60/30 s).
- F6 TranscriptionAssembledTest: timeout 3 s, answers 300 ms, late 60 s, lower bound timeout+600 ms; twoDelayed late 60 s.
- F7 WhisperClientTest answerTimeout and probe delay 60 s (interruptIsRestored left: it interrupts at once); OllamaProbeTest 60 s; EgressProxyTest: slow tunnel head timeout 2 s, sleep 2.5 s; half-close "keeps answering" idle 1 s, gaps 100 ms, 20 chunks.
- F8 UrlMessageHandlerTest: waits until the sender is inside send (`blocked`), then sleeps 1 s.
Not touched: JobQueue.java, UrlMessageHandler.java (waiting for the Q-tester-2 contract). No new red-first run was possible for F3; the red check (old hasSize(1) fails with the foreign event) needs a Maven run.

# F12 implemented (no Maven; JobQueue and OllamaLlmClient compile with plain javac, tests not compiled)
- JobQueue: one private lock; `open` Map<future, Entry{running,counted}> + `counted`; `withdraw` (not running: remove+release+cancel(false) in one step; running: release only); worker claim under the lock (no entry = return, complete nothing); `finally` removes+releases under the lock, completes outside; `close()` sweeps after graceful termination and after shutdownNow (copy, release, clear, cancel). `size()` = counted. Javadoc updated.
- UrlMessageHandler: `queue.withdraw(future)` before `statusId.completeExceptionally(e)` in the queued-send catch.
- Tests: JobQueueTest W1 (not started), W2 (running), W3 (finished/foreign/closed), W7+W8b (abandon close with withdrawn running task), W8a (graceful close), W9 (dependent calls size/submit); UrlMessageHandlerTest W4 (held worker, position 2 not 3), W5 (idle queue, position 1). W6 is covered by W1 (`isCancelled()` right after withdraw).
Ready to run: `./mvnw spotless:apply` then `./mvnw test` (unit only). Waiting for the slot. Expected first-run risks: formatting (spotless), PMD on the new nested class/field, W4 `containsExactly` on gateway.calls, WireMock `server.stop()` with the 60 s delays (F2/F6/F7).

# Checks run (developer, Maven slot, code of the working tree on top of the design commits)
Formatting: `./mvnw spotless:apply -DspotlessFiles='.*src/(main|test)/.*'` (src/it untouched by me).
1. `./mvnw verify -Dno-it -Dspotless.check.skip=true`, run 1: 1250 unit tests pass, then PMD failed: OllamaLlmClient `catch (Throwable)` (AvoidCatchingGenericException). Fixed without a suppression: the call records `failedAt` in a `finally` when it did not answer.
   Run 2 (no load): BUILD SUCCESS, 1250 tests, 0 failures, 0 skipped, JaCoCo "All coverage checks have been met", PMD and SpotBugs clean (60 s).
2. Under 16 `yes` processes (confirmed 16 at start, 0 after; script kills them in a trap), `-o -q -Dno-it`, one Maven run per iteration, no overlap:
   - `OllamaLlmClientTest#aStallAfterTheHeadersAndPartialBodyTimesOut` x 50: 50 pass, 0 fail.
   - `OllamaLlmClientTest + JobQueueTest + UrlMessageHandlerTest` x 20: 20 pass, 0 fail (64 + 22 + 30 tests per run, 0 skipped; surefire XML checked).
   Logs: scratchpad `stall-N.log`, `trio-N.log`, `load.summary`, script `loadrun.sh`.
3. Red side (copy of the tree in scratchpad `red/`, old behaviour put back in main: no deadline rule, no `withdraw` call in UrlMessageHandler, `shutdownNow` before the cancel in JobQueue, logger test without the throwable filter), same three classes, 5 failures:
   - T1 `anIoFailureAtTheDeadlineIsATimeout`, `anIoFailureAfterTheDeadlineIsATimeout`: FAIL (OTHER instead of TIMEOUT).
   - W4 `aRejectedQueuedMessageBehindARunningJobDoesNotInflateTheNextPosition`: FAIL (position 3).
   - W10 `anAbandoningCloseCancelsTheRunningTaskBeforeInterruptingIt`: FAIL.
   - JobQueue logger `aRuntimeFailureIsLoggedOnceAsAnErrorWithTheOriginalThrowable` (old assertion, foreign event present): FAIL (2 errors instead of 1).
   - W5 `aRejectedQueuedMessageOnAnIdleQueueLeavesTheNextPositionAtOne` did NOT fail against the old code: on an idle queue the worker usually consumes the failed job before the next link arrives; the window cannot be forced without holding the worker, which is W4. W5 is a regression guard in the T11 shape, not a proof; W4 and the Tester's loaded T11 runs carry the proof.
Not run by me: the full IT, the 5 mutation runs, the three full verifies (orchestrator). New PIT survivors unknown until the mutation runs (possible equivalent mutant: `failed != NO_FAILURE` in OllamaLlmClient, and the `counted` guards in JobQueue).
Slot released; no yes process left.

# Round 2 plan (tests only; NOTHING under src edited yet, waiting for the orchestrator's go)
1. codex, graceful close vs the fixture's 200 ms shutdown wait (`JobQueueTest`):
   - `aGracefulCloseAfterAWithdrawalLeavesNothingPending`: keep `first`, `release.countDown()`, then `first.get(10, SECONDS)` BEFORE `queue.close()` (the worker is idle when close runs, so the 200 ms cannot run out); the assertions stay.
   - `withdrawingAFinishedAClosedOrAForeignSubmissionChangesNothing`: same: keep the future of `hold(...)`, `release.countDown()`, `get(10 s)`, then `close()`. (Its assertions hold either way, but it must exercise the graceful path, not by luck.)
   - Checked, no change needed: W10 and `aWithdrawnRunningTaskIsCancelledByAnAbandoningClose` use their own queue with 50 ms ON PURPOSE (they need the abandon path; the task sleeps 60 s / never ends, so the 50 ms can not matter). `UrlMessageHandlerTest` W4/W5: the fixture queue (100 ms) is closed in tearDown after the test has awaited `edits` (10 s bound), so nothing is still running. W1, W2, W9: no close, only `get(10 s)`. OllamaLlmClientTest T1-T4: fake clock, no waits; the stall test keeps its 15 s bound and a 60 s hold.
2. Surviving mutants in `JobQueue`:
   - `removed call to Map::clear` in `cancelUnfinished`: NOT equivalent. After release + cancel, `size()` reads `counted`, so only `withdraw` sees the map: after an abandoning `close()`, `withdraw` of a still-queued, never-withdrawn submission would return true (entry present, not running) instead of false. New test (no sleeps): own queue, 50 ms; first task never ends, `queued = submit(...)` behind it; `close()`; `assertThat(closing.withdraw(queued)).isFalse()` (and `queued.isCancelled()`). Kills the mutant.
   - `removed call to cancelUnfinished` in `close()` (the graceful `else`): equivalent by construction: `awaitTermination` returns true only when every task's `run` has returned, i.e. after its `finally` removed its entry; a queued task is either run (entry removed) or withdrawn (entry removed at withdraw); so `open` is empty and the sweep has nothing to cancel. Not reachable with any input, same as `abandonUnfinished`'s sweep after `shutdownNow` is reachable. It is kept as the safety net D26/api.md ask for ("kept so nothing can stay pending"); I will say so in a comment next to it and, if PIT still flags it, add it to the documented equivalent mutants in `docs/architecture/mutation-testing.md` only if the orchestrator/architect agree (no gate lowered). Alternative if you prefer no dead code: drop the `else` sweep; I do not recommend it against D26.
3. Imports (Claude's suggestion): `JobQueueTest` imports `java.util.concurrent.atomic.AtomicBoolean`; `OllamaLlmClientTest` imports `java.util.function.LongSupplier` and `java.util.concurrent.atomic.AtomicInteger` for the new `clock` helper (other fully qualified names of that file stay, not mine).
Also noted from the reviews: W5 is a regression guard, not proof (already in this file); the loaded 20-run evidence covers the three classes, the raised bounds of the other test classes were only in the unloaded full verify (the final loaded full verifies of the orchestrator cover them).

# Round 2 done (tests only; src/main byte-identical: md5 of all src/main/java/com/video2podcast/*/*.java unchanged before/after, checked)
- JobQueueTest: `aGracefulCloseAfterAWithdrawalLeavesNothingPending` and `withdrawingAFinishedAClosedOrAForeignSubmissionChangesNothing` now `get(10 s)` the held task before `close()` (graceful path guaranteed, no race with the 200 ms wait); new `anAbandoningCloseForgetsAQueuedSubmissionThatWasNeverWithdrawn` (own queue, 50 ms, never-ending first task, queued second: after close `isCancelled()`, `withdraw(queued)` false, size 0) to kill "removed call to Map::clear". `AtomicBoolean` imported; `LongSupplier`/`AtomicInteger` imported in OllamaLlmClientTest.
- Other new tests checked against R1/R2: no change needed (reasons in "Round 2 plan" above).
- Mutant "removed call to cancelUnfinished" in the graceful branch of `close()`: equivalent, not killable: `awaitTermination` returns true only after every task's `run` returned, and `run`'s finally removed its entry; queued tasks either ran or were withdrawn (entry removed at withdraw), so `open` is empty. src/main stays unchanged, so no code comment was added; if PIT still flags it, the options are: document it as an equivalent mutant (needs architect/orchestrator OK) or drop the else branch (against D26).
- `./mvnw spotless:apply` (scoped) then `./mvnw verify -Dno-it -Dspotless.check.skip=true`: BUILD SUCCESS, 1251 tests, 0 failures, 0 skipped, JaCoCo met.
- JobQueueTest (23 tests) x 20 under 16 yes processes: 20 pass, 0 fail. yes processes: 0 left. Slot released.

# Final series attempt 1: DefaultProcessRunnerTest.timeoutKillsTheWholeTree 21.95 s (read-only analysis, no Maven, no edit)
Read: DefaultProcessRunner.java (all of it), the test, verify-load-3.log (scratchpad td20/final-1-stopped), my last surefire XML.

## What the product bounds (PROVEN by reading the code)
After `run` starts, the time to a TIMEOUT result is: `Child.start` + 1 s (the timeout; `awaitExit` polls 250 ms, `waitFor(min(left,250 ms))`) + `killAndCleanUp`. `killAndCleanUp` takes ONE deadline = now + 5 s (CLEANUP_BUDGET) BEFORE `killTree`; `child.waitFor(max(0, deadline-now))`, `join(out, deadline)`, `join(err, deadline)` all use that same deadline, and `Thread.join(ms)` / `Process.waitFor(t)` are bounded. `child.close()` does not wait (BufferedInputStream.close is not synchronized with the blocked read). So by design the whole call takes at most about start + 1 s + 5 s + the time of `killTree`, i.e. about 6 s. 21.95 s cannot come from the waits the code controls: they add up to 6 s.
## What is NOT bounded in the product (PROVEN: no timeout exists there; whether one of them stalled: UNKNOWN)
1. `new ProcessBuilder(args).start()` (fork/posix_spawn + jspawnhelper exec; first use in the JVM also loads the Process classes). It runs BEFORE the 1 s clock and is inside the test's measured time.
2. `process.descendants()` in `killTree`: scans the whole process table (macOS proc_listpids + one proc_pidinfo per process); cost grows with the process count; under the 16 `yes` plus Maven it is still milliseconds normally. It is the only step that runs BEFORE the 5 s deadline is spent but is itself not covered by it (the deadline was computed first, so a slow scan only eats the budget; it cannot extend it beyond the scan's own duration).
3. `destroyForcibly` (a kill(2)), `waitFor` on the reaper thread (needs the "process reaper" thread to be scheduled), the closes. All bounded by the OS scheduler only.
4. Nothing in `run` blocks on a reader in `read`: the reader threads are daemons, and `run` only joins them with a timeout. A reader stuck in `read` costs at most the 5 s budget (this is what `lingeringPipeHolder...` shows: 5.04 s). The pipe holder here (`sleep 60`) is a descendant of the `sh`, so `killTree` kills it and the readers see EOF at once.
5. JVM first use: not the cause here. In the failed run the class started at 15:41:11.5 (EgressProxyTest ended there) and the class took 31.57 s; the 15 other tests took 31.57 - 21.96 = 9.6 s, exactly their normal sum (my unloaded XML: lingering 5.04 + slow-process 1.03 + this test 1.02 + 0.52 + 12 tests of 0.3 s or less = about 9.6 s). So the process-start code and the classes were warm, and no other test in the class was slowed.
## What the data says
- Only this test was slow; the stall is one contiguous window of about 20 s inside it (21.95 - 1 s timeout - normal 0.05 s). Every wait the code controls is wall-clock (nanoTime), so a CPU-starved or frozen process gives exactly "normal + stall", which is what we see. A product bug would need a step of about 20 s that the code does not bound; I find none: the only unbounded steps are the OS calls in the list above, and they need an OS-level stall to take 20 s.
- macOS `System.nanoTime` (mach_absolute_time) does not advance while the machine sleeps, so a plain system sleep would not inflate the measurement; a throttled-but-running machine (the DarkWake with the thermal emergency the orchestrator found) would. Consistent, not proven.
- A product stall in `start()` or `descendants()` cannot be excluded from the logs: nothing is logged by the runner in this window (the only runner WARN in the class is at 15:41:43.1, the end, from the 8 MB test).
## Is the 20 s bound right? (analysis; R2)
- Designed worst case of the product here is about 6 s; 20 s is 3.3 times that and 20 times the normal 1 s. It satisfies R2's literal rule (at least 10x the work, at least 10 s, below the peer's end at 60 s) but R2 is about not hiding a regression, and the margin to the peer's end is what matters: what the bound must separate is "cut at the timeout" (about 1-6 s) from "waited for the child" (60 s). Anything between about 7 s and well under 60 s does that equally well, so 20 s buys no extra sensitivity over 45 s, and 45 s survives a 3-times longer stall.
- The weakest of the raised bounds is `aWatchdogFailureKillsTheProcessAndIsThrown`: child `sleep 30`, bound 20 s: only 10 s of margin below the peer's end (a runner that waited for the child would take 30 s, only 1.5x the bound), and the same stall would fail it. `lingeringPipeHolder...` (bound 20 s, orphan `sleep 60`, lower bound 3 s) has the same exposure.
## Recommendation (tests only; not done, waiting for your word)
Make the peers longer and the bounds proportionally wider, keeping "bound below the peer's end": `timeoutKillsTheWholeTree`: `sleep 120`, bound 60 s; `lingeringPipeHolder...`: orphan `sleep 120`, bound 60 s (keep `>3 s`); `aWatchdogFailureKillsTheProcessAndIsThrown`: `sleep 120`, bound 60 s. The tree-death assertion (50 x 100 ms poll after the bound) stays and also guards against a leaked `sleep 120`. This does not make the test immune to a stall of 60 s or more; no wall-clock bound can. A test that must be immune would have to drop the upper time bound and keep only "TIMEOUT kind and the tree is dead", which loses the check that the runner does not wait for the child; I recommend against it.
## Proven / guess
PROVEN: the call is bounded at about 6 s by the code it controls; the unbounded steps are only OS calls; the other 15 tests ran at normal speed; this test took 21.95 s measured by nanoTime inside `run`; the 20 s bound is far below the peer's 60 s end but only 3.3x the designed worst case.
GUESS: that the 20 s were a machine stall (throttling or a frozen process) and not a stalled `start()`/`descendants()`/`kill` call; that no product change is needed; that 60 s with a 120 s peer is enough for the loaded series. To turn the guess into a fact the loaded series must be repeated under `caffeinate` (as you plan); a failing repeat would need timestamps of `start()`, `killTree()` and the joins, which I can add temporarily in a diagnostic copy, not in the product.

# Revised F5 done (DefaultProcessRunnerTest only; src/main unchanged: `git diff -- src/main` empty), all under `caffeinate -ims`
Changes: `timeoutKillsTheWholeTree`, `lingeringPipeHolderReturnsWithinTheCleanupBudget`, `aWatchdogFailureKillsTheProcessAndIsThrown`: peers `sleep 120`, upper bound 60 s, lower bound `> 3 s` kept; the watchdog test writes a pid file (`sleep 120 & echo $! > pid; wait`). Each of the three kills its child in a `finally` via `killOrphan`, which is now null-safe (missing or empty pid file = nothing to kill); in `timeoutKillsTheWholeTree` the tree-death assertion (50 x 100 ms poll) runs INSIDE the try, before the finally kill, so cleanup cannot hide a leak. `interruptKills...` already had a finally that destroys shell and child (peer 60 s, unchanged). `aSlowProcessIsWatchedAboutEveryQuarterSecondAndStillTimesOut`: timeout 4 s, `calls` between 8 and 20 (about 16 expected).
1. Mutation run `caffeinate -ims ./mvnw verify -Dno-it -Pmutation`: BUILD SUCCESS, 1508 of 1639 killed (92%), 9:15 min. The 20 surviving mutants of DefaultProcessRunner are exactly the same 20 (line + description) as in the baseline report of the orchestrator's worktree at ed4eff0 (scratchpad td20-base): no new survivor, none gone, so the interval mutants stay killed with timeout 4 s / (8, 20); I keep that form (the lower bound of 1 is not needed).
2. Each bound still catches its bug (copy of the tree in scratchpad `red2/`, main edited there only, one test each, all FAILED on the bound):
   - runner waits for the child after the timeout instead of killing it -> `timeoutKillsTheWholeTree:109` fails ("less than 60 s");
   - CLEANUP_BUDGET 5 s -> 200 s (joins wait for the orphan pipe holder) -> `lingeringPipeHolderReturnsWithinTheCleanupBudget:136` fails;
   - a watchdog stop waits for the child instead of killing it -> `aWatchdogFailureKillsTheProcessAndIsThrown:300` fails.
   No `sleep 120` left over afterwards (pgrep 0).
3. `./mvnw spotless:check` (whole repo): BUILD SUCCESS.
4. `caffeinate -ims ./mvnw verify -Dno-it`: 1251 unit tests, 0 failures, 0 skipped, JaCoCo met, PMD/SpotBugs clean, BUILD SUCCESS.
5. `DefaultProcessRunnerTest` (16 tests) x 20 under 16 `yes` processes (confirmed 16 at start, 0 after), caffeinate, one Maven run at a time: 20 pass, 0 fail.
Slot released. No yes process, no leftover `sleep 120`.
