# TD22 data flow

| Data | From → to | Format / where stored |
|---|---|---|
| yt-dlp stderr text | `DefaultProcessRunner` → `StderrClassifier` | String, in memory; logged only through `LogMask` (as today) |
| `JobFailure.Kind.BOT_CHECK` | `StderrClassifier` → `YtDlpClient` → `PipelineService` | exception, no payload besides the fixed message |
| Retry pauses | `application.yml` / env `BOT_CHECK_RETRY_PAUSES` → `AppProperties.Jobs` → `PipelineService` | `List<Duration>`, ISO-8601 |
| Parked link after hand-over | `UrlMessageHandler` → `DeferredJobs` | `deferred-jobs.json`, **format unchanged** (url, owner, chat, status message id, attempts, park time). The entry does not record why it was parked. |
| Status texts | `UrlMessageHandler` / `TelegramDeferredNotifier` → Telegram | Edit of the status message; quick retries send nothing |

Job directory: the one created by `PipelineService.execute` is reused by every quick retry; `YtDlpClient.download` deletes `source.*` of a failed run before it throws and again before the next run, so nothing from the refused run remains.

```mermaid
flowchart LR
  cfg[BOT_CHECK_RETRY_PAUSES] --> AP[AppProperties.Jobs] --> PS[PipelineService]
  PS -->|url, jobDir| YD[YtDlpClient] -->|stderr| SC[StderrClassifier]
  SC -->|BOT_CHECK| PS
  PS -->|JobFailure| UMH[UrlMessageHandler]
  UMH -->|park: url, owner, chat, status id| DJ[(deferred-jobs.json)]
  UMH -->|PARKED_BOT_CHECK| TG[Telegram]
  DJ --> DJR[DeferredJobRunner] -->|gaveUp text| TG
```
