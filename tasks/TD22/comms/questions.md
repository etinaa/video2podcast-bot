
## Q-orchestrator-1 · orchestrator → architect
The quick retries hold the single job worker. Owner decision (2026-11-29): shorter pauses, default `BOT_CHECK_RETRY_PAUSES=PT30S,PT1M,PT2M` (at most 3.5 minutes of queue delay per pass); everything else as designed. Please update api.md, flows.md, D22 (default and the consequence numbers) and the brief's example is superseded.

## A: Q-orchestrator-1 · architect
Done. Default is now `BOT_CHECK_RETRY_PAUSES=PT30S,PT1M,PT2M` (3.5 minutes at most per pass) in api.md (config table), flows.md (F1, F2), components.md (decisions 1-3) and D22 (decision and consequences). No other design change.
