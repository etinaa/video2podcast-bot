# TD15 components

One new class is needed. Reason: the masking rules (three regex groups, link forms, the cut) are pure text work with their own tests, and two callers (`YtDlpClient`, `FfmpegRunner`) share the log helper that lives in `YtDlpClient` today. A separate class keeps `YtDlpClient` about running yt-dlp.

| Component | Change | Why there |
|-----------|--------|-----------|
| `media/LogMask` (new, package-private `final`) | `forLog(text, submittedLink)` and `mask(text, submittedLink)`; constants for the placeholders and limits. See `api.md` section 2. | The one place that turns tool output into a log string. |
| `media/YtDlpClient` | `requireSuccess(result, url)` logs `LogMask.forLog(stderr, url)`; classification still on raw stderr; `parse` no longer attaches the Jackson exception (logs its class name only); `forLog` and `LOG_LIMIT` removed. | Owner of the two log lines that could carry a link. |
| `media/FfmpegRunner` | two log calls use `LogMask.forLog(stderr, null)` | Shared helper moved. |
| `StderrClassifier`, `EgressProxy`, `DefaultProcessRunner`, `UrlMessageHandler` | none | Checked line by line in `api.md` section 1; tests pin them. |

```mermaid
flowchart LR
  P[DefaultProcessRunner] -->|ProcessResult stderr| Y[YtDlpClient.requireSuccess]
  Y -->|raw stderr| C[StderrClassifier]
  C -->|Kind| F[JobFailure]
  Y -->|raw stderr + link| M[LogMask.forLog]
  M -->|masked, cut, one line| L[(SLF4J WARN)]
  FF[FfmpegRunner] -->|stderr, no link| M
  X[EgressProxy] -. logs range and port only .-> L
```

Files of TD15 beyond the list in `tasks/todo.md`: `media/LogMask.java`, `media/FfmpegRunner.java` (two lines), tests `LogMaskTest`, `FfmpegRunnerTest`.
