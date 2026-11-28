# TD16 components

Goal: deliveries stop using the update thread and the job worker; every button edit is built from the stored job; a restart releases sends that were in progress.

## What changes

| Component | Change | Why there |
|---|---|---|
| `job/DeliveryExecutor` (**new**) | Fixed pool of 2 threads (constant `DeliveryExecutor.THREADS`, not configurable: requirements.md puts a configurable count out of scope) named `delivery-N`, unbounded FIFO queue. `submit(Runnable)`, `close()`. | Deliveries need their own workers: not the Telegram update thread (all users wait for an upload) and not `JobQueue` (audio waits behind whole videos). Unbounded FIFO gives "the rest queued in tap order". |
| `bot/DeliveryCallbackHandler` | `handle` only claims, answers the tap, shows the SENDING button and submits the work. Transcript send and audio prepare+send run in a `DeliveryExecutor` task. The `JobQueue` dependency is replaced by `DeliveryExecutor` and `ButtonRefresher`. `editButtons(job, ...)` and the `audioState`/`transcriptState` helpers are removed. | The slow part (upload, ffmpeg) moves off the update thread. |
| `job/ButtonRefresher` / `bot/SummaryButtonRefresher` | Same interface name, new contract: `refresh(JobRecord fallback)` loads the **current** job from `JobStore` and builds the keyboard from it, under a per-job lock that is held until the Telegram edit returns. `fallback` is used only when the job is gone. | One place builds every button edit, so no caller can use a stale snapshot, and edits of one job are applied in the order their loads happen. |
| `job/RetentionSweeper` | Startup recovery is unchanged: it already calls `store.recover` then `buttons.refresh` before the bot is registered and resets every SENDING file to AVAILABLE. **One change:** in `recoverAtStartup` and `sweep` it also refreshes when the sweep removed the directory (`swept.removed()`), with the final record. | The restart release already exists; the refresh on removal gives every removed job an authoritative terminal keyboard (api.md, F9). |
| `job/JobStore` | **No change.** `recover` already moves SENDING to AVAILABLE and keeps expiry. | |
| `job/JobQueue` | Javadoc only: no longer runs audio preparation. Still runs jobs and deferred retries one at a time. | Audio no longer waits behind video jobs. |
| `config/JobConfig` | New bean `DeliveryExecutor` (destroyed with the context). | |
| `config/PipelineConfig` | `SummaryButtonRefresher` gets `JobStore`; `DeliveryCallbackHandler` gets `DeliveryExecutor` and `ButtonRefresher` instead of `JobQueue`. | |
| `config/AppProperties` | **No change** (no new property). | |
| `docs/decisions.md` | D20. | |

Unchanged: `DeliveryService` (claim, complete, release stay as they are), `Keyboards`, `TelegramBot` (still one update thread), `BotUpdateHandler`, `UrlMessageHandler`, `AudioPreparer`.

```mermaid
flowchart LR
  TG[Telegram long polling<br/>1 update thread] --> BUH[BotUpdateHandler]
  BUH --> DCH[DeliveryCallbackHandler]
  BUH --> UMH[UrlMessageHandler]
  UMH -->|submit job| JQ[JobQueue<br/>1 worker: jobs, deferred retries]
  DCH -->|claim| DS[DeliveryService]
  DS --> JS[(JobStore<br/>job.json per job)]
  DCH -->|submit delivery| DE[DeliveryExecutor<br/>2 threads, FIFO]
  DE --> DCH2[delivery task<br/>prepare audio / upload]
  DCH2 --> AP[AudioPreparer / ffmpeg]
  DCH2 --> GW[TelegramGateway]
  DCH2 -->|complete / release| DS
  DCH -->|refresh| BR[SummaryButtonRefresher]
  DCH2 -->|refresh| BR
  RS[RetentionSweeper] -->|recover, sweep| JS
  RS -->|refresh| BR
  BR -->|load current| JS
  BR -->|editButtons| GW
```

## Decisions

- **Own executor, not a second `JobQueue`.** `JobQueue` is a single worker by design (the local models are the bottleneck). Deliveries are I/O and one short ffmpeg run; two at once is the owner's choice. A small dedicated class keeps `JobQueue`'s one-at-a-time promise intact.
- **Pool of 2 shared by audio and transcript, all users.** FIFO order is the tap order because the update thread submits in the order it consumes taps.
- **Button edits are built from the current record, serialised per job.** The lock is in the refresher (not `JobStore`) because it must also cover the Telegram call; `JobStore`'s lock must not be held across network I/O.
- **Restart release reuses the existing startup recovery.** No new persistent state; nothing is resent and no message is sent.
