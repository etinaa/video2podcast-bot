# TD17 tester — step 1 design review

Reviewed 2026-11-29. Scope: design and acceptance testability only; no tests written or run.

Read the tester/common roles, SPEC.md, tasks/plan.md, TD17 task/brief/requirements/research and all four architecture artifacts, questions/status files, TD17 and T8 features. Inspected the existing FunctionalTest, PipelineWorld, CucumberIT, MediaAssertionSteps and MetadataProjectionIT harness seams.

## Testability map

| Requirement | Observable acceptance evidence | Contract / planned test seam |
| --- | --- | --- |
| R1 single acquisition | Exactly one recorded yt-dlp invocation; same title/duration in Telegram summary and job.json; one completed source | YtDlpClient.download -> DownloadedMedia; fake runner records three-argument run and returns tagged metadata |
| R2 pre-download eligibility | Real local payload endpoint remains untouched for excessive/invalid duration, live and collection fixtures; safe refusal text | Exact match filter, pre_process metadata tag, metadata validation precedence; local real-tool fixtures |
| R3 size configuration and boundary | Default 2 GB message; explicit 1048576B override; equal limit succeeds; larger completed source fails; exact-length refusal before payload bytes | max-filesize argument, positive stdout diagnostic and final-size check; developer unit/config tests cover invalid/overflow values and conversion |
| R4 active disk protection | Held chunked audio/combined video/HLS/DASH response remains held when refusal/cleanup happen; downloader tree stopped before download deadline | ProcessRunner watchdog polls nominally every 250 ms; source.* includes part/fragment/bookkeeping; fake runner may invoke watchdog for deterministic aggregate growth; real local streaming fixtures prove actual cancellation |
| R5 terminal cleanup | Job directory gone; no retry keyboard/deferred item/inference/upload; following submission succeeds; unrelated files unchanged | TOO_LARGE is not service outage; existing pipeline cleanup and queue; Telegram/WireMock/file snapshots |
| R6 retained failures | Private/sign-in/member/age, live, unsupported, duration, timeout and generic failure messages; absent/partial/empty/multiple source anomalies stay generic | Tagged metadata and explicit result-handling order; missing output alone is not size evidence |
| R7 retained successful/safe flow | URL is final literal argument after --; guarded proxy/format/deadline arguments; summary/buttons without upload | Existing URL/proxy harness, new single invocation, existing successful media and delivery regression suite |
| R8 verification/docs | Full verify and developer/orchestrator docs review during implementation | No step 1 build claim; unit coverage gates remain independent of integration tests |

## Coordination and conclusions

- Q-tester-2 resolved by architect answer headed A: Q-architect-2 · tester. Re-read the revised api.md/data-flow.md. Nominal polling plus bounded cleanup replaces a strict overshoot claim; fragment filenames are explicit; filesize_approx is not exact-size evidence. Tests assert refusal/cleanup while held, before deadline, with scheduling/termination allowance.
- Q-tester-1 resolved by A: Q-tester-1 · analyst. Re-read the updated T8 feature and requirements. Refusals now assert one acquisition, eligibility guard arguments and no downstream work. Malformed/title-invalid metadata has a separate generic-failure outline with no payload claim. Only pre-acquisition URL rejection asserts zero invocations. Real local HTTP fixtures provide the no-payload evidence.
- Step 2 must adapt PipelineWorld and every existing ProcessRunner test double to the new three-argument contract and tagged metadata, and remove old metadata/download stage assumptions. Do not modify production code or analyst-owned feature files from the tester role.
- Real playlist-only pre_process behavior remains an explicit implementation verification item, not established by fake metadata. Existing MetadataProjectionIT provides a local XSPF fixture to adapt and strengthen with payload-request assertions.
- Held-stream fixtures need deterministic gates and unconditional teardown/release; using fake exit codes cannot establish cancellation. Real tool tests use local fixtures, no public hosts or secrets.

Design approved: no open tester questions. Approval is limited to design testability; real playlist filtering and active HTTP/HLS/DASH cancellation still require step 2 implementation verification. No implementation has been started.
