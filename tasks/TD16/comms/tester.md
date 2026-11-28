# TD16 tester — Step 1 design review

Reviewed tester/common role rules, SPEC.md, tasks/plan.md, TD16 brief and backlog acceptance, requirements R1–R8, research, components, data-flow, flows F1–F10, api.md, existing question resolution, and TD16/T13/T14 feature changes against the current integration harness.

The contracts support observable tests through real Spring wiring, sequential Telegram updates, independently held Telegram/Whisper HTTP responses, process-boundary fixtures, persisted job.json and scheduled retention. No production-only test API is required. Existing TranscriptWorld parallel per-update dispatch must not be reused for responsiveness proof: enqueue through the normal single-thread consumer/list entry point. Capture edit request arrival separately from completion, and wait for completion before interpreting the displayed keyboard. For cleanup during a held edit, trigger/observe the registered scheduled pass asynchronously so the test can observe deletion and then release the HTTP barrier. A crash-restart case needs a disposable application process rather than orderly context.close(), which drains the delivery executor.

Developer unit-test obligations remain executor FIFO/configuration/lifecycle/rejection, stale nonterminal fallback after removal, current-record reads under edit ordering, load failures, and persistence failure after successful upload. Functional scenarios cover external delivery behavior. Synchronous tap-time keyboard waits and lock striping are explicitly documented limits; the held-upload responsiveness tests must leave edit/answer endpoints responsive.

Open: Q-tester-1 requests the R3 scenario with both delivery slots occupied; the current one-held-upload video case cannot exclude accidental sharing of a two-thread pool. No other blocking contract/scenario question found. Approval pending that answer/update. No tests written and no implementation build run in Step 1.

## Review closure — 2026-11-28

Reviewed A: Q-tester-1 and the added @R1 @R3 scenario `A new video publishes at position one while both delivery slots are occupied`. It holds both upload responses, establishes an empty video queue, asserts acknowledgement position 1 and summary publication before either release, and explicitly verifies both uploads remain held afterward. This closes the coverage gap. The scenario is testable through the existing contracts and boundary fixtures. No open tester design questions remain; design approved. Scoped git diff --check passed. No tests written or implementation build run; Step 2 awaits the orchestrator.

## Approval renewed after reset — 2026-11-28

Rechecked the final TD16 feature, requirements.md and research.md after the approval reset. The both-slots-held scenario and its queue position 1, acknowledgement, summary and responses-still-held assertions consistently close Q-tester-1; the requirements and research reflect the same scope and 38-case analyst validation. No open tester design questions. Renewed approval below the reset marker. Scoped git diff --check passed; no tests written or run.
