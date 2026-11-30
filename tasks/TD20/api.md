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

## Rules for the test code (Developer, Tester)

R1. Do not race two timers in a test with less than a 10x margin: a late attempt is held open (a socket that
    never answers, or a delay of 60 s that the test does not wait for); an attempt that must succeed answers
    in at most a tenth of the timeout.
R2. An upper time bound (`isLessThan`) only guards against a hang: at least 10x the work and at least 10 s,
    **and below the point where the peer would end the call by itself** (a stub sleep, a delay, a child
    process's own end). If the bound is raised past that point, hold the peer open longer than the bound
    (released in `finally`); otherwise a client that waits for the peer would pass. A lower bound is safe.
R3. A "nothing happens" check may wait a short time; a late event is only missed, never a failure.
R4. A shared logger is asserted through the events of the test itself (filter by the throwable or the message
    the test produced).
