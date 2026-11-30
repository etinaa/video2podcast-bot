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
