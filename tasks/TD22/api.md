# TD22 contracts

## `StderrClassifier` (package-private, `media`)

```java
static JobFailure.Kind classify(String stderr)
```

Order, first match wins (text is lower-cased):

1. `BOT_CHECK` if it matches `confirm you.{1,3}re not a bot` (covers `'` and `’`; yt-dlp text: "Sign in to confirm you're not a bot").
2. `PRIVATE` if one of `sign in`, `members-only` is a substring, **or** the pattern `(?<![\w/\\])private(?![\w/\\])` matches, **or** the existing whole-word `age`.
3. `UNSUPPORTED` if `unsupported url`.
4. `FAILED`.

`private` therefore matches in "Private video", "this video is private.", "(private)" and does not match in `/private/var/x`, `C:\private\x`, `privately`, `deprivate`. Tests: the 2026-11-29 stderr line gives `BOT_CHECK`; the same text with "sign in" still gives `BOT_CHECK`; `/private/tmp/x` alone gives `FAILED`; "Private video. Sign in if you've been granted access" gives `PRIVATE`.

## `JobFailure`

```java
public enum Kind { PRIVATE, UNSUPPORTED, TOO_LONG, FAILED, TIMEOUT, NO_SPEECH,
    SERVICE_UNREACHABLE, SUMMARY_UNREACHABLE, UNSUPPORTED_LANGUAGE, TOO_LARGE,
    BOT_CHECK }                       // new, appended

public boolean isServiceOutage();     // unchanged: SERVICE_UNREACHABLE or SUMMARY_UNREACHABLE
public boolean isDeferrable();        // new: isServiceOutage() || kind == BOT_CHECK
```

`messageOf(BOT_CHECK)` = `"YouTube temporarily refused the download. Please try again later."` (shown only when the link could not be parked; the parked text is `DeferredMessages.PARKED_BOT_CHECK`). `JobFailure.of(Kind.BOT_CHECK)` and `of(kind, cause)` work as for other kinds.

## `Pause` (new, `job`, public)

```java
@FunctionalInterface
public interface Pause {
  void sleep(Duration duration) throws InterruptedException;
}
```

## `PipelineService`

Public constructor unchanged in signature. It passes `Thread::sleep`-based `Pause` to a package-private constructor with one more last parameter `Pause pause` (same delegate shape as `DeferredJobRunner`, for SpotBugs). The pauses are read from `jobs.botCheckRetryPauses()`.

Behaviour of `run(JobRequest, JobProgress)` (the signature and the documented throws are unchanged; `BOT_CHECK` is added to the throws):

```text
progress.downloading()                      // once, before the first run
for i = 0..pauses.size():
    try   media = ytDlp.download(url, dir); break
    catch JobFailure f:
        if f.kind() != BOT_CHECK or i == pauses.size(): throw f
        log INFO "Job {} download refused by a bot check, retry {}/{} in {}"   // no URL
        pause.sleep(pauses.get(i))          // InterruptedException -> Thread.currentThread().interrupt(); throw JobFailure.of(FAILED, e)
```

No `progress` call during retries; `health.requireReachable()` is not repeated. The existing catch in `run` deletes the job directory when the failure leaves.

## `UrlMessageHandler` / `DeferredJobRunner`

- `UrlMessageHandler.runJob`: `if (f.isDeferrable() && tryPark(request, id))` → status text `f.kind() == BOT_CHECK ? DeferredMessages.PARKED_BOT_CHECK : DeferredMessages.PARKED`.
- `DeferredJobRunner.onFailure`: `if (failure.isDeferrable()) { onOutage(job, failure); return; }`. `onOutage` is unchanged (counts the attempt, gives up at `maxAttempts` with `notifier.gaveUp`). No change to `DeferredNotifier`.

## `DeferredMessages`

```java
static final String PARKED_BOT_CHECK =
    "YouTube temporarily refused the download. I will try again later.";
```
`PARKED` and `GAVE_UP` are unchanged.

## Configuration

| Property | Env | Default | Rule |
|---|---|---|---|
| `app.jobs.bot-check-retry-pauses` | `BOT_CHECK_RETRY_PAUSES` | `PT30S,PT1M,PT2M` | comma-separated ISO-8601 durations; each is waited **before** one extra download; an empty value means no quick retries; a negative duration is rejected at startup (`IllegalArgumentException("BOT_CHECK_RETRY_PAUSES must not contain a negative duration")`); zero is allowed (tests). |

```java
public record Jobs(Path workDir, Duration maxVideoDuration, DataSize maxDownloadSize,
    Duration retention, Duration downloadTimeout, Duration ffmpegTimeout,
    Duration sweepInterval, List<Duration> botCheckRetryPauses) {
  // compact constructor: null -> List.of(); reject negatives; List.copyOf
}
```

The new component is appended last; callers that build `Jobs` (tests, `AppPropertiesTest`) pass it. Update `.env.example`, `docs/host-setup.md` and the env table in `SPEC.md`.

Unchanged: `deferred-jobs.json` format, `app.deferred.*`, Telegram texts other than the one new text, HTTP.
