# TD17 flows

## Main: one run

```mermaid
sequenceDiagram
  participant PS as PipelineService
  participant YC as YtDlpClient
  participant PR as ProcessRunner
  participant YT as yt-dlp
  PS->>YC: download(url, jobDir)
  YC->>YC: validateResolved(url), open proxy lease, delete stale source.*
  YC->>PR: run(args, downloadTimeout, watchdog)
  PR->>YT: start
  YT-->>PR: stdout: metadata line (pre_process)
  YT->>YT: filter ok, size ok, download source.m4a
  loop every 250 ms
    PR->>YC: watchdog() -> null (size within limit)
  end
  YT-->>PR: exit 0
  PR-->>YC: ProcessResult
  YC->>YC: parse metadata, checks pass, one source file found
  YC-->>PS: DownloadedMedia(metadata, source)
```

## Failure: too long (filter, nothing downloaded)

```mermaid
sequenceDiagram
  participant YC as YtDlpClient
  participant YT as yt-dlp
  YC->>YT: run
  YT-->>YC: metadata line (duration 11000), filter fails, skips, exit 0
  YC->>YC: duration > limit -> JobFailure.tooLong(limit)
  YC-->>YC: remove source.* (none)
```
A collection is recognised by the `v2p-playlist` line of the same run (the entry is skipped before the metadata print, so there is no `v2p-meta`). The same shape gives `UNSUPPORTED` for a live stream, a collection or a missing duration (same checks, same order as today). No bytes were downloaded.

## Failure: file larger than the limit, size known

```mermaid
sequenceDiagram
  participant YC as YtDlpClient
  participant YT as yt-dlp
  YC->>YT: run with --max-filesize
  YT-->>YC: v2p-meta line, "[download] File is larger than max-filesize (N bytes > M bytes). Aborting.", exit 0, no file
  YC->>YC: metadata passes every check, no source file, the size line with N > limit -> JobFailure.tooLarge(limit)
```

## Failure: size unknown (HLS), stopped while downloading

```mermaid
sequenceDiagram
  participant YC as YtDlpClient
  participant PR as DefaultProcessRunner
  participant YT as yt-dlp
  YC->>PR: run(args, timeout, watchdog)
  PR->>YT: start
  YT->>YT: writes source.mp4.part and fragments
  PR->>YC: watchdog(): sum(source.*) > limit
  YC-->>PR: JobFailure.tooLarge(limit)
  PR->>YT: kill process tree, wait, close streams
  PR-->>YC: throws JobFailure TOO_LARGE
  YC->>YC: remove source.*
  YC-->>PipelineService: TOO_LARGE
  PipelineService->>PipelineService: delete job directory, rethrow
```
The user gets "The video file is larger than 2 GB." with no retry button and no deferred entry.

## Failure: other

- Private, age, sign-in, unsupported URL, other yt-dlp errors: non-zero exit, no metadata or metadata ok: `StderrClassifier` as today (`PRIVATE`, `UNSUPPORTED`, `FAILED`).
- Proxy block: the lease records it; the call ends with `UNSUPPORTED` and `source.*` removed, outranking the exit code, a runner failure and a watchdog failure (unchanged rule of D19).
- Timeout: `DownloadTimeout` (`DOWNLOAD_TIMEOUT`, 30 min) covers the whole run; `TIMEOUT` as today. A watchdog failure and the timeout cannot both win: the first one to happen decides.
- No source file without the size line (or only `.part`/`.ytdl`), or more than one source file: `FAILED` (generic message, as T8).
