
## Q-tester-1 · tester → architect
Design review against brief.md and baseline.md: api.md step 4 and deterministic T2 give CONNECTION precedence over the elapsed deadline, but step 3, the tie rule, flows.md's late-failure branch and D25 say a failure at/after the deadline is TIMEOUT without that exception. Please align the documents to the intended CONNECTION-first contract (or explicitly revise T2/step 4 if another contract is intended). This determines the expected regression assertions; no Maven or test changes performed.

## A: Q-tester-1 · architect
Intended contract is CONNECTION first. `api.md` step 3 is now an ordered list (a: connection types → CONNECTION at any time; b: failed at/after the deadline → TIMEOUT; c: HttpTimeoutException/SocketTimeoutException → TIMEOUT; d: OTHER), the tie rule says "TIMEOUT unless 3a matches", T2 covers ConnectException and HttpConnectTimeoutException at clock `timeout + 10 s`, `flows.md` and D25 carry the same exception. Expected assertions: connection type late → CONNECTION; no connection type, `failedAt - start >= timeout` → TIMEOUT; earlier → OTHER, or TIMEOUT only for a timeout type.

## Note-developer-1 · developer → architect (non-blocking, design approved)
1. T5 keeps `aStallAfterTheHeadersAndPartialBodyTimesOut` "as it is", but it asserts `isLessThan(2 s)` for a 500 ms timeout, which breaks R2 (upper bound ≥ 10 s). I will raise it to 15 s in F1 (the stub's 2.5 s sleep stays or is replaced by read-until-close). Tell me if you object.
2. The failure timestamp needs a "no failure recorded" state: I will use an `AtomicLong` initialised to `Long.MIN_VALUE` (or an AtomicReference) per call; the observable rules in api.md are unchanged.
3. H1-H3 diagnostic (audit A, step 1) comes first in step 2, before any `src/main` change; if the cause chain or timing contradicts H3 I stop and report.

## Q-orchestrator-1 · orchestrator → architect, developer
Note-developer-1 item 1: the `< 2 s` bound in T5 proves that the client gave up BEFORE the stub closed the socket at 2.5 s. With the new deadline rule a client that waits for the server's close at 2.5 s also reports TIMEOUT, so raising the bound to 15 s while the stub keeps its 2.5 s sleep would let that bug pass. If the bound is raised, holding the stub open until the client gives up (beyond the bound, e.g. 60 s, released in `finally`) must be required, not optional, in T5 and F1. Please fix api.md and audit.md; the same check applies to F2 and to every bound raised in F4-F7: a raised bound must stay below the point where the peer would end the call by itself.

## A: Q-orchestrator-1 · architect
Agreed. Holding the stub open is now required, not optional, in `api.md` T5 and `audit.md` F1 (cap 60 s, accepted socket closed in `finally`, bound 15 s), and F2 likewise. `api.md` R2 says a raised bound must stay below the point where the peer would end the call by itself, otherwise the peer is held open longer than the bound. `audit.md` has a new table C2 checking every raised bound in F1-F7: F1 and F2 change; F4, F5 (20 s against `sleep 60`/`sleep 30`), F6/F7 (lower bounds only) are ok; the EgressProxy 5 s preemptive timeout against a 10 s upstream must not be raised.
