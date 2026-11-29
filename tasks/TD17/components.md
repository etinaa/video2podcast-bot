# TD17 components

One yt-dlp run per job replaces the two runs (metadata, then download). A size limit protects the disk. Only the parts below change.

```mermaid
flowchart LR
  PS[job/PipelineService] -->|download url, jobDir| YC[media/YtDlpClient]
  YC -->|validateResolved| UV[media/UrlValidator]
  YC -->|open lease| EP[media/EgressProxy]
  YC -->|run args, timeout, watchdog| PR[media/ProcessRunner]
  PR --> DPR[media/DefaultProcessRunner]
  YC --> SC[media/StderrClassifier]
  YC -->|JobFailure| JF[job/JobFailure]
  CFG[config/AppProperties.Jobs] --> YC
  PS -->|JobFailure message| UMH[bot/UrlMessageHandler]
```

## Changes

| Component | Change | Why there |
|---|---|---|
| `media/YtDlpClient` | `fetchMetadata` and `downloadAudio` are replaced by one `download(url, jobDir)` returning `DownloadedMedia`. One yt-dlp argument list. Parses the printed metadata, applies the same checks as before (collection, live, no duration, too long), then the size checks. Passes a size watchdog to the runner. | It already owns every yt-dlp argument, the proxy lease and the file cleanup. |
| `media/DownloadedMedia` (new record) | `(VideoMetadata metadata, Path source)` | One return value for the one run. |
| `media/ProcessRunner` | New method `run(args, timeout, watchdog)`; the two-argument `run` stays as a default method with a watchdog that never fires. | The size of a download with no known length can only be watched while the process runs. The runner owns the process and the wait loop. |
| `media/DefaultProcessRunner` | Polls the watchdog every 250 ms inside its wait loop; when it returns a failure, kills the process tree, cleans up like for a timeout, and throws that failure. | Same kill path as the timeout. |
| `media/StderrClassifier` | Unchanged. (Size is not classified from stderr, see api.md.) | |
| `job/JobFailure` | New `Kind.TOO_LARGE`, new factory `tooLarge(DataSize limit)`. | Its own kind so it is not an outage (no deferred retry) and not `TOO_LONG`. |
| `job/PipelineService` | One call `ytDlp.download(url, dir)` instead of two; `meta` and `source` come from the result. | |
| `config/AppProperties.Jobs`, `application.yml` | New `DataSize maxDownloadSize` (`MAX_DOWNLOAD_SIZE`, default `2GB`). `metadataTimeout` is removed (`METADATA_TIMEOUT` is gone). | |
| `SPEC.md`, `docs/host-setup.md`, `.env.example` | Env var list: add `MAX_DOWNLOAD_SIZE`, remove `METADATA_TIMEOUT`; the "before downloading" line in the pipeline section describes the one run. | |

Not changed: `EgressProxy` (block rules and the precedence "a block outranks everything" stay), `UrlMessageHandler` and `JobQueue` (they show `failure.getMessage()` and test only `isServiceOutage()`, so a new kind needs no code there; `TOO_LARGE` is not an outage, so it gets no retry button and no deferred entry), `DeferredJobRunner`.
