# TD22 components

Technical task: no Analyst, no Gherkin. Design fits the existing T18 deferred flow; nothing new is added except one exception kind, one config property and one small functional interface.

## What changes

| Component | Change | Why there |
|---|---|---|
| `media/StderrClassifier` | New kind `BOT_CHECK` for "confirm you're not a bot", checked **before** PRIVATE (the same text contains "sign in"). `private` matches only as a standalone word that is not part of a path. | The one table that turns stderr into a kind. |
| `job/JobFailure` | `Kind.BOT_CHECK`, its fixed message, `isDeferrable()` (= `isServiceOutage() \|\| kind == BOT_CHECK`). `isServiceOutage()` is unchanged. | The failure vocabulary lives here; callers ask one question ("may a later try work?"). |
| `job/PipelineService` | Quick retries around `ytDlp.download`: on `BOT_CHECK` wait the next pause and download again, in the same job and job directory. Pauses come from config; the wait goes through a `Pause` so tests need no real sleep. | Job layer owns stage order and `JobProgress`; `YtDlpClient` stays one stateless run (D21). No stage report during retries, so the status keeps "Downloading…". |
| `job/Pause` (new) | `@FunctionalInterface void sleep(Duration) throws InterruptedException`. | Fake clock for tests; default `Thread::sleep`. |
| `job/DeferredJobRunner` | `onFailure` uses `isDeferrable()` instead of `isServiceOutage()`. | A `BOT_CHECK` that survives the quick retries counts as one failed attempt, same limit and same final message (`gaveUp`). |
| `bot/UrlMessageHandler` | Park when `f.isDeferrable()`; the status text depends on the kind. | Hand-over point from the first run to the deferred queue. |
| `bot/DeferredMessages` | New `PARKED_BOT_CHECK` = "YouTube temporarily refused the download. I will try again later." | Fixed texts of the flow. |
| `config/AppProperties.Jobs`, `application.yml`, `PipelineConfig`, `.env.example`, `docs/host-setup.md`, `SPEC.md` | New `botCheckRetryPauses` (`List<Duration>`), env `BOT_CHECK_RETRY_PAUSES`. | Pauses are configurable so an IT or an operator can shorten them. |

Not changed: `YtDlpClient` (it already calls `StderrClassifier` and throws the kind), `DeferredJobs`/`deferred-jobs.json` (format unchanged, the entry holds no kind), `TelegramDeferredNotifier` (a deferred run that ends in anything but a deferrable failure goes through the existing `failed`; attempts used up go through the existing `gaveUp`), `StatusReporter`.

```mermaid
flowchart LR
  UMH[UrlMessageHandler] -->|run| PS[PipelineService]
  DJR[DeferredJobRunner] -->|run| PS
  PS -->|download| YD[YtDlpClient]
  YD -->|stderr| SC[StderrClassifier]
  SC -->|Kind.BOT_CHECK| YD
  PS -->|sleep| P[Pause]
  PS -. JobFailure BOT_CHECK after quick retries .-> UMH
  UMH -->|park| DJ[(deferred-jobs.json)]
  DJR -->|every interval| DJ
  DJR -->|gaveUp / failed| N[DeferredNotifier]
```

## Decisions made here

1. **Defaults:** 3 quick retries after 30 s, 1 and 2 minutes (`PT30S,PT1M,PT2M`), so at most 3.5 minutes of waiting and 4 yt-dlp runs. An empty list turns quick retries off.
2. **The retries block the job worker** (`JobQueue` has one thread). That is what "the same job" means and what the owner chose; other users' jobs wait up to 3.5 minutes. Accepted, written in D22. Not chosen: re-queueing the job after each pause (needs a scheduler and a status model for a few minutes of wait).
3. **A deferred retry also runs the quick retries** (it calls the same `PipelineService.run`). One attempt of a still-blocked link therefore takes up to 3.5 minutes of worker time, 12 attempts at most. No flag, no second code path. Worth it only if the bot check outlasts the interval; if it proves too costly, set `BOT_CHECK_RETRY_PAUSES` shorter.
4. **Quick retries sit in `PipelineService`, not `YtDlpClient`,** because the wait must not hold a lease or a process, and the job layer already owns the clock and the progress.
5. **Interrupt during a pause** (shutdown): restore the flag and throw `JobFailure.of(FAILED, e)`; the job directory is deleted as for any failure. `DeferredJobRunner.onFailure` already ignores a failure when the thread is interrupted.
6. **Other kinds during a retry end the job at once** with their own message (PRIVATE, TOO_LONG, ...); the existing code path does this since only `BOT_CHECK` is caught.
