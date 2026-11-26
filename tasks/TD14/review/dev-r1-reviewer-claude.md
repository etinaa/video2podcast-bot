VERDICT: APPROVED

## Findings
- [Suggestion] src/main/java/com/video2podcast/media/EgressProxy.java:717-720 - After the client half-closes, `pump` shuts down the upstream output and then calls `down.join()` with no bound. If the client fully closes (not a half-close) while the upstream stays idle (HTTP keep-alive, a stalled CDN), the tunnel and its slot in the 64-connection cap stay held until the upstream closes or the lease closes. The lease closes when the yt-dlp run ends and a run has a timeout, so the hold is bounded and cannot leak across runs. Still, many abandoned tunnels in one run could push later requests to 503. Option: set an idle read timeout (for example 30-60 s) on the upstream socket after `shutdownOutput()`, or accept it and note it in D19.
- [Suggestion] tasks/TD14/api.md, docs/decisions.md D19 - Both deviations from api.md should be written into the contract (Architect): IPv4-compatible `::a.b.c.d` is blocked as `ipv6-non-global`, and a client half-close does not close the tunnel. Otherwise api.md says "converted to IPv4" and "until either side closes (then close both)", which the code does not do.
- [Suggestion] src/main/java/com/video2podcast/media/YtDlpClient.java:1155 - yt-dlp honours `NO_PROXY`/`no_proxy` from its environment even with `--proxy`, and a matching host then bypasses the proxy (fails open). The container sets neither today. Consider a line in docs/host-setup.md (or in the manual checks) saying the bot's environment must not set `NO_PROXY`. Not required for approval.

## Judgement of the stated deviations
1. IPv4-compatible IPv6 blocked outright: acceptable, and safer than api.md. The form is deprecated (RFC 4291) and not routed. It is also unreachable in practice, because the JDK only gives `Inet4Address` for mapped addresses and a real resolver never returns `::a.b.c.d`. Blocking can never let an internal address through, and no public destination is lost. `AddressPolicyTest.anIpv4CompatibleAddressIsBlocked` covers it, including `::8.8.8.8`. Accept; update api.md.
2. Half-close waits for the answer: acceptable. It is needed for clients that send a request and then `shutdownOutput()` (covered by `aClientThatHalfClosesStillGetsTheAnswer`). Closing both sides would cut the response. It adds no way past the address check, because the connection was already checked and made. The only cost is the unbounded wait above, which is limited by lease close and the run timeout. Accept; consider the idle-timeout suggestion.

## Review notes (no action)
- Check: decided on the resolved `InetAddress`; every answer checked; the connector gets only an address from the same answer; no second lookup; literal and odd forms (`2130706433`, `0x7f.1`) end up as the resolved address and are blocked. `flag set before 403` is in the code (EgressProxy:677-681) and tested.
- IPv4 table, IPv6 allow-list and exceptions match api.md. Boundary tests on both sides of every range are present. Scoped addresses are blocked.
- `YtDlpClient`: order of arguments and precedence (blocked > runner failure > classified stderr) match api.md; files are removed on a block; a stopped proxy gives FAILED and yt-dlp is not started. `FORMAT`, `--match-filter '!is_live'`, `--downloader native`, `--hls-prefer-native` are pinned in tests.
- Logging: the WARN line has range and port only. No link or address in any log line.
- Unit tests check behaviour (real sockets, real proxy, fake resolver and connector), not a restatement of the code.

## Requirements
- R1 (every resolved address is checked before yt-dlp runs, with the existing UNSUPPORTED message): met - `UrlValidator.validateResolved`, `YtDlpClient` calls it first.
- R2 (all yt-dlp connections checked at connect time, redirects and rebinding closed): met - the proxy resolves once and connects to the checked address; `--proxy` on both calls; ffmpeg-only protocols excluded by `-f`.
- R3 (a blocked connection ends the job as UNSUPPORTED and removes files): met - `lease.blocked()` wins over exit code, TIMEOUT and FAILED; `source.*` deleted.
- R4 (blocked ranges and mechanism recorded; existing links keep working): met for the dev zone - D19 exists, `docs/host-setup.md` updated with the manual real-link check; the real YouTube link stays a manual check by the orchestrator.
- Extra ranges (`0.0.0.0/8`, `198.18.0.0/15`, multicast, `240.0.0.0/4`): met - `AddressPolicy` and `UrlValidator` literal check use the same table.
