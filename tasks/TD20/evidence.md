# TD20 evidence

Machine: 16 cores, macOS. "Load" = 16 `yes` (or Python busy-loop) processes, checked alive. Maven runs of the orchestrator's series did not overlap. Runs in a separate worktree at the named commit.

## Acceptance

| Criterion | Result |
|---|---|
| The test that failed PIT's baseline is identified | Reproduced: in 4 of 21 loaded PIT coverage runs at ed4eff0, `OllamaLlmClientTest.aStallAfterTheHeadersAndPartialBodyTimesOut` failed (alone in 3, with TD13's message). It existed before TD13's run. The TD13 log names no test, so identity with that one failure is very likely, NOT proven. Second test found (1 run): `JobQueueTest.closeStopsATaskThatNeverFinishesWhenInterrupted`. Both fixed. The guess "JobQueue logger" was not seen failing; the test was hardened anyway. |
| The stall test passes 50 times in a row under load | 50/50 at 2033085 (and 50/50 before on the working tree). Cause confirmed by diagnosis (11 of 11 OTHER): Spring's read timer closes the body at the same deadline as `Future.get`, and the IOException had no timeout type. Client fixed (D25). |
| A rejected queued message stops counting at once (added by the owner) | `JobQueue.withdraw` (D26). Unit test W4 fails on the old code; W5 (idle queue) does NOT, it is only a guard. T11 scenario unchanged, 20/20 under load. |
| Time-based waits in functional tests | T9 "fresh answer wait" failed in loaded run 1 of the planned 20 (the script stops on failure) at ed4eff0; numbers changed by the Analyst (PT1S/700 ms/1 s to PT5S/500 ms/5 s), then 20/20. T16 deadlines: 5 samples, one run, largest lateness 87 ms of 1500 ms; unchanged. |
| Load = 16 processes; no overlapping Maven runs | yes |
| Final runs in a row | see below |
| No test skipped, deleted or auto-rerun; no gate lowered | yes: JaCoCo 90% and PIT 85% unchanged. The 5 skipped IT were skipped before TD20 too. |

T9 and T11 20-run measurements were made on the working tree before the commit; src/main (104 file hashes compared before commit e7e120c) and the two changed src/it files are the same in 2033085.

## Other defects found

- `JobQueue.abandonUnfinished` interrupted before cancelling, so a stopped task could end as failed and not cancelled. Fixed, test W10 red on the old code.
- Mutants: one in `JobQueue.close` (graceful sweep) is equivalent and stays.

## Final series, attempt 1 (4558570): failed, not counted

10 runs passed, then loaded verify 3 failed on `DefaultProcessRunnerTest.timeoutKillsTheWholeTree` (21.95 s, bound 20 s). The orchestrator had not prevented sleep: the Mac slept during the series and that run was in DarkWake, which ended in a thermal emergency. The cause of the 21.95 s is NOT proven. With sleep prevented the class then passed 50/50 under load (max 3.82 s). The bound broke our own 10x rule (worst case of the runner about 6 s), so it became 60 s with 120 s peers; each bound was shown to fail on a broken runner.
Known residual: that test expects the shell to write its pid file within 1 s.

## Final series, attempt 2 (2033085), under caffeinate, 16:48:29-18:32:58: ALL PASSED

    mutation-1 sha=2033085 dirty=0 load=0 rc=0 530s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;  >> Generated 1639 mutations Killed 1508 (92%)
    mutation-2 sha=2033085 dirty=0 load=0 rc=0 521s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;  >> Generated 1639 mutations Killed 1508 (92%)
    mutation-3 sha=2033085 dirty=0 load=0 rc=0 525s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;  >> Generated 1639 mutations Killed 1508 (92%)
    mutation-4 sha=2033085 dirty=0 load=0 rc=0 541s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;  >> Generated 1639 mutations Killed 1508 (92%)
    mutation-5 sha=2033085 dirty=0 load=0 rc=0 523s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;  >> Generated 1639 mutations Killed 1508 (92%)
    verify-1 sha=2033085 dirty=0 load=0 rc=0 492s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    verify-2 sha=2033085 dirty=0 load=0 rc=0 487s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    verify-3 sha=2033085 dirty=0 load=0 rc=0 489s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    verify-load-1 sha=2033085 dirty=0 load=16 rc=0 616s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    verify-load-2 sha=2033085 dirty=0 load=16 rc=0 612s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    verify-load-3 sha=2033085 dirty=0 load=16 rc=0 617s | Tests run: 1251, Failures: 0, Errors: 0, Skipped: 0;Tests run: 689, Failures: 0, Errors: 0, Skipped: 5; 593 scenarios (593 passed) 
    stall-load-1..50: 50/50 pass, each with 16 load processes

Power log checked after attempt 2: see the counts of sleep/wake entries per hour (16, 17, 18 h) in the line below.
16 h: 293 log entries, 0 sleep/wake
17 h: 25 log entries, 0 sleep/wake
18 h: 65 log entries, 0 sleep/wake
