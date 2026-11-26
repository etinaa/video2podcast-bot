# TD14 contracts

Package `com.video2podcast.media`. No new configuration property, no new environment variable, no change to `job.json`, no new `JobFailure.Kind`.

## Blocked ranges (`AddressPolicy`)

Decided on the **resolved `InetAddress`**, never on the text of the host. A host is refused if **any** of its addresses is blocked.

IPv4 (blocked):

| Range | Name returned by `blockedRange` |
|---|---|
| 0.0.0.0/8 | `this-network` |
| 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 | `private` |
| 100.64.0.0/10 | `cgnat` |
| 127.0.0.0/8 | `loopback` |
| 169.254.0.0/16 | `link-local` |
| 192.0.0.0/24 | `ietf-protocol` |
| 192.0.2.0/24, 198.51.100.0/24, 203.0.113.0/24 | `documentation` |
| 192.88.99.0/24 | `6to4-relay` |
| 198.18.0.0/15 | `benchmark` |
| 224.0.0.0/4 | `multicast` |
| 240.0.0.0/4 (includes 255.255.255.255) | `reserved` |

IPv6 is an allow-list: only global unicast `2000::/3` passes, minus these blocked parts. Everything else (`::`, `::1`, `::ffff:0:0/96`, `64:ff9b::/96`, `64:ff9b:1::/48`, `100::/64`, `fc00::/7`, `fe80::/10`, `fec0::/10`, `ff00::/8`, the rest of `::/3`..) is blocked as `ipv6-non-global`:

| Range inside 2000::/3 | Name |
|---|---|
| 2001::/23 (IETF protocol, includes Teredo 2001::/32) | `ietf-protocol` |
| 2001:db8::/32, 3fff::/20 | `documentation` |
| 2002::/16 (6to4) | `6to4` |

An `Inet6Address` that is an IPv4-mapped address (`::ffff:a.b.c.d`) is converted to its IPv4 address and checked as IPv4 before the rules above. An IPv4-compatible address (`::a.b.c.d`) is not converted: it is always blocked as `ipv6-non-global` (the JDK already returns `Inet4Address` for mapped addresses; the code must not depend on it). A scoped address (`%` in the text) is blocked.

```java
public final class AddressPolicy {
  /** Empty when {@code address} is public; otherwise the range name from the tables above. */
  public static Optional<String> blockedRange(InetAddress address);
  public static boolean isPublic(InetAddress address);   // blockedRange(address).isEmpty()
}
```

## Seams

```java
@FunctionalInterface
public interface HostResolver {
  /** Every address of {@code host}; an IP literal is returned as itself without a lookup. */
  InetAddress[] resolve(String host) throws UnknownHostException;
  static HostResolver system();   // InetAddress::getAllByName
}

@FunctionalInterface
public interface UpstreamConnector {
  /** Opens a TCP connection to exactly {@code checked}:{@code port}. Never resolves a name. */
  Socket connect(InetAddress checked, int port, Duration timeout) throws IOException;
  static UpstreamConnector direct();   // new Socket(), connect(new InetSocketAddress(checked, port), timeout)
}
```

Both are Spring beans in `MediaConfig` with `@ConditionalOnMissingBean`. The Tester's harness registers its own (as it does for `ProcessRunner`): a resolver map such as `public.test -> 93.184.216.34`, `internal.test -> 127.0.0.1`, and a connector that maps `93.184.216.34:<any>` to `127.0.0.1:<stub port>`. The address handed to `connect` is the address that passed the check, so a test can assert that nothing but a checked address is ever connected.

## `UrlValidator`

```java
public class UrlValidator {
  public UrlValidator();                       // HostResolver.system()
  public UrlValidator(HostResolver resolver);

  /** As today: syntax, scheme, no user-info, literal IP and "localhost" checks. No DNS. */
  public String validate(String url);          // throws JobFailure UNSUPPORTED

  /** validate(url), then, when the host is not an IP literal, resolve it and check every address. */
  public String validateResolved(String url);  // throws JobFailure UNSUPPORTED
}
```

`validate` uses `AddressPolicy` for IP literals, so `0.1.2.3`, `198.18.0.1`, `224.0.0.1`, `240.0.0.1` and `[2001:db8::1]` are now refused. The existing dotted-quad-only rule for digit-and-dot hosts stays. `validateResolved`: `UnknownHostException` or an empty answer is not a failure (the proxy and yt-dlp report it, flow F6); any blocked address is `JobFailure.of(UNSUPPORTED)`. The callers are `UrlMessageHandler` (`validate`) and `YtDlpClient` (`validateResolved`); `UrlMessageHandler` is unchanged.

## `EgressProxy`

```java
public class EgressProxy implements AutoCloseable {
  public EgressProxy(HostResolver resolver, UpstreamConnector connector);

  /** Binds 127.0.0.1 on a free port. Called once by Spring (initMethod). */
  public void start() throws IOException;

  public int port();                       // valid after start()

  /**
   * A new run: fresh random token. Closing the lease invalidates the token and closes every socket
   * the lease still holds.
   * @throws IllegalStateException when the proxy is not started or already closed
   */
  public Lease open();

  @Override public void close();           // stops accepting, closes everything (destroyMethod)

  public static final class Lease implements AutoCloseable {
    /** {@code http://egress:<token>@127.0.0.1:<port>} */
    public String proxyUrl();
    /** True once any request of this lease was refused for an internal address. */
    public boolean blocked();
    @Override public void close();         // idempotent, no exception
  }
}
```

Constants (not configurable): connect timeout 10 s; request head at most 16 KiB and read within 10 s; at most 64 open connections per lease (more get `503`); socket copy buffer 16 KiB; idle timeout 30 s after the client half-closes a tunnel (TD21).

### What the proxy speaks (HTTP/1.1, all responses carry `Connection: close`)

Every request needs `Proxy-Authorization: Basic base64("egress:" + token)` with the token of an open lease, otherwise `407` with `Proxy-Authenticate: Basic realm="egress"`, before anything is resolved.

| Request | Behaviour |
|---|---|
| `CONNECT host:port HTTP/1.1` | Port must be 1..65535 (any port is allowed; ports are not a boundary here). Resolve `host` once through `HostResolver`; if any address is blocked: `403`, `lease.blocked = true`. Else connect (in answer order, IPv4 first as the JDK returns) to a checked address through `UpstreamConnector`; the first success: `200 Connection established`, then copy bytes both ways. When the client half-closes (sends FIN), the proxy half-closes the upstream and keeps copying the answer; both sockets close when the upstream finishes, when the upstream sends nothing for 30 s after that half-close (TD21), or when the lease or the proxy closes. All addresses failing to connect or no answer: `502`. |
| `GET\|HEAD\|POST\|PUT\|DELETE\|OPTIONS\|PATCH http://host[:port]/path HTTP/1.1` | Only `http://` absolute-URI. Same resolve, check and connect as above (default port 80). Forward the request to the upstream in origin form (`METHOD /path HTTP/1.1`), drop `Proxy-Authorization` and `Proxy-Connection`, set `Connection: close`, keep other headers (including `Host`), copy the request body and the response both ways as raw bytes until close. One request per connection. |
| anything else (origin-form request, `https://` absolute URI, unknown method, malformed or oversized head, a `host` with user-info) | `400` (malformed) or `405` (method). No lookup. Not `blocked`. |

Blocked response: `HTTP/1.1 403 Forbidden`, header `X-Egress-Blocked: <range name>`, empty body. The proxy sets `lease.blocked` **before** it writes the 403. A log line at WARN: `egress blocked: range=<name> port=<n>`. Neither the host nor the link nor any address is logged.

A name is resolved once per request, and the proxy connects to an address from that same answer. It never calls `HostResolver` again for that request and never connects by name.

## `YtDlpClient`

```java
public YtDlpClient(ProcessRunner runner, UrlValidator validator, EgressProxy proxy, AppProperties.Jobs jobs);
// fetchMetadata(String url) and downloadAudio(String url, Path jobDir): signatures unchanged
```

Both calls, in order:

1. `validator.validateResolved(url)` (throws UNSUPPORTED; yt-dlp not started).
2. (download only) the existing jobDir checks and removal of stale `source.*`.
3. `try (EgressProxy.Lease lease = proxy.open())`; `IllegalStateException` -> `JobFailure.of(FAILED, e)`.
4. yt-dlp argument list as today with `"--downloader", "native", "--hls-prefer-native", "--proxy", lease.proxyUrl()` inserted right before `"--"`, so the argument order ends `... , "--downloader", "native", "--hls-prefer-native", "--proxy", <url>, "--", url` (see "Every byte through yt-dlp's own HTTP stack"). The download call's `-f` value and `--match-filter '!is_live'` are described there too.
5. Run `runner.run(args, timeout)` inside `try/catch (JobFailure f)`. **A recorded block wins over every other outcome:** whether the runner returned (any exit code), threw `TIMEOUT` or threw `FAILED`, if `lease.blocked()` is true then (download only) delete `source.*` files in `jobDir` (partial included) and `throw JobFailure.of(UNSUPPORTED)` (the runner's failure is dropped, or attached as cause for the log). A runner `JobFailure` with no block propagates unchanged, as today. The lease is closed by try-with-resources on every path; `blocked` is read before the close.
6. Otherwise `requireSuccess(result)` and the rest as today.

Precedence in one line: blocked (UNSUPPORTED) > runner TIMEOUT/FAILED > classified stderr. The block flag is set before the 403 is written, so a yt-dlp that hangs or dies after a 403 is already seen as blocked when the runner returns or times out. On a TIMEOUT with no 403 the failure stays TIMEOUT.

### Every byte through yt-dlp's own HTTP stack

Checked 2026-11-26 against yt-dlp 2026.10.26 (`downloader/__init__.py`, `downloader/external.py`) and a run of the installed ffmpeg against a listening socket:

- `FFmpegFD` gets the proxy only through the environment (`HTTP_PROXY`/`http_proxy`), not `-http_proxy`. ffmpeg then sends `CONNECT host:443` for https and an absolute-URI `GET` for http, but it **does not send the credentials** from the proxy URL (no `Proxy-Authorization` on either). With our token the proxy answers `407`: ffmpeg downloads fail closed, they never reach the network unfiltered, but they do not work.
- yt-dlp picks `FFmpegFD` for protocol `m3u8` (non-native HLS) unless `--hls-prefer-native` or `--downloader native`, for live streams, for `rtmp_ffmpeg`, for section downloads and for stdout. External downloaders (aria2c, curl, wget) are used only when named by `--downloader` and installed; the image has none.
- Pinned: `--downloader native` (no external downloader, HLS and DASH on yt-dlp's own `HlsFD`/`DashSegmentsFD`) and `--hls-prefer-native`. The metadata call gets the same two arguments (harmless; one list helper builds the common tail).
- **ffmpeg's own non-HTTP protocols ignore the proxy.** Q-tester-2 probe (installed ffmpeg, loopback listeners, `HTTP_PROXY`/`http_proxy` set): `ffmpeg -i rtmp://127.0.0.1:<port>/..` connected to the target directly and made no proxy connection. So `rtmp_ffmpeg` (and any other ffmpeg-only protocol: rtmp, rtsp, ftp, tcp, udp, ...) is **not** fail-closed by the 407 and an extractor can return such a media URL. My earlier statement that it fails with 407 was wrong; only ffmpeg's HTTP(S) path does.
- **Enforceable restriction: allow-list the protocol at format selection.** The download call's `-f` becomes
  `bestaudio[ext=m4a][protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']/bestaudio[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']/best[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']`
  (constant `PROTOCOL_FILTER` in `YtDlpClient`, the regex written once). Format selection happens before any downloader is chosen, so a format with another protocol (`rtmp*`, `ftp`, `rtsp`, `mms`, `f4m`, `ism`, `websocket_frag`, ...) is never downloaded. Checked with yt-dlp 2026.10.26's own selector: with an `rtmp` and an `rtmp_ffmpeg` format next to an `https` one only the `https` one is selected; with only rtmp formats nothing is selected, yt-dlp exits non-zero with "Requested format is not available", and the job ends `FAILED` (not UNSUPPORTED; no connection was made). With `--downloader native --hls-prefer-native` the allowed protocols use `HttpFD`, `HlsFD`, `DashSegmentsFD`, all inside yt-dlp and all through `--proxy`.
- **Live streams** (the one allowed case that still picks `FFmpegFD`): the download call also passes `--match-filter '!is_live'`, so a live entry is skipped before any download (yt-dlp exits 0 with no file, the existing `sources.size() != 1` check gives `FAILED`). The metadata step already refuses live links. The metadata call needs no `-f` (it only prints).
- The metadata call has `--skip-download`, so no downloader and no ffmpeg runs there.
- Limits, stated plainly: the guarantee rests on yt-dlp applying `-f` before choosing a downloader and on ffmpeg never being the chosen downloader for `https?`, `m3u8`, `m3u8_native`, `http_dash_segments` under the two pins. A yt-dlp release that changes that is the risk; `docs/host-setup.md` gets the optional container network policy as the second layer, and the manual real-link check stays. A Java test cannot run the real selector, so the regression assertions are: (1) `YtDlpClientTest` pins `-f`, `--downloader native`, `--hls-prefer-native` and `--match-filter '!is_live'` in the download call and `--downloader native --hls-prefer-native` in both; (2) a documented manual check in `docs/host-setup.md`: `yt-dlp --simulate -f "<the -f value>" <local test page offering an rtmp://127.0.0.1:<port> format>` ends with "Requested format is not available" and the loopback listener sees no connection.
- Other subprocesses of yt-dlp: post-processors (`ffmpeg`/`ffprobe` merge and convert) only read and write local files; no `--exec`, `--embed-*` or `--downloader-args` is passed. Extractor requests, impersonation (`curl_cffi`) and the native downloaders run in the yt-dlp process and honour `--proxy`.

Failure messages are unchanged: UNSUPPORTED is "This link is not a supported video." No new log line contains the link.

## `MediaConfig`

```java
@Bean @ConditionalOnMissingBean HostResolver hostResolver() { return HostResolver.system(); }
@Bean @ConditionalOnMissingBean UpstreamConnector upstreamConnector() { return UpstreamConnector.direct(); }
@Bean(initMethod = "start", destroyMethod = "close")
EgressProxy egressProxy(HostResolver r, UpstreamConnector c) { return new EgressProxy(r, c); }
@Bean UrlValidator urlValidator(HostResolver r) { return new UrlValidator(r); }
@Bean YtDlpClient ytDlpClient(ProcessRunner runner, UrlValidator v, EgressProxy p, AppProperties props)
```

## For the Tester (functional tests, `src/it`)

The harness's fake `ProcessRunner` replaces yt-dlp, so for the proxy tests it must act like yt-dlp's HTTP client: read the value after `--proxy` from the argument list and send its requests through that proxy with `Proxy-Authorization` (for example `java.net.http.HttpClient` with a `ProxySelector` and an `Authenticator`, or raw sockets for `CONNECT`), then return exit `0` or `1` and fixture stdout like the current fake. Scenarios, all through `YtDlpClient` and the real `EgressProxy`:

1. A name that resolves to `127.0.0.1` (or any other blocked range): UNSUPPORTED, fake runner never called (F2).
2. A public stub answers `302` to a name that resolves to `127.0.0.1`: UNSUPPORTED, the stub of the internal side sees no connection, job directory empty (F3).
3. The resolver answers a public address first and `127.0.0.1` after: UNSUPPORTED (F4). The reverse (internal first) is refused before the run.
4. The resolver changes its answer after the proxy's lookup: the connector only ever sees the checked address (assert the recorded addresses).
5. A blocked connection while the fake runner exits `0`, exits `1`, throws `FAILED`, or throws `TIMEOUT` after the 403: always UNSUPPORTED, and after a download no `source.*` file is left (F7, F9). A runner `TIMEOUT` or `FAILED` with no 403 keeps its kind.
6. No or wrong proxy credentials: `407` (F5). A request after the lease is closed: `407`.
7. A normal public host through `CONNECT` and through plain `http://` with a body: bytes arrive unchanged (F1).
8. A resolver failure: `502`, job ends `FAILED`, not UNSUPPORTED (F6).
