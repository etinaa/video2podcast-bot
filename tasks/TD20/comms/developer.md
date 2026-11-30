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
