# TD22 flows

## F1. Bot check clears during the quick retries (the 2026-11-29 case)

```mermaid
sequenceDiagram
  participant U as UrlMessageHandler
  participant P as PipelineService
  participant Y as YtDlpClient
  participant Z as Pause
  U->>P: run(request, StatusReporter)
  P->>U: downloading() (status "Downloading…")
  P->>Y: download(url, dir)
  Y-->>P: JobFailure BOT_CHECK
  P->>Z: sleep(30 s) (no status edit)
  P->>Y: download(url, dir)
  Y-->>P: DownloadedMedia
  P->>P: ffmpeg, Whisper, Ollama, publish (as today)
```

## F2. Every quick retry refused: hand-over to the deferred queue

```mermaid
sequenceDiagram
  participant U as UrlMessageHandler
  participant P as PipelineService
  participant Y as YtDlpClient
  participant D as DeferredJobs
  participant T as Telegram
  U->>P: run
  loop 1 + 3 runs, pauses 30 s, 1, 2 min between them
    P->>Y: download
    Y-->>P: JobFailure BOT_CHECK
  end
  P->>P: delete job directory
  P-->>U: JobFailure BOT_CHECK
  U->>D: park(request, statusId)
  U->>T: edit status "YouTube temporarily refused the download. I will try again later."
  Note over D: DeferredJobRunner pass after DEFERRED_RETRY_INTERVAL
```

If `park` fails (`DeferredJobsException`), the job fails as today: `tellFailure` sends the fixed BOT_CHECK message ("YouTube temporarily refused the download. Please try again later.") and the status shows "Failed.".

## F3. Deferred pass

```mermaid
sequenceDiagram
  participant R as DeferredJobRunner
  participant P as PipelineService
  participant D as DeferredJobs
  participant N as DeferredNotifier
  R->>P: run(new request, silent progress)
  alt success
    R->>D: remove
    R->>N: completed
  else BOT_CHECK after its own quick retries, or a service outage
    R->>D: recordFailedAttempt
    opt attempts >= DEFERRED_MAX_ATTEMPTS
      R->>D: remove
      R->>N: gaveUp ("We could not process this link. Please send it again later.")
    end
  else any other JobFailure
    R->>D: remove
    R->>N: failed(failure) (its own message)
  end
```

## F4. Other failures

- During a quick retry yt-dlp fails with another kind (for example PRIVATE): `PipelineService` does not catch it; it leaves as today (job directory deleted, message of that kind, status "Failed."). No park.
- Path `/private/...` in stderr: classified FAILED (or UNSUPPORTED etc. by the other markers), no longer PRIVATE.
- Interrupt in `Pause.sleep` (shutdown): flag restored, `FAILED`, directory deleted; no park, no retry.
- Zero configured pauses: first `BOT_CHECK` leaves `PipelineService` at once and is parked (F2 without the loop).
