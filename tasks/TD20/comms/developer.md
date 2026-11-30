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
