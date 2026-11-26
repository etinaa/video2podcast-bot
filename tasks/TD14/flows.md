# TD14 flows

## F1. Normal link (YouTube)

```mermaid
sequenceDiagram
  participant W as job worker
  participant Y as YtDlpClient
  participant V as UrlValidator
  participant P as EgressProxy
  participant D as yt-dlp
  participant N as Internet
  W->>Y: fetchMetadata(url)
  Y->>V: validateResolved(url)
  V-->>Y: ok (all addresses public)
  Y->>P: open()
  P-->>Y: Lease(token)
  Y->>D: run yt-dlp --proxy http://egress:token@127.0.0.1:port
  D->>P: CONNECT www.youtube.com:443 (Proxy-Authorization)
  P->>P: resolve, check every address
  P->>N: connect to the checked address
  P-->>D: 200 Connection established
  D->>N: TLS bytes through the tunnel
  D-->>Y: exit 0
  Y->>Y: lease.blocked() is false
  Y->>P: lease.close()
  Y-->>W: VideoMetadata
```

## F2. Name resolves to an internal address (pre-check)

```mermaid
sequenceDiagram
  participant Y as YtDlpClient
  participant V as UrlValidator
  Y->>V: validateResolved("https://evil.example/x")
  V->>V: resolve -> 127.0.0.1
  V-->>Y: JobFailure UNSUPPORTED
  Note over Y: yt-dlp is not started, no lease is opened
```

## F3. Redirect from a public host to an internal one

```mermaid
sequenceDiagram
  participant Y as YtDlpClient
  participant D as yt-dlp
  participant P as EgressProxy
  participant S as public stub
  Y->>D: run with --proxy
  D->>P: GET http://public.example/v (or CONNECT)
  P->>S: forwarded (address public)
  S-->>D: 302 Location: http://internal.example/
  D->>P: GET http://internal.example/ (new request, same lease)
  P->>P: resolve -> 127.0.0.1, blocked
  P-->>D: 403 Forbidden
  P->>P: lease.blocked = true
  D-->>Y: exit 1
  Y-->>Y: blocked -> JobFailure UNSUPPORTED
  Note over Y: PipelineService deletes the job directory
```

## F4. DNS rebinding (answer changes between check and use)

```mermaid
sequenceDiagram
  participant Y as YtDlpClient
  participant V as UrlValidator
  participant P as EgressProxy
  participant D as yt-dlp
  Y->>V: validateResolved(url)
  V->>V: resolve -> 93.184.216.34 (public), ok
  Y->>D: run with --proxy
  D->>P: CONNECT rebind.example:443
  P->>P: resolve again -> 127.0.0.1, blocked
  P-->>D: 403 (lease.blocked = true)
  D-->>Y: exit 1
  Y-->>Y: JobFailure UNSUPPORTED
```

The reverse order (first answer internal, second public) is stopped by F2. A change after the proxy's own lookup cannot matter: the proxy connects to the `InetAddress` it checked and never resolves the name again. Proxy tunnels carry TLS to that address, so the Host/SNI the client sends cannot change where the TCP connection goes.

## F5. Unauthenticated or foreign client of the proxy

Another process in the container connects to the port, sends no or a wrong `Proxy-Authorization`: `407 Proxy Authentication Required`, no DNS lookup, no connection.

## F6. Lookup fails or upstream is unreachable

Proxy answers `502 Bad Gateway` and does not set `blocked`. yt-dlp exits non-zero and the usual `StderrClassifier` path applies (`FAILED` unless stderr says otherwise). `validateResolved` ignores `UnknownHostException` for the same reason (no new failure kind, no change to existing behaviour for a dead host).

## F7. Blocked, but yt-dlp exits 0, exits 1 or the runner fails

A block outranks everything. yt-dlp fell back to another source after the 403 and exited 0, or exited non-zero, or hung until `TIMEOUT`, or the runner threw `FAILED`: `blocked` is already set, so the call fails with UNSUPPORTED and `source.*` files are deleted (acceptance: a blocked connection ends the job).

## F8. Proxy not running

`EgressProxy.open()` throws `IllegalStateException`; `YtDlpClient` maps it to `JobFailure(FAILED)`. yt-dlp is never started without `--proxy` (fail closed).

## F9. Timeout or cancel during a run

`DefaultProcessRunner` kills the process tree and throws TIMEOUT as before; `YtDlpClient` checks `lease.blocked()` first: blocked means UNSUPPORTED (F7), otherwise TIMEOUT propagates. The lease is closed on every path, which closes every socket it still holds and invalidates the token.
