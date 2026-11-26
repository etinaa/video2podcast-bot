# TD14 data flow

| From | To | Data | Format / place |
|---|---|---|---|
| `YtDlpClient` | `UrlValidator.validateResolved` | the submitted link | `String` |
| `UrlValidator`, `EgressProxy` | `HostResolver` | host name | `String` -> `InetAddress[]` (all answers) |
| `UrlValidator`, `EgressProxy` | `AddressPolicy` | each resolved address | `InetAddress` -> `Optional<String>` range name |
| `YtDlpClient` | `EgressProxy` | `open()` | returns `Lease`: token (32 hex chars, random per run), proxy URL, `blocked` flag (`AtomicBoolean`) |
| `YtDlpClient` | yt-dlp | `--proxy http://egress:<token>@127.0.0.1:<port>` | process argument; the token is valid only until the lease is closed |
| yt-dlp | `EgressProxy` | HTTP proxy requests | `CONNECT host:port` (https) or `GET http://host/path` (http), header `Proxy-Authorization: Basic base64(egress:<token>)` |
| `EgressProxy` | upstream | bytes | after checks, TCP to the checked `InetAddress`; bytes copied both ways |
| `EgressProxy` | yt-dlp | `200 Connection established` (CONNECT) / upstream response, or `403` (blocked), `502` (no DNS answer or no connection), `407` (no or unknown token), `400`/`405` (anything else) | HTTP/1.1, `Connection: close` |
| `EgressProxy` | `Lease` | blocked event | `blocked=true`; log line has the range name and port only, never host or link |

Nothing is stored on disk. The token lives in memory and in the yt-dlp argument list for the length of one run. `job.json` is unchanged.

```mermaid
flowchart TD
  L[link] --> V[validateResolved: DNS + AddressPolicy]
  V -->|ok| YT[yt-dlp --proxy token]
  YT -->|CONNECT / GET absolute-URI| P[EgressProxy]
  P -->|resolve once| R[addresses]
  R -->|all public| C[connect to the checked address]
  R -->|any blocked| X[403, lease.blocked = true]
  C --> NET[(upstream)]
  X --> YT
  YT -->|exit| YD[YtDlpClient: blocked? -> UNSUPPORTED]
```
