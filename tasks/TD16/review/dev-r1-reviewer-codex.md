VERDICT: CHANGES_REQUESTED

## Findings

- [Important] src/main/java/com/video2podcast/bot/DeliveryCallbackHandler.java:98 - Moving audio work to two workers exposes a retry/output-cleanup race. On an upload failure, deliverAudio calls failAudio (line 122), which releases AUDIO to AVAILABLE and performs keyboard/notification HTTP calls before the finally block deletes the prepared output (line 126). While the first attempt is held in its failure notification, a fresh tap can claim AUDIO and prepare the same fixed out.m4a on the second worker (AudioPreparer.OUTPUT_NAME). When the first attempt resumes, its finally block deletes the retry's output, potentially breaking its encode/upload. The old single JobQueue prevented a retry task from starting until this cleanup finished. Finish cleanup before releasing the claim, or use attempt-specific output ownership; add a barrier-based regression that holds the first failure notification, starts an explicit retry, and checks that the old attempt cannot delete its file. This violates R6's safe explicit retry and temporary-output cleanup contract.

- [Important] src/test/java/com/video2podcast/job/DeliveryExecutorTest.java:67 - The FIFO/concurrency test asserts an exact task-body observation order across two runnable workers without establishing that order. Task 0 can be descheduled before started.add while task 1 records first; after the shared release, one worker can dequeue task 2 and be descheduled while the other records task 3. Both schedules are compatible with the fixed pool's FIFO queue, but fail containsExactly(0, 1, 2, 3, 4). The earlier any-order assertion for 0/1 does not make the final assertion safe. This introduces an intermittent unit verification failure. Keep the first pair unordered and prove waiting-work FIFO by releasing one occupied worker at a time, holding each newly started task before advancing the next.

- [Suggestion] src/main/java/com/video2podcast/job/DeliveryExecutor.java:86 - shutdownNow drops queued wrappers without decrementing open. For example, two blocked running tasks plus one queued task leave size() at 1 after shutdown and eventual termination. Account for the wrappers returned by shutdownNow in both shutdown paths and cover a dropped queued task. This is a new public size() contract defect; current production callers do not depend on it.

## Requirements

- R1: met - Both upload kinds and complete audio preparation run on the dedicated executor; callbacks are answered before submission. Sequential HTTP acceptance evidence belongs to the test zone.
- R2: met - One shared two-worker pool, an unbounded FIFO waiting queue, and durable claims before enqueueing; the unit FIFO proof needs the deterministic correction above.
- R3: met - Delivery work no longer uses JobQueue; video processing retains its independent single worker.
- R4: met - Existing claim/ownership/expiry/state transitions are preserved, and SENDING protects waiting deliveries from retention cleanup.
- R5: met - Shared refresher loads under its job stripe lock and holds that lock through the edit; removed jobs use terminal fallbacks, and failed loads/edits do not strand the sequence.
- R6: not met - Failure releases the audio claim before its old temporary-file cleanup finishes, allowing a retry's output to be deleted by the previous attempt.
- R7: met - Startup recovery still precedes bot initialization, resets SENDING before expiry sweeping, and neither replays deliveries nor sends extra messages.
- R8: not met - Existing product limits remain intact, but the new concurrency test has a scheduler-dependent assertion and does not provide stable FIFO verification.

## Scope and verification

Reviewed dev round 1, tasks/TD16/review/dev-r1.patch, against the task, brief, R1-R8, architecture contracts and TD16 feature. Read every touched file in full using immutable snapshots reconstructed from the patch's base blob ids plus its hunks; did not substitute the changing working tree or read the other reviewer's report. Traced the retry finding through unchanged AudioPreparer, DeliveryService and JobStore behavior. Findings are static analysis, not claimed executable reproductions.

Supplied checks: src/main and src/test spotless:check passed; ./mvnw verify -Dno-it -Dspotless.check.skip=true succeeded with 1199 unit tests, JaCoCo, SpotBugs and PMD passing. Mutation profile was not run. The test zone's Cucumber run is in progress (reported 34/38 with four fixture defects); it is not treated as completed functional verification or reviewed in this zone. No Maven commands, source changes or mutation experiments were performed, as required by .claude/roles/reviewer.md.

The constructor deviation preserves the specified IllegalArgumentException through the JDK pool and its unit test. The three changed existing assertions match the new authoritative-state/removal behavior; no objection to those deviations.
