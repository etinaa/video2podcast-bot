# TD14 Tester — Step 1 design review

Reviewed SPEC.md, tasks/plan.md, TD14 Acceptance in tasks/todo.md, brief.md, components.md, data-flow.md, flows.md, api.md, and the existing functional harness / pipeline cleanup. Technical task: no Analyst, requirements.md, Gherkin, or feature changes. No integration tests written or run during this step. A local-only ffmpeg design probe was run during follow-up review (see Q-tester-2).

## Verdict

APPROVED design. Q-tester-1 is resolved: recorded blocks override runner TIMEOUT/FAILED, with download cleanup. Q-tester-2 is resolved by the protocol allow-list on every format alternative, native HLS/DASH arguments, and the download live-entry filter; api.md, components.md and D19 now correct the RTMP bypass claim. The resolver/connector seams support deterministic, network-free *IT tests. This approves the contracts and testability, not implementation or runtime acceptance.

## Acceptance-to-test plan for Step 2

| Acceptance / contract | Planned functional assertions |
|---|---|
| DNS name resolves internally before yt-dlp | Feed an allowed user's update to the real application with healthy local service stubs; controlled DNS returns loopback; existing unsupported-link message; runner never invoked; no retained job directory. Cover mixed public/internal answers in both orders so every answer is checked. |
| Redirect to internal host | Fake ProcessRunner reads the supplied --proxy and credentials, requests a public-address stub via the real proxy, receives a real 302, follows through the same proxy to an internal DNS name; 403; no connector call for the internal address and no internal-server request; unsupported message. |
| Rebinding | Controlled answers public at pre-check, internal at proxy lookup; no upstream connection; unsupported. Reverse order rejected before runner invocation. Separately change DNS after proxy lookup and assert the connector receives exactly the checked public address without another lookup for that request. |
| All yt-dlp stages / destinations guarded | Exercise metadata and download independently, plus a second public media/CDN hostname and its blocked variant; assert proxy arguments on both runs. Assert --downloader native and --hls-prefer-native on both calls, plus the exact protocol-filtered -f alternatives and --match-filter !is_live on download. Developer unit tests pin these arguments too. Real selector behavior and absence of direct RTMP connections require the separate yt-dlp validation described in api.md; the fake runner cannot prove those properties. |
| Blocked job cleanup / classification | During download create partial source.* files, trigger a proxy block, return nonzero and separately zero with valid output; both unsupported, job directory removed, no uploads or summary and no deferred outage entry. Cover blocked-then-runner-throws TIMEOUT/FAILED as UNSUPPORTED with cleanup; corresponding unblocked runner errors retain their kinds (Q-tester-1 resolved). |
| Valid public traffic | HTTP absolute-URI/body forwarding and CONNECT tunnel bytes through the real proxy/local upstream; connector sees checked public addresses only; public link continues to the ordinary summary flow. Real YouTube/T17 smoke compatibility remains a separate manual verification, not a claim based on fake yt-dlp. |
| Failure isolation / lease lifecycle | DNS failure or empty answer gives 502 without blocked flag and normal FAILED handling; unavailable proxy starts no runner; missing/wrong/closed credentials give 407 before DNS or upstream access; close releases sockets. |
| Range policy / documentation | Developer owns unit coverage of every range/boundary and updates to docs/decisions.md and docs/host-setup.md; Tester adds representative mixed IPv4/IPv6 resolved-answer integration coverage. |

## Harness approach

Use real Spring wiring, UrlValidator, YtDlpClient and EgressProxy. Override only the documented HostResolver, UpstreamConnector and ProcessRunner seams; Telegram/Whisper/Ollama remain local stubs. No public DNS or external service calls. Record DNS calls and connector destinations; use local socket/stub observations to verify denied destinations are never contacted. Use bounded waits and per-test state, not sleeps. Reuse FunctionalTest/PipelineWorld infrastructure as appropriate; isolate the controlled resolver configuration from existing functional contexts.

## Resolved questions and validation boundaries

- Q-tester-1: accepted api.md step 5 and flows F7/F9; test blocked and unblocked runner failure precedence.
- Q-tester-2 / Q-orchestrator-1: accepted protocol filtering before downloader selection, native downloader pins, and live-entry filtering. Unsupported non-HTTP media produces FAILED without a download connection; an actual proxy block still produces UNSUPPORTED.
- Developer owns argument-pinning unit tests and host-setup documentation; real yt-dlp selector validation and YouTube/T17 smoke checks remain runtime acceptance work. A simulated selector check alone must not be described as exercising the network download path.

No open Tester design questions. Design approval recorded in comms/approvals.md. Do not start Step 2 until instructed by the orchestrator.

## Re-review after approval reset

Re-read the current api.md, components.md, flows.md, data-flow.md, D19, TD14 Acceptance, and answers A: Q-orchestrator-1 / Q-tester-1 / Q-tester-2 after the orchestrator reset approvals. Confirmed protocol allow-list on every format alternative, native downloader pins, download live-entry filter, blocked-first failure precedence and cleanup. No new Tester design questions. APPROVED design again; the validation boundaries and Step 2 test plan above still apply. No IT tests written or run.

Reviewed SHA-256 snapshots:

```text
8adeda1e38fc76033bc54dec668ae80788b7cdfdc715759e10304cb35bcd08b6  tasks/TD14/api.md
7ea256e5b6e4b52a07740aeb7870a7e9c8affb062794108f75f58dd6237a05d1  tasks/TD14/components.md
10702c81a216f0b2932204946de8d2a508cd5703c9144ee6f2b5005de586e37e  tasks/TD14/flows.md
c7da071c7356abbc258fe22ebaac82908f39822ce9b7a87a05b46ad1508877e8  tasks/TD14/data-flow.md
3912597a3eac49c7f5cac15b9445b373fa382259b0307178e9faf9839d931f1c  docs/decisions.md
```
