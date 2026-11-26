VERDICT: APPROVED

## Findings
- [Suggestion] src/main/java/com/video2podcast/media/EgressProxy.java:536-539 - `lastRead` is set after `read` but before `to.write`/`flush`. If the client is slow to drain, a write can use up part of the idle window, and the next `read` then starts with less than the full timeout. A steady upstream that is only back-pressured by the client could be cut with less than 30 s of real upstream silence. Setting the clock after the write as well, or only after it, would make "every chunk restarts the idle time" exact. Unlikely in practice (yt-dlp drains fast), so not blocking.
- [Suggestion] src/test/java/com/video2podcast/media/EgressProxyTest.java:161-166 - `pump`'s `finally` closes the client before `serve` calls `lease.release()`. A client that sees EOF and reconnects immediately could in theory hit 503 on the `max = 1` lease before the release runs. The window is microseconds against a new TCP connect plus head parse, so a flake is very unlikely. A short retry, or polling until the second CONNECT is not 503, would remove it entirely.
- [Suggestion] src/main/java/com/video2podcast/media/EgressProxy.java:506 - the developer's adjustment (`lastDown` raised to now after `shutdownOutput`) deviates from api.md ("initial value: pump start"). I agree with it: without it, a client that sent data for longer than 30 s would be cut the instant it half-closes. Please note the deviation in api.md so the design matches the code. No code change.

## Requirements
- Idle timeout armed only after the client half-close: met - `awaitDown` runs only after `copy(in, ...)` returns, and nothing changes before it.
- 30 s constant (within the 30-60 s of the brief), with a package-private constructor for tests: met - `IDLE_TIMEOUT`, and the 5-argument constructor delegates to the new 6-argument one.
- Every upstream chunk restarts the idle time, so a running download is not cut: met - `copy` updates `lastDown` per read, and the second test covers it. It would fail if the update were removed, because 9 chunks at 100 ms exceed 300 ms.
- On expiry both sockets close and the slot is freed: met - the `finally` of `pump` closes both, `handle` returns and `serve` releases the lease. The first test checks client EOF, a lower bound of `idle`, and a second CONNECT with `max = 1`.
- Unit test in `EgressProxyTest`, no Tester or Gherkin: met - two tests, no network beyond loopback, no fake clock. The 5 s preemptive timeout stops a hang.
- No other behaviour change (constructors, logging, host/port in logs): met - the `LOG.debug` line has no host or port. The `Thread.join(Duration)` and `InterruptedException` handling is correct.
- The `tasks/TD14/api.md` contract line (constants and CONNECT row): not in this patch - assume the orchestrator handles it with the design commit. Check that it lands before `T21: done`.
