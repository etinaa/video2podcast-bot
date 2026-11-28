# TD16 data flow

No new stored data and no change to `job.json` (`files.<kind>.state` is `AVAILABLE | SENDING | SENT | EXPIRED` as before).

| Data | From | To | Format / storage |
|---|---|---|---|
| Tap | Telegram | `DeliveryCallbackHandler` | callback data `audio:<jobId>` / `transcript:<jobId>` (unchanged) |
| Claim result | `DeliveryService` | handler | `Claim(outcome, job, file)`; `job` is used only for immutable fields (`chatId`, `title`, `durationSeconds`, `summaryMessageId`); its file states are **never** used to build a keyboard |
| Delivery task | handler | `DeliveryExecutor` | a `Runnable` in memory, lost on restart (its file stays `SENDING` in `job.json` until recovery) |
| Current job | `JobStore` | `SummaryButtonRefresher` | read of `<WORK_DIR>/<jobId>/job.json` on every refresh |
| Keyboard | `SummaryButtonRefresher` | Telegram `editMessageReplyMarkup` | `Keyboards.delivery(jobId, audioState, transcriptState)` (unchanged) |
| File | job directory | Telegram | `sendDocument` / `sendAudio` multipart (unchanged), now on a `delivery-N` thread |

```mermaid
flowchart LR
  A[tap] --> B[claim: AVAILABLE to SENDING in job.json]
  B --> C[refresh: keyboard from current job.json]
  B --> D[(delivery queue, memory)]
  D --> E[upload or ffmpeg + upload]
  E --> F[complete: SENDING to SENT / release: SENDING to AVAILABLE in job.json]
  F --> G[refresh: keyboard from current job.json]
  H[restart] --> I[recover: SENDING to AVAILABLE in job.json]
  I --> G
```

Restart: the in-memory delivery queue is lost. `job.json` still says `SENDING` for those files; `RetentionSweeper.recoverAtStartup` moves them to `AVAILABLE` and refreshes the buttons before the bot is registered. The temporary prepared-audio file of an interrupted run is not deleted by this task (it lives in the job directory and goes with it; the unprepared source stays AVAILABLE).
