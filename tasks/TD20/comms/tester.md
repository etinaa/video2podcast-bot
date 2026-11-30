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

## Step 2 preparation — Maven slot pending

Prepared `target/td20-tester/measure.py` and `target/td20-tester/f10-measure.patch`; neither has been executed/applied. The runner's Python syntax was parsed only. No Maven, load generation, Java compilation, or tests were started. No src/it file or wait was edited.

After the orchestrator explicitly hands over the slot (after the Developer's diagnosis), planned commands from repository root:

```sh
python3 target/td20-tester/measure.py f9
patch -p1 < target/td20-tester/f10-measure.patch
python3 target/td20-tester/measure.py f10
patch -R -p1 < target/td20-tester/f10-measure.patch
```

F9 runs 20 sequential, independent Maven invocations of the existing scenario, stopping on the first failure with no retry. Each invocation is exactly:

```sh
JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw test-compile failsafe:integration-test failsafe:verify -Dit.test=CucumberIT '-Dcucumber.filter.tags=@T9' '-Dcucumber.filter.name=^Each attempt receives a fresh answer wait$'
```

F10 selects the three feature definitions containing the existing deadline assertions: startup, stalled-health outline (two examples), and stalled shared worker; four executed cases and five timing samples. Same Maven goals and IT selector, tags `@T16`, name filter:

```text
Finish startup checks when both servers accept connections without answering|Treat a stalled health response as unavailable rather than a processing timeout|A stalled check releases the shared worker at its deadline
```

The temporary F10 patch only wraps existing elapsed-value expressions with logging that returns the exact same long value. Assertions, origins, timeouts, waits, and scenario text stay unchanged. It records elapsed_ns, timeout_ns, lateness_ns (= elapsed - configured timeout), bound_ns, and over_bound_ns (= elapsed - existing bound), before the assertion. No source patch is applied until the slot handoff; remove it after measurement. It is diagnostic instrumentation, not a proposed permanent test change. If source drift makes the patch fail, regenerate against the current file rather than overwrite another agent's changes.

Each runner mode owns 16 busy Python child processes and terminates/reaps only those processes in finally. Before starting and between Maven invocations it rejects existing Maven/Surefire/PIT processes. The orchestrator/developer must release their own load workers before handing over, so there are exactly 16. It preserves timestamped per-run logs, fresh Cucumber XML and Failsafe summary, code revision, source hashes, argv, worker PIDs and results. It rejects wrong case counts, missing/stale reports, failures, skips/retries, source changes or lost load workers. Focused selection is measurement only; it does not replace final full-suite or mutation gates. On a failing measurement, preserve the original failure/log and assess it before any subsequent command; never continue the loop to obtain a pass.

F10 will report the largest observed lateness and the excess over the unchanged 1.5 s tolerance. A feature-number change is requested through the orchestrator/Analyst only if the original assertion fails under load. No src/it wait changes before such evidence. The later complete gate runs and formatter remain pending, subject to the exclusive Maven slot.

## Source diagnosis: loaded T11 rejected-acknowledgement flake

Conclusion: a production queue-accounting race, exposed by the test's immediate resubmission. A real user can receive an inflated position after an earlier queued acknowledgement was rejected. Do not add a queue-drain wait to the scenario or relax `Queued: position 1`.

Evidence read: baseline.md run 2 (592 s, 1 IT failure at PipelineAssertionSteps.java:630); T11-summary-flow.feature:225-234; UrlMessageHandler.java:89-102,119-121; JobQueue.java:48-55,62-63,66-84; TelegramBot.consume and BotUpdateHandler.handleMessage; PipelineWorld.java:199-208; PipelineSetupSteps.rejectAck/accept; PipelineAssertionSteps.ackAttempt/noServices/noDirectory/noAckRetry/next; UrlMessageHandlerTest's failed-queued-message tests. This is source diagnosis consistent with the observed failure, not a new executed reproduction.

Concrete permitted ordering (otherwise empty queue):

1. The first synchronous update calls `queue.submit`; its future enters JobQueue.open before the worker runs. The worker may already be waiting for statusId, or may not have started.
2. Telegram rejects the queued send. UrlMessageHandler completes **statusId** exceptionally and returns immediately. It neither removes nor cancels the submission's **queue future**. These are distinct futures.
3. The scenario's interim checks inspect recorded requests and filesystem state; none waits for the worker. PipelineWorld.send has already returned through the real synchronous TelegramBot.consume path. The next step changes the Telegram rejection policy, then sends the second update.
4. Before the worker gets CPU to consume the exceptional statusId and finish the first task, the second handler adds its queue future. JobQueue.open contains both futures; queue.size() returns 2. The handler sends the real text `Queued: position 2`.
5. Only later does the first task return from runJob's ExecutionException catch and reach JobQueue.run.finally, which removes its future. Nothing corrects the second submission's already-sent position.

The assertion selects the new acknowledgement using lastUpdateNanos (updated for the second submission) and waits for its successful responseIds entry. It is not accidentally reading the rejected first acknowledgement. The HTTP mock records the outbound text; it does not invent position 2. Single-threaded Telegram update consumption does not prevent this ordering, because queue cleanup occurs on the separate job worker. CPU load widens that scheduling window.

User impact is not restricted to this tiny empty-queue window. If a legitimate long-running job occupies the worker, a rejected submission queued behind it remains counted until the worker eventually reaches it. Subsequent users can see inflated positions throughout that interval. Logically abandoned submissions need a synchronous, idempotent withdrawal/count-release path at acknowledgement failure, without waiting for unrelated legitimate jobs, while retaining no-media/no-directory/no-extra-message guarantees. The Developer/Architect should select the queue contract rather than a Tester change masking the issue.

Existing unit tests do not guard this: `aFailedQueuedMessageStopsTheJobWithoutRunningItOrSayingAnything` waits for queue.size()==0; `theNextJobStillRunsAfterAFailedQueuedMessage` explicitly waits for queue.size()==0 before submitting the next link and never asserts that next acknowledgement's position.

Proposed deterministic Developer regression: hold one legitimate worker task on a latch; reject a subsequent link's queued acknowledgement and let its handler return; switch the gateway to success and immediately handle another link while the first worker is still held. The next accepted position must be 2 (held legitimate job + accepted new job), not 3 (including the rejected one). Assert the rejected job never runs the pipeline, release the latch in finally and preserve all existing success/failure assertions. This forces the stale-count condition without sleeps, scheduler assumptions, or new Gherkin. Separately retain the original T11 scenario expecting position 1 and run it under load after the fix.

Escalated as Q-tester-2 to Developer and orchestrator. No Maven, load workers, tests or source edits were run/made. F9/F10 artifacts remain prepared, unapplied and unexecuted; the Developer retains the Maven slot.

## Measurement runner repair and extension review in progress

Read the orchestrator's baseline F9/F10 results: F9 failed on the first loaded attempt (700 ms successful response exceeded the PT1S budget), so the authorized numbers-only Analyst change is justified. F10 has four passing cases/five samples, maximum observed lateness 87 ms against the unchanged 1500 ms allowance; no F10 assertion, timeout or feature-number change is justified.

Fixed `target/td20-tester/measure.py` report validation. Cucumber includes excluded scenarios as skipped XML testcase entries. The runner now selects cases by the intended scenario names, requires exactly one executed F9 case or four executed F10 cases, rejects a skipped/failing/error/retried selected case, and rejects any executed scenario outside the requested selection. Only skipped nonselected discovery entries are ignored; this does not skip or relax a selected test. Fourteen synthetic XML parser checks passed (both modes: valid filtered report plus rejection of selected skip/failure/error/flakyFailure/rerunError and unexpected execution). No Maven or load process was started. This corrects the preparation note's former assumption that every XML testcase was selected. Original failed-run logs remain evidence, not retries.

Reviewed D26, api.md withdrawal/W1-W5, audit.md F12 and flows.md, together with Q-orchestrator-2. The once-only count release addresses the diagnosed stale position both before worker claim and while it is waiting for statusId. Running withdrawal must leave the future pending, avoid interruption, and retain shutdown tracking; a queued withdrawal cancels/skips. Q-orchestrator-2 is part of the required design: worker claim versus queued cancellation is atomic; close still cancels a withdrawn running future. Keep the membership/lifecycle tracking needed by close separate from whether a submission still contributes to size. W1-W5 cover queued/running/idempotent/foreign/completed/shutdown behavior and both handler shapes; implementation/tests must also respect the claim/close interleavings specified in Q-orchestrator-2. The rejected handler withdraws before completing statusId exceptionally, with no finish callback, no pipeline and no additional Telegram message. T11 position-1 assertion stays unchanged, without a drain wait.

Read the current T9 feature diff: only PT1S→PT5S, the two 700→500 ms answers, and elapsed 1→5 seconds changed. No scenario, meaning, text payload or ordered-attempt assertion was removed. The first attempt still must be held/delayed beyond PT5S when the Tester adapts its fixture; the current generic 2 s delay cannot be kept for this scenario. Approval awaits the Analyst's completion signal as requested by the orchestrator.

Analyst status is now DONE; rechecked the feature diff and `git diff --stat -- src/features`: only T9's four agreed numeric lines changed. No F10 changes. Before appending approval I raised Q-tester-3 on the Developer's mechanism in A: Q-orchestrator-2: state WITHDRAWN can become visible before future.cancel(false), so a worker skipping that entry must not complete the future first. This is a completion-versus-cancellation race beyond the atomic worker-claim decision; the contract requires the queued future to be cancelled. Approval pending that answer, not the Analyst.

## Final ownership-rule re-review (11:18 revision)

Read final api.md, flows.md, D26, W6/W7, answers to Q-tester-3 and Q-orchestrator-2, and re-read the Analyst-completed T9 diff. The winner-only completion rule and deterministic split-step W6 resolve the originally identified completion/cancellation race. W7 correctly retains shutdown cancellation of a withdrawn running task. Approval not yet appended: Q-tester-4 identifies the remaining pending-withdrawal tracking/close ordering. The prescribed losing-worker removal can remove an unfinished, pending future before its withdrawal cancellation, leaving close unable to find it. The close variant of W6 should prove cancellation after worker skip and before finishWithdrawal, including graceful shutdown. No Maven, source edits or test relaxation.

## Re-review: one-private-lock withdrawal design (A: Q-orchestrator-3)

Read rewritten api.md (mechanism, callback rule, full contract, W1-W9), flows.md, D26, audit.md F12, and A: Q-orchestrator-3. Reconfirmed Analyst status DONE and T9 feature diff: only PT5S, two 500 ms answers and elapsed >5 seconds; attempt order and all scenarios stay. F10 remains unchanged on the recorded measurements.

Q-tester-3 RESOLVED: worker claim and queued withdrawal share the private monitor. Withdrawal removes/releases/cancels under that monitor; a worker that finds no entry skips without completing the future. There is no interval in which a worker can observe a removed queued entry whose future still awaits withdrawal cancellation. W1/W6 assert cancellation immediately and after the marker proves worker skip.

Q-tester-4 RESOLVED: the queued withdrawal/cancellation gap is removed instead of being represented as a pending state. A withdrawn running task remains in open but no longer counts, so close still finds it. Both graceful and abandon shutdown sweep outstanding entries. W7/W8 cover withdrawn-running cancellation, graceful shutdown and forced shutdown without claim/finish test-only methods.

The callback constraint is explicit: cancel dependents run under a reentrant monitor, cannot block waiting on queue-dependent threads, and worker completion runs outside it. Checked current DeferredJobRunner's cancellation callback (sets passRunning=false) and UrlMessageHandler's asynchronous completion registration; withdrawal occurs before that registration. W9 guards reentrant size()/submit callback behavior. Task bodies, I/O and termination waits stay outside the monitor. Implementation must honor the full W1-W9 contract in api.md; F12's W1-W5 reference does not remove the additional required tests.

APPROVED revised design. No open design question remains. Preserve T11's immediate next-submission position-1 assertion without a drain wait. Later tester work remains the authorized T9 fixture/assertion adaptation and loaded repetitions, coordinated through the orchestrator; acceptance/gate evidence is not implied by this approval. No Maven, load generation, production/test source edit or gate change was performed in this re-review.

## Step 2 implementation after design commit — ready, no Maven slot

Changed only two src/it files:
- MediaAssertionSteps.freshWait: bind the approved `exceeding 5 seconds` feature text and assert elapsed >5 seconds; transcript persistence and settled-transcription assertions remain.
- PipelineSetupSteps.firstSlow: enqueue an Answer with the existing registered Hold, rather than the shared `answer timeout` response's 2 s delay. This step is used only by the T9 fresh-wait scenario. Hold blocks the first request up to its existing 60 s cap, well beyond PT5S, and PipelineWorld.close releases registered holds before server teardown on either pass or failure. The retry and next chunk still use the feature's 500 ms answers; no other scenario's timeout fixture changes.

F10, T11 steps, PipelineWorld/TranscriptWorld wait constants, and all other waits are unchanged. No production/unit-test/feature/build files or Git index were edited by Tester. The original measured failure is recorded in baseline.md; the new fixture and feature binding still need executable verification.

Prepared final-code loaded measurements in `target/td20-tester/measure.py`:

```sh
python3 target/td20-tester/measure.py f9
python3 target/td20-tester/measure.py f11
```

Each mode runs its one existing scenario 20 times sequentially under exactly 16 runner-owned busy processes, stops on any failure with no retry, archives reports/logs/argv/revision/source hashes/PIDs, and rejects wrong selection, selected skips, reruns, source changes or load-worker loss. `f11` selects `@T11` plus the exact name `Stop before media work when Telegram rejects the queued acknowledgement`; its expected queued position remains 1 and there is no drain wait. F9 keeps its exact T9 scenario filter. The existing F10 diagnostic mode is not requested for another run and its temporary patch stays unapplied.

On each iteration the Maven command is the same focused `test-compile failsafe:integration-test failsafe:verify -Dit.test=CucumberIT`, with that mode's tags/name filter. These repetitions are not full-build/gate acceptance. They must run on the final code after the Developer's queue/timeout edits and formatting are complete, with no overlapping Maven run and no additional load processes left by another role. Any later code change invalidates their claim to be final-code evidence.

Verification performed now: `git diff --check -- src/it` passed; diff confirms only the two intended src/it files changed; FailureModeSteps and PipelineAssertionSteps unchanged. Runner parser passed 21 synthetic checks across F9/F10/F11 (valid filtered report accepted; selected skip/failure/error/flakyFailure/rerunError and unexpected execution rejected). No Maven, formatter, Java compiler, scenario run, or load process was launched. Spotless and runtime/load measurements remain pending the orchestrator's slot handoff. Implementation prepared, not declared tested/DONE.

## Re-review: Q-orchestrator-4, cancel before interrupt

Read baseline.md's named PIT coverage-baseline failures, Q-orchestrator-4 and the Architect's answer, revised api.md close ordering/W10, flows.md close sequence, D26, and audit.md B0/B2. APPROVED revised design; approval appended below the latest reset.

The loaded hunt identifies real failing tests: Ollama's partial-body stall in four failed runs (alone in three), and JobQueueTest.closeStopsATaskThatNeverFinishesWhenInterrupted in run 2. This reproduces the unnamed PIT-baseline failure class with a named test; exact attribution of the historical TD13 failure remains very likely rather than proven. The logger candidate was not observed, and its boom output is not evidence of this failure. Final-code mutation/full-build gates remain required; the hunt is diagnostic evidence, not their replacement.

The revised shutdown order addresses the JobQueue race: shutdown already prevents new executor acceptance; under the private monitor cancel outstanding futures from a copy, release/clear entries and reset the count, then leave the monitor and call shutdownNow. Thus interruption-induced task failure cannot win completion of a future still present in the sweep. The finishing worker tolerates a missing entry and cannot overwrite a cancelled future. A queued worker finds no entry and does not run or complete the task. Rejected submissions racing shutdown must undo their registration only if still counted; the null-safe release rule remains important after a sweep.

Current cancellation callbacks do not require prior worker interruption. Copying keys avoids iterating a collection that a reentrant callback may modify; the existing nonblocking callback constraint remains. W10 observes cancellation while the held task has not seen interruption, then checks eventual interruption and cancelled outcome/zero size. Keep the original close test, W7/W8 and all existing assertions; do not rerun or weaken failures. Q-tester-3/Q-tester-4 remain resolved by atomic queued withdrawal/cancellation under the private monitor.

No Maven, test run, load generation or source edits in this re-review. The two prepared T9 src/it changes and the T9/T11 20-run measurement commands remain pending executable verification/formatting after an explicit tester slot handoff; the next slot belongs to the Developer as instructed.

## Loaded T9/T11 measurements — tester slot 2026-11-30

Completed the authorized formatter and both 20-run measurements. No scenario failure occurred; no retry was performed. The Developer review-round sources remained unchanged throughout and still match both recorded source manifests at completion.

Commands from repository root:

```sh
JAVA_HOME="$HOME/.sdkman/candidates/java/current" ./mvnw spotless:apply '-DspotlessFiles=.*src/it/.*\.java'
python3 target/td20-tester/measure.py f9
python3 target/td20-tester/measure.py f11
```

Spotless passed (0.766 s): 0 files changed, the 2 modified src/it files were already clean. The first sandboxed f9 invocation was blocked by `ps` permission before it started Maven or load workers; it is not a scenario run. Reissued outside the sandbox through approved escalation; all 20 scenario runs then passed. F11 also ran outside the sandbox. The preflight-only f9 directory contains no test-run claim.

Each mode ran independent Maven invocations serially, each with `test-compile failsafe:integration-test failsafe:verify -Dit.test=CucumberIT` plus the exact tag/name filter stored in command.json. No overlapping Maven runs; each mode created 16 busy Python processes, checked their presence before and after every run, terminated and reaped all 16 in finally. After both modes completed, signal-0 checks confirmed all recorded worker PIDs no longer exist. No tester Maven process remains (both runners and their synchronous Maven children exited successfully); the slot is released.

| Measurement | Outcome | Executed scenario XML time range | Artifacts |
|---|---|---|---|
| T9 fresh answer wait | 20/20 pass | 11.434–11.981 s | `target/td20-tester/f9-20261130-121845` |
| T11 rejected queued acknowledgement | 20/20 pass | 4.958–5.422 s | `target/td20-tester/f11-20261130-122547` |

All 40 archived Cucumber XML reports were rechecked: exactly the intended single executed scenario per invocation, no selected skip/failure/error/retry; nonselected filtered discovery entries are reported as skipped by Cucumber and do not count as executed cases. Each log has BUILD SUCCESS. Results are recorded in each mode's results.jsonl; run-NN.log, run-NN.xml, run-NN-summary.xml, command.json, sources.json, revision.txt and load-pids.json are retained. Summary: `target/td20-tester/loaded-measurements-summary.json`.

T11 still checks `Queued: position 1` and a successful summary with no drain wait. F10 and all other wait values remain unchanged. The two src/it edits are the approved T9 elapsed-five-second binding/assertion and registered held first response. `git diff --check -- src/it` passed after all measurements.

Code identity (the sources are uncommitted review-round code, so HEAD alone does not identify them):

- HEAD: `9949ab3d79d97933ab091fd6d2df4681c506ae31`.

- src/main manifest SHA256: `4a6d939d1ff4be54a49512849130eaebd27a2cf0fb820de07b5861285ff6d39f`. It is SHA256 of UTF-8 JSON mapping sorted src/main-relative paths to file SHA256, with sort_keys=True and compact separators. The manifest is `target/td20-tester/measurement-src-main.json`; hash in `measurement-src-main.sha256`. Both per-mode sources.json files match it.

- `src/main/java/com/video2podcast/job/JobQueue.java`: `a99496900af7f4eb0b64fa21839ddbfe0c7bc6e2f189ced5f578e638ea7b76db`.

- `src/main/java/com/video2podcast/bot/UrlMessageHandler.java`: `e2546d4862a5ed7612f8ab6f34f644d216c49750ba161d4968ed3cc79ae7568c`.

- `src/it/java/com/video2podcast/functional/PipelineSetupSteps.java`: `fa29fd34afcf11dc4ed44f590a0363de2d68f917a436927a7252720523d735bb`.

- `src/it/java/com/video2podcast/functional/MediaAssertionSteps.java`: `50004c3963503f1e04642c475af2ee926fd4bfc6f9d4670066ef5bdfbc89b7d1`.

- `src/it/java/com/video2podcast/functional/PipelineAssertionSteps.java`: `5a3649d7cac61e9cbd9f5bbf63daa49f4dc33b3cc59a2c837bb00810333b42ab`.


Repeat these measurements if review changes JobQueue, UrlMessageHandler, or the tester steps; any source changes require reassessing whether the recorded runs still cover final code. These are focused load measurements, not substitutes for the five final mutation runs, three unloaded full verifies, three loaded full verifies, or 50 loaded Ollama checks. No extra gate run is claimed here.

Load removed; Maven slot released to orchestrator.


## Re-review: Q-orchestrator-5 / process-runner timing bounds

Read Q-orchestrator-5, the Architect's answer and Note-developer-4; revised audit.md F5/C2 and api.md R2; baseline.md's stopped final series and 50-run awake/load follow-up; the relevant existing DefaultProcessRunner tests and runner cleanup deadlines. APPROVED revised design; one approval appended below the latest reset.

The old 20 s bound was only about 3.3 times the designed 1 s timeout + 5 s shared cleanup deadline. The approved 60 s bound is 10 times that designed worst case and remains below the new 120 s peer lifetime. Thus a runner waiting for natural peer completion still fails the test. The lingering lower bound >3 s, typed failure/original watchdog throwable, and tree-death assertions remain; no skipped/deleted/automatically retried test or lowered gate is authorized. Raising the peer as well as the bound preserves the distinction required by R2.

All three extended-peer tests require finally cleanup; the watchdog needs a shell-written child pid file, and the interrupted-tree test also gets finally cleanup. Cleanup must tolerate startup failure and must not obscure the original failure. Under PIT a killed test JVM may not execute Java finally, so its peer's finite 120 s lifetime is a fallback, not proof of normal finally cleanup. Mutation results must confirm the hanging mutants are killed by PIT's timeout and the interval mutants still die; the longer peer does not authorize changing PIT timeouts or thresholds.

The Developer's selected first approach for the polling-count test is 4 s with 8..20 calls, rather than treating a count as a safe duration lower bound. Any alternative lower bound of 1 is conditional on the mutation evidence described in F5; it is not an unconditional permission to discard the polling-frequency regression check.

The 21.95 s cause remains unproven. Cold JVM/process startup is not excluded, nor is OS/process throttling; the subsequent 50 awake loaded passes (maximum 3.82 s) do not establish the historical cause. The first final series is explicitly stopped/invalid; repeat the required final-code series with sleep prevented. Keep the original failure evidence and do not count earlier passing portions as the replacement acceptance series.

No Maven or load run and no src edit performed. F10 and T11 assertions remain unchanged. This review changes only comms; the orchestrator retains control of when the Developer may edit and who receives the Maven slot.
