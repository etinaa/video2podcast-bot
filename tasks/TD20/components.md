# TD20 components

No new component. `OllamaLlmClient`, `JobQueue` (new `withdraw`) and `UrlMessageHandler` (one catch block) change in `src/main`; `SummaryConfig` and `DeferredJobRunner` do not.

```mermaid
flowchart LR
  SS[SummaryService.failureOf] -->|LlmClient.complete| C[OllamaLlmClient]
  C -->|Future.get timer 1| C
  C -->|virtual thread| M[OllamaChatModel]
  M --> R[RestClient + JdkClientHttpRequest]
  R -->|TimeoutHandler timer 2, same value, set in SummaryConfig| R
```

## Changes by owner

| Owner | Area | Change |
|---|---|---|
| Developer | `OllamaLlmClient` | records when a call failed; failure at/after the deadline is TIMEOUT; injectable clock; fix the Javadoc of `callWithin` (it says the transport timeout covers only the headers: wrong, see below) |
| Developer | `JobQueue`, `UrlMessageHandler` | `withdraw` and the count rules of D26; the handler withdraws when the queued message is rejected (`api.md`) |
| Developer | `src/test` | regression tests, fixes F2-F8 of `audit.md` |
| Tester | `src/it` | F9-F11 of `audit.md` |
| Architect | `docs/decisions.md` | D25 (written) |
| Analyst | `src/features` | only on demand (`audit.md`, "Feature numbers") |

## Confirmed and hypotheses

Confirmed (read from spring-web 7.0.10 bytecode and the baseline log):
- C1 `TimeoutHandler` is built per request with the factory's read timeout; at that time it sets a flag, cancels the response future, and, if the response is already there, closes the body stream. The body is therefore bounded by the read timeout (the old Javadoc and "Not a cause" note were wrong).
- C2 `handleCancellationException` turns a cancel into `HttpTimeoutException` only while the response future is pending (before the headers). It has no part in a closed body.
- C3 In the failing run the OTHER was logged as `RestClientException: Error while extracting response` at about 0.5 s, the deadline, not at the stub's 2.5 s close.
- C4 `SummaryConfig` sets `factory.setReadTimeout(config.timeout())`, the same value `OllamaLlmClient` uses for `Future.get`.

Hypotheses (the Developer confirms these first, step 1 of `audit.md` section A):
- H1 The body closed by `TimeoutHandler` reaches `failure()` as an `IOException` without `HttpTimeoutException` or `SocketTimeoutException` in the cause chain (so `failure()` returns OTHER).
- H2 Under load the Spring timer thread acts before the caller thread wakes from `Future.get`, so the ExecutionException is seen first. Without load `Future.get` usually wins because it started earlier.
- H3 `TimeoutHandler` is always created after `complete` started, so a failure it causes is always observed at or after `start + timeout`. This is what makes the rule "failed at/after the deadline" sound. If a run shows a body-close failure earlier than `timeout`, the rule needs a margin and the design must be reopened.

## Queue count (D26)

```mermaid
flowchart LR
  UH[UrlMessageHandler.handle] -->|submit| Q[JobQueue open entries + counter]
  UH -->|withdraw on rejected ack| Q
  Q -->|size = position| UH
  DJ[DeferredJobRunner.submitFrom] -->|submit, never withdraw| Q
  W[job-worker] -->|run, release in finally| Q
```
