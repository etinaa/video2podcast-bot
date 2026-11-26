# TD14 components

## Mechanism (decision)

An **egress proxy inside the bot**: a small HTTP proxy on `127.0.0.1:<random port>` in the bot's JVM. Every `yt-dlp` run gets `--proxy http://egress:<token>@127.0.0.1:<port>`. yt-dlp then sends all its traffic (metadata, download, redirects, media CDN, extractor side requests; HLS and DASH use yt-dlp's native downloaders, pinned with `--downloader native --hls-prefer-native`, and the download call's `-f` allows only http(s)/HLS/DASH protocols, because ffmpeg ignores the proxy for its own protocols such as rtmp; see `api.md`) to the proxy, and **the proxy does the DNS lookup, checks every resolved address, and connects to the address it checked**. yt-dlp never resolves a target name itself, so there is no second lookup to rebind, and each redirect is a new request through the proxy and is checked again.

Rejected: (a) only a pre-check in `UrlValidator` (does not cover redirects or rebinding); (b) network policy of the container (not testable in `./mvnw verify`, depends on the host; kept only as an optional extra in `docs/host-setup.md`); (c) a Java agent / socket factory (yt-dlp is a separate process).

The bot's own traffic (Whisper, Ollama, Telegram) does **not** go through the proxy: those URLs are operator configuration, and Whisper/Ollama are internal on purpose (`host.containers.internal`).

## Changes

| Component | Change | Why there |
|---|---|---|
| `media/AddressPolicy` (new) | Static, pure: `blockedRange(InetAddress)` says which non-public range an address is in, or empty. The single list of blocked ranges. | One list for both the pre-check and the proxy. |
| `media/HostResolver` (new, interface) | `InetAddress[] resolve(String host)`. Default: `InetAddress::getAllByName`. | Test seam (the Tester answers names without real DNS, and can change the answer between calls). |
| `media/UpstreamConnector` (new, interface) | `Socket connect(InetAddress checked, int port, Duration timeout)`. Default: plain socket to exactly that address. | Test seam: the Tester maps a "public" address to a loopback stub server. Production code never connects any other way. |
| `media/EgressProxy` (new) | The proxy. Listens on 127.0.0.1, one virtual thread per connection. `open()` gives a per-run `Lease` (token, `blocked()` flag). | Connect-time check. |
| `media/UrlValidator` | Literal-IP check moves to `AddressPolicy` (adds the missing ranges). New `validateResolved(url)`: `validate` plus a DNS lookup of a non-literal host through `HostResolver`; any blocked address means UNSUPPORTED. `validate(url)` stays syntactic and without DNS. | The Telegram update thread calls `validate` and must not wait on DNS; `YtDlpClient` (job worker) calls `validateResolved`. |
| `media/YtDlpClient` | Both calls: `validateResolved`, open a `Lease`, add `--proxy <lease url>`, run, close the lease. If `lease.blocked()` the call fails with UNSUPPORTED, whatever the exit code. If the proxy is not running the call fails with FAILED and yt-dlp is never started without a proxy. | Only place that starts yt-dlp. |
| `config/MediaConfig` | Beans `HostResolver` and `UpstreamConnector` (`@ConditionalOnMissingBean`), `EgressProxy` (`initMethod=start`, `destroyMethod=close`), `YtDlpClient` gets the proxy. | Wiring. |
| `docs/decisions.md` | D19. `docs/host-setup.md`: the proxy, the blocked ranges, optional container network policy. | Acceptance. |

Unchanged: `ProcessRunner`/`DefaultProcessRunner`, `StderrClassifier`, `JobFailure` (UNSUPPORTED and its message), `UrlMessageHandler`, `PipelineService`, `FfmpegRunner` (local files only, no network).

```mermaid
flowchart LR
  TG[UrlMessageHandler<br/>validate: syntax only] --> Q[JobQueue / PipelineService]
  Q --> YD[YtDlpClient]
  YD -->|validateResolved| UV[UrlValidator]
  UV --> HR[HostResolver]
  UV --> AP[AddressPolicy]
  YD -->|open lease, --proxy| EP[EgressProxy 127.0.0.1]
  YD -->|run| PR[ProcessRunner -> yt-dlp]
  PR -->|HTTP proxy / CONNECT| EP
  EP --> HR
  EP --> AP
  EP --> UC[UpstreamConnector]
  UC --> NET[(public internet)]
  EP -. blocked flag .-> YD
```

## Cleanup on a block

`YtDlpClient` throws `JobFailure(UNSUPPORTED)`. `PipelineService` already deletes the job directory on every `JobFailure` (Developer: confirm this in the code and add a unit test that a blocked download leaves no `source.*` file). `YtDlpClient.downloadAudio` additionally deletes `source.*` files it finds when it throws because of a block.
