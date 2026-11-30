# TD20 contracts

No HTTP, file or configuration change. `LlmClient`, `LlmException.Reason` and `app.ollama.timeout` keep
their contracts.

## `OllamaLlmClient`

```java
public OllamaLlmClient(ChatModel chat, String model, int numCtx, Duration timeout) // unchanged, public
OllamaLlmClient(ChatModel chat, String model, int numCtx, Duration timeout, LongSupplier nanoClock) // new, package-private; the public one passes System::nanoTime
public LlmReply complete(String system, String user, int maxOutputTokens) throws LlmException // unchanged
```

Algorithm of `callWithin` (names are not binding, the observable rules are):
1. `start = nanoClock.getAsLong()` before submitting. The task is `() -> { try { return chat.call(prompt); } catch (Throwable t) { failedAt.set(nanoClock.getAsLong()); throw t; } }`, with `failedAt` an `AtomicLong` (or reference) per call. Exactly two clock reads on a failing call, one on a successful one.
2. `Future.get` times out: `TIMEOUT` (unchanged), cancel(true).
3. `ExecutionException`, in this order (first match wins):
   a. a connection type in the cause chain (`HttpConnectTimeoutException`, `ConnectException`, `UnresolvedAddressException`): `CONNECTION`, at any time, even at or after the deadline;
   b. the call thread recorded a failure and `failedAt - start >= timeout.toNanos()`: `TIMEOUT` (cause kept);
   c. `HttpTimeoutException` / `SocketTimeoutException` in the chain: `TIMEOUT`;
   d. otherwise `OTHER` (200-character warn log, as today).
   (This is today's `failure()` with rule b inserted between the connection and the timeout checks.)
4. Why connection first: "no connection" is a different message for the user (`SUMMARY_UNREACHABLE`, retried later) from "no answer in time"; a deadline rule that overrode it would turn an unreachable server into a timeout.
5. `InterruptedException` of the caller: `OTHER`, flag kept (unchanged).

Rule: a call that failed before `start + timeout` is never changed by rule 3b. A tie (`failedAt - start == timeout`) is `TIMEOUT`, unless 3a matches (then `CONNECTION`).

## Required tests (Developer, `src/test`, deterministic)

- T1 fake clock, mock `ChatModel` throwing `ResourceAccessException(new IOException("closed"))`, clock reads `0` then `timeout`: `TIMEOUT`. Reads `0` then `timeout - 1 ns`: `OTHER`. (Kills `>=` to `>` and the comparison mutants.) Clock values come from a queue read in order; the fake is thread-safe.
- T2 same with a `ConnectException` (and, as a second case, `HttpConnectTimeoutException`) in the chain and clock `0`, `timeout` + 10 s: `CONNECTION` (step 3a beats 3b). Also an `HttpTimeoutException` in the chain with clock `0`, `0` (early): `TIMEOUT` (3c).
- T3 the early-close test (`aStreamClosedBeforeTheTimeoutIsNotATimeout`) stays and uses clock `0`, `0`.
- T4 `Future.get` still gives TIMEOUT for a call that never returns (existing test `aCallThatNeverReturnsIsCutOffAndInterrupted`).
- T5 the real-stack stall test (`aStallAfterTheHeadersAndPartialBodyTimesOut`): the stub **must** hold the
  connection open until the client closes it or a cap of 60 s passes (released in `finally`: close the accepted
  socket), no `Thread.sleep(2500)` then close. The bound is 15 s. Reason: with rule 3b a client that waited for
  the server's close would also report `TIMEOUT`; only a peer that never ends the call by itself proves the
  client gave up at its own deadline. 50 runs in a row under load are the acceptance, T1-T4 the guard.

## `JobQueue.withdraw` (D26, owner's scope extension 2026-11-30)

```java
/** Releases the position of a submission nobody will wait for. Idempotent. Returns true if this call released it. */
public boolean withdraw(CompletableFuture<Void> submission)
public int size() // meaning changes: submissions that will still do work, see below
```

### Mechanism: one private monitor (replaces the earlier state machine, Q-orchestrator-3)

State, all guarded by one private lock object (`synchronized`, reentrant): the map `open` from each
unfinished submission's future to an `Entry {boolean running; boolean counted}`, and the count (the number of
entries with `counted`). `size()` reads the count under the lock. The lock is held only for a few field
updates. It is **never** held across `task.run()`, `awaitTermination` or any I/O.

| Step | Under the lock | After leaving the lock |
|---|---|---|
| `submit` | put a new `Entry(counted)` for the future, count++ | `worker.execute`; on `RejectedExecutionException` take the lock again, remove, count--, rethrow |
| worker claims | `e = open.get(future)`; no entry: **skip** (the future was withdrawn or cancelled by close, nothing else to do, complete nothing); else `e.running = true` | run the task (if `future.isDone()`, a caller cancelled it itself: skip the task) |
| worker ends (`finally`) | `open.remove(future)`; if it was counted: count-- | complete the future (normally, or exceptionally with the failure or the abnormal marker). A task that already stopped counting before its future completes: as today |
| `withdraw`, not running | `e` present and not running: remove, count--, **`future.cancel(false)`**, true | |
| `withdraw`, running | `e.running` and `e.counted`: `counted = false`, count--, true (no cancel, no interrupt) | |
| `withdraw`, anything else | no entry, or a running one already released: false | |
| `close()` / abandon (the wait ran out, or the closer was interrupted) | **first** cancel every future in `open` (a copy is taken, the dependents may call back), clear `open`, count = 0 | **then** `worker.shutdownNow()`. Cancel before interrupt: the running task's future is cancelled while the task has not yet been interrupted, so the task's own end (an exception from the interrupt) cannot complete it first |
| `close()` graceful | `shutdown()`, `awaitTermination` succeeded: the same sweep (finds nothing today, kept so nothing can stay pending) | |

Why this removes the earlier races: a not-started submission is withdrawn **and cancelled in one step**, so
there is no state "withdrawn but still pending" for the worker to skip or for `close` to miss (Q-tester-3,
Q-tester-4); the worker only completes a future whose entry it found at the claim, so it never completes a
withdrawn one; a task cannot pass the claim and then run with a cancelled future, because withdraw and claim
exclude each other (Q-orchestrator-2, 1). A withdrawn **running** entry stays in `open` (not counted), so
`close` still cancels its future (Q-orchestrator-2, 2). No test-only methods are needed.

**Close order (Q-orchestrator-4).** Checked: (1) no dependent relies on the worker being interrupted first:
`DeferredJobRunner` sets a flag, `UrlMessageHandler`'s `whenCompleteAsync` hands over to another thread and its
`finish` does not look at the worker thread; the cancel is a plain future completion. (2) The running
worker's `finally` tolerates the missing entry: `release(open.remove(result))` is a no-op for `null`
(`release` checks for it) and `result.complete`/`completeExceptionally` on a cancelled future is a no-op, so
the future stays cancelled whatever the task throws after the interrupt. (3) A task that is queued when
`close` sweeps finds no entry at its claim and completes nothing; `shutdownNow` also drops it from the
executor. (4) A `submit` racing `close` is refused by the executor (it was shut down first) and undoes its
entry. The running task keeps running for the moment between the sweep and `shutdownNow` (the same
microseconds as before, its future is already cancelled).

**Callbacks under the lock.** `cancel(false)` in `withdraw` and in the close sweep runs the dependents of the
future on the calling thread, under the lock. This is safe in this codebase and is the rule for new code:
the lock is reentrant, `size()` and `submit` can be called from a dependent; a dependent must not block
or wait for another thread that needs the queue. The only dependents are `DeferredJobRunner.submitFrom`
(sets a flag on a cancel) and `UrlMessageHandler`'s `whenCompleteAsync` (hands over to a virtual thread; and on
the withdraw path it is not attached yet). The worker's completion of a future is done **outside** the lock.
Why cancel inside: doing it outside needs a "withdrawn, not yet cancelled" state that `close` must also
find, which is the two-step design this replaces.

Contract:
1. **Count.** Each submission is counted once and released exactly once: by `withdraw`, by the end of its
   task, or by `close`; `size()` never goes negative.
2. **Not started yet:** `withdraw` releases the count and cancels the future; the worker's claim finds no
   entry and skips it. No pipeline run, no job directory, no message.
3. **Already running** (the worker waits on `statusId`): `withdraw` releases the count, does not cancel the
   future, does not interrupt the worker. The task ends by itself, because the caller completes `statusId`
   exceptionally (`runJob` returns on `ExecutionException` with no failure set), and the worker completes the
   future normally. What counts in this window: the withdrawn running task does **not** count. Its only
   remaining work is to return; counting it would reproduce the T11 flake (position 2 on an empty queue).
   Tasks still never overlap: a new task starts after the withdrawn one has returned.
4. **Finished, cancelled by `close()`, never submitted here, or withdrawn before:** returns false, no change.
5. `withdraw` is safe from any thread. It takes the private lock for a few field updates and never blocks on
   anything else (see "Callbacks under the lock").
6. `size()`: the position a new submission would get = counted entries. The only caller in `src/main` is
   `UrlMessageHandler` ("Queued: position N"); `DeferredJobRunner` and `DeliveryExecutor` never read it. A
   deferred retry that is waiting or running still counts; a job that is really running still counts.

`UrlMessageHandler.handle`, `catch (RuntimeException e)` around the queued `sendMessage`: log (as now), then
`queue.withdraw(future)`, then `statusId.completeExceptionally(e)`, then return. Nothing else changes:
`finish` is not attached on this path (only after `statusId.complete(id)`), so no "Failed." edit, no failure
message and no `deferred.park` follow.

Answers to the questions of the orchestrator:
- **Is `future.cancel` alone enough?** No: the entry would stay in `open` and in `size()` until the worker
  reaches it (the defect); and a cancel of a running task's future would show waiters a
  `CancellationException`, which here means "the queue was stopped".
- **Does a cancel reach `DeferredJobRunner`?** No: it reacts only to cancels of its own futures, which it
  never passes to `withdraw`; only `UrlMessageHandler` calls `withdraw`, on futures it submitted.

### Required tests (Developer, `src/test`, no sleeps)

- W1 `JobQueueTest`: a held first task (latch), a second queued task; `withdraw(second)` returns true,
  `size()` is 1 at once, the second task never runs (a third marker task runs after the release and the
  flag of the second is still false), `second` `isCancelled()`; a second `withdraw(second)` returns false and
  `size()` stays 1.
- W2 withdraw of a running task: the task starts (latch), `withdraw` returns true, `size()` drops, the
  worker is not interrupted (the task's interrupt flag is false), the future is not done; after the release
  it completes normally and `size()` is 0, not -1; a new task submitted meanwhile reports `size() == 1`.
- W3 withdraw after completion, after `close()` and with a future from another queue: false, `size()`
  unchanged.
- W4 `UrlMessageHandlerTest` (the Tester's regression): a held legitimate worker (a first link whose
  pipeline blocks on a latch); the next link's queued `sendMessage` is rejected and its `handle` returns;
  `queue.size()` is 1 at once; switch the gateway to success and handle another link immediately: the text is
  `Queued: position 2` (not 3); the rejected link never reaches `pipeline.run`, there is no failure message
  and no "Failed." edit for it; release the latch in `finally`.
- W5 `UrlMessageHandlerTest`, idle queue (the T11 shape): reject the ack, then at once a good link: `Queued:
  position 1`, whether or not the worker has seen the failure yet (no `size()==0` wait).
- W6 withdraw is one step: held first task, a second queued; `withdraw(second)`: right after it returns,
  `second.isCancelled()` is true and `size()` is 1; after the release and a marker task, the task of `second`
  did not run and `second` is still cancelled (never completed).
- W7 `close()` with a held, withdrawn **running** task: its future is cancelled, `size()` is 0 (Q-orchestrator-2, 2).
- W8 close: (a) graceful `close()` after a withdrawal: nothing pending, `size()` 0, a later `withdraw` is
  false; (b) abandon `close()` (short `shutdownWait`, held first task) after `withdraw(second)`: all futures
  cancelled, `size()` 0.
- W10 cancel before interrupt (Q-orchestrator-4; deterministic, no sleeps): a running task blocked on a
  latch that sets `interruptedSeen` when it is interrupted, a dependent on its future (`whenComplete`) that
  reads `interruptedSeen` when it fires. Abandon `close()` (short `shutdownWait`): the dependent saw
  `interruptedSeen == false` (the cancel ran first), the future `isCancelled()` and never completed with an
  `IllegalStateException`, the task is interrupted afterwards (wait on the latch/flag with the usual 10 s
  bound), `size()` is 0. The existing `closeStopsATaskThatNeverFinishesWhenInterrupted` must now pass every
  time (it failed in PIT run 2 of the baseline hunt for this reason).
- W9 callbacks under the lock: a `whenComplete` on the withdrawn future that calls `queue.size()` and
  `queue.submit(...)` runs without a deadlock, and sees the released count.
- The existing tests that wait for `size()==0` stay; they must still pass.
- The T11 scenario "Stop before media work when Telegram rejects the queued acknowledgement" keeps its
  assertion `Queued: position 1`; no drain wait is added (Tester, `src/it`: run it 20 times under load).

## Rules for the test code (Developer, Tester)

R1. Do not race two timers in a test with less than a 10x margin: a late attempt is held open (a socket that
    never answers, or a delay of 60 s that the test does not wait for); an attempt that must succeed answers
    in at most a tenth of the timeout.
R2. An upper time bound (`isLessThan`) only guards against a hang: at least 10x the **product's own worst
    case** for that call (not the normal time: for the process runner 1 s timeout + 5 s cleanup = 6 s, so 60 s) and at least 10 s,
    **and below the point where the peer would end the call by itself** (a stub sleep, a delay, a child
    process's own end). If the bound is raised past that point, hold the peer open longer than the bound
    (released in `finally`); otherwise a client that waits for the peer would pass. A lower bound on a duration is safe; a bound on a *count* inside a time window is not (it shrinks when the
    machine stalls).
R3. A "nothing happens" check may wait a short time; a late event is only missed, never a failure.
R4. A shared logger is asserted through the events of the test itself (filter by the throwable or the message
    the test produced).
