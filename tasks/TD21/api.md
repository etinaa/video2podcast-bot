# TD21 api: idle timeout for half-closed tunnels

Only `media/EgressProxy.java` changes. No new component, no config property, no HTTP change for a client that behaves.

## Constant

`static final Duration IDLE_TIMEOUT = Duration.ofSeconds(30);` (inside the 30-60 s of the brief; not configurable, same as the other timeouts).

## Constructors

```java
public EgressProxy(HostResolver r, UpstreamConnector c);                       // unchanged, uses IDLE_TIMEOUT
EgressProxy(HostResolver r, UpstreamConnector c, Duration connect, Duration head, int max); // unchanged, uses IDLE_TIMEOUT
EgressProxy(HostResolver r, UpstreamConnector c, Duration connect, Duration head, int max,
    Duration idle);                                                             // new, package-private, for tests
```

The 5-argument form delegates to the new one, so no existing test changes.

## Where it applies: `pump(...)`

A `setSoTimeout` after the half-close does not work: the `down` thread is already blocked in `read` and keeps the timeout it started with (0). So the idle time is measured by the pump instead:

- `down` (upstream -> client) records `lastDown = System.nanoTime()` in an `AtomicLong` (or a `volatile long`) after every successful `read`. Initial value: the pump start; after the client half-close and `shutdownOutput()` it is raised to now, so the idle time counts from the half-close and a client that sent for longer than 30 s is not cut at once (Developer's adjustment, accepted in dev review round 1).
- The client side `copy(in, toUpstream)` ends (client half-close, FIN), then `upstream.shutdownOutput()` as now.
- Then, instead of `down.join()`: loop `while (down.isAlive())`: `idle = now - lastDown`; if `idle >= IDLE_TIMEOUT` stop waiting; else `down.join(IDLE_TIMEOUT - idle)`. A wait ends early when `down` finishes.
- The timeout is **only** armed after the client half-close. Before it, behaviour is unchanged (no timeout on either direction, as in D19). Every chunk from the upstream restarts the idle time, so a running download or a slow but steady answer is never cut.

## What closes

On idle expiry the existing `finally` of `pump` runs: `closeQuietly(upstream)`, `lease.untrack(upstream)`, `closeQuietly(client)`. Closing the upstream makes the blocked `read` in `down` throw; `copy` swallows it, `down` closes both again (idempotent) and ends. The client sees EOF. Nothing is written to the client (no status line; the tunnel is already `200`). No log line (no link in logs); optionally one `LOG.debug` without host or port.

## How the slot is freed

`pump` returns -> `handle` returns -> the `finally` in `serve` calls `lease.release()` (`connections.decrementAndGet()`) and `untrack`/`closeQuietly(client)`. No new bookkeeping: the slot was already tied to the connection's life, the bug was only that the life was unbounded.

## How the unit test controls time

No fake clock. The package-private constructor takes `idle = Duration.ofMillis(300)` (as existing tests use short head timeouts) with `max = 1`. In `EgressProxyTest`:

1. Upstream stub accepts and never writes. Client sends `CONNECT`, gets `200`, then `shutdownOutput()` (half-close).
2. Assert: the client reads EOF within a few seconds (`assertTimeoutPreemptively` 5 s), and not before about `idle`; the upstream stub sees its socket closed.
3. Assert the slot is free: a second `CONNECT` on the same lease (`max = 1`) gets `200`, not `503`.
4. Second test, no regression: upstream stub sends a chunk every `idle / 3` for `3 * idle` after the half-close, then closes; the client receives every chunk, so a steady answer is not cut.

## Contract change

`tasks/TD14/api.md`: the constants line and the `CONNECT` row say that after the client half-closes, `30 s` without upstream bytes closes both sockets (also for the plain `http://` path, which shares `pump`). `docs/decisions.md` D19 is not changed: it holds no tunnel timing and the Consequences stay true.

## Risk, stated

A plain `http://` request whose client half-closes after the request and whose upstream takes more than 30 s to send the first byte is cut. yt-dlp's own socket timeout (20 s default) fires first, so this is not a new failure.

## Implementation notes (dev review round 1)

- The idle test asserts the client's EOF rather than the upstream stub seeing its socket closed: the stub cannot tell the proxy's close from the half-close FIN, and the client's EOF comes only after the proxy has closed the upstream.
- Reviewer suggestions not taken (non-blocking): refresh `lastDown` also after the write to the client (a back-pressured client can shorten the window); a delayed-half-close test that pins the adjustment above; polling for the second CONNECT in the slot test.
