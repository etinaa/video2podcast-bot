# TD17 contracts

## `media/ProcessRunner`

```java
public interface ProcessRunner {

  /** As today; equal to run(args, timeout, () -> null). */
  default ProcessResult run(List<String> args, Duration timeout) {
    return run(args, timeout, () -> null);
  }

  /**
   * Runs args[0] with args[1..] (no shell) and waits at most timeout. While the process runs,
   * calls watchdog.get() about every 250 ms (nominal; scheduling and the scan time add delay, so no exact timing is promised) on the calling thread; a non-null result is thrown
   * after the whole process tree was killed and the streams were closed (same cleanup as TIMEOUT).
   * The watchdog is not called after the process ended. If it throws a RuntimeException the run is
   * stopped the same way and the call fails with FAILED.
   *
   * @throws JobFailure TIMEOUT when killed on timeout; FAILED when it cannot start, the thread is
   *     interrupted or the watchdog threw; the failure the watchdog returned
   */
  ProcessResult run(List<String> args, Duration timeout, Supplier<JobFailure> watchdog);
}
```
`FakeProcessRunner` (unit tests) implements the three-argument method and may call the watchdog itself to simulate growth.

## `media/YtDlpClient`

```java
public record DownloadedMedia(VideoMetadata metadata, Path source) {}   // media/DownloadedMedia

/**
 * One yt-dlp run: checks the limits, downloads into jobDir as source.<ext>.
 * @throws JobFailure UNSUPPORTED (bad URL, collection, live, no duration, proxy block),
 *     TOO_LONG, TOO_LARGE, PRIVATE, FAILED, TIMEOUT
 */
public DownloadedMedia download(String url, Path jobDir);
```
`fetchMetadata` and `downloadAudio` are removed. Constructor unchanged: `(ProcessRunner, UrlValidator, EgressProxy, AppProperties.Jobs)`.

### The one argument list (in this order)

```
yt-dlp --no-playlist --playlist-items 1 --no-warnings
  --no-simulate --no-quiet --no-progress
  --print "pre_process:v2p-meta %(.{title,duration,is_live,_type,playlist_index})j"
  --print "playlist:v2p-playlist %(.{_type})j"
  -f <FORMAT>                                   # unchanged protocol allow-list
  --match-filters "!is_live & duration>0 & duration<=<maxVideoDuration.toSeconds()> & !playlist_index"
  --max-filesize <maxDownloadSize.toBytes()>    # plain byte count
  -o "<jobDir with % doubled>/source.%(ext)s"
  --downloader native --hls-prefer-native
  --proxy <lease.proxyUrl()> -- <url>
```
No `--skip-download` and no second call. `--print` alone makes yt-dlp quiet and hides the size-refusal line, so `--no-quiet --no-progress` are added: stdout then holds yt-dlp's info lines too, and the metadata line is the one starting with `v2p-meta ` (the rest is ignored except the one size line below).

### Result handling, in this order

1. Proxy block recorded: `UNSUPPORTED`, `source.*` removed (as D19), whatever else happened.
2. The runner threw a `JobFailure` (TIMEOUT, FAILED, TOO_LARGE): remove `source.*`, rethrow.
2a. (collection evidence) Stdout has a line starting with `v2p-playlist `: the link is a collection -> `UNSUPPORTED`, whatever the exit code or other lines. Reason: for a playlist-only link yt-dlp filters the entry before `pre_process`, so no `v2p-meta` line exists (verified with a local XSPF playlist: exit 0, no file, only `v2p-playlist {"_type": "playlist"}`); the `playlist` print fires only for a collection, never for a single video (verified).
3. Parse the text after `v2p-meta ` on the first stdout line that starts with `v2p-meta ` as the metadata object. If there is no such line: non-zero exit -> `StderrClassifier` kind; zero exit -> `FAILED`. If it is not a JSON object -> `FAILED`.
4. Same checks as the old `parse`, same order: collection (`_type` playlist/multi_video or `playlist_index` present) -> `UNSUPPORTED`; title missing/blank -> `FAILED`; live -> `unsupportedLiveStream()`; duration missing or <= 0 -> `UNSUPPORTED`; duration rounded up to whole seconds > `maxVideoDuration` -> `tooLong(limit)`. These win over the exit code (the filter skipped the video with exit 0).
5. Non-zero exit -> `StderrClassifier.classify(stderr)`.
6. Exactly one non-partial, non-empty `source.*` file -> return `DownloadedMedia` (an empty file counts as no completed source). No file and stdout has a line matching `^\[download\] File is larger than max-filesize \((\d+) bytes > (\d+) bytes\)\. Aborting\.$` whose first number is greater than the limit in bytes -> `tooLarge(limit)` (the numbers are never shown to the user). No file without that line (nothing at all, only `.part`/`.ytdl`, any other anomaly), or more than one file -> `FAILED` (the existing generic message, T8 unchanged).
7. A returned file larger than the limit (yt-dlp finished between two watchdog polls) -> `tooLarge(limit)`, file removed.

Any failure after step 1 removes `source.*` before the exception leaves.

### Metadata line format (for the fake `ProcessRunner` of tests)

Collection marker: a stdout line `v2p-playlist {"_type": "playlist"}` (the object is not parsed; the line prefix is the evidence).

Stdout line `v2p-meta ` followed by one JSON object on the same line, for example `v2p-meta {"title":"Talk","duration":300}`. Other stdout lines are ignored, except the size line of step 6. A fake that prints a bare JSON line without the tag is a stdout without metadata (step 3).

### Watchdog

```java
Supplier<JobFailure> watchdog = () -> sizeOf(jobDir, "source.*") > limitBytes
    ? JobFailure.tooLarge(limit) : null;
```
`sizeOf` sums `Files.size` of regular files matching `source.*` including `.part`, `.ytdl` and fragment files; a file that disappears between listing and size is counted as 0. Strictly greater than the limit fails; equal to the limit passes.

## `job/JobFailure`

```java
public enum Kind { ..., UNSUPPORTED_LANGUAGE, TOO_LARGE }   // appended

public static JobFailure tooLarge(DataSize limit);
// message: "The video file is larger than " + formatSize(limit) + "."
// messageOf(TOO_LARGE) (used by of(Kind)) = "The video file is too large."
```
`formatSize`: exact binary unit, the largest of GB, MB, KB that divides the byte count: `2GB` -> "2 GB", `1MB` -> "1 MB", `1536MB` -> "1536 MB", `1000B` -> "1000 bytes". `isServiceOutage()` is false for `TOO_LARGE`.

## `PipelineService.execute`

```java
progress.downloading();
DownloadedMedia media = ytDlp.download(request.url(), dir);
VideoMetadata meta = media.metadata();
Path source = media.source();
```
The rest is unchanged.

## Configuration

| Property | Env var | Default | Rule |
|---|---|---|---|
| `app.jobs.max-download-size` | `MAX_DOWNLOAD_SIZE` | `2GB` | Spring `DataSize` (`2GB`, `500MB`, `1048576B`; a plain number is bytes). Binary units (1 GB = 1 073 741 824 bytes). Must be > 0, else the application does not start: `IllegalArgumentException("MAX_DOWNLOAD_SIZE must be a positive size")` from the `Jobs` record constructor. |
| `app.jobs.download-timeout` | `DOWNLOAD_TIMEOUT` | `PT30M` | Now bounds the single yt-dlp run (extraction and download together). |
| `app.jobs.metadata-timeout` | `METADATA_TIMEOUT` | removed | There is no separate metadata call. A stale value in `.env` is ignored. |

`AppProperties.Jobs` becomes `(Path workDir, Duration maxVideoDuration, DataSize maxDownloadSize, Duration retention, Duration downloadTimeout, Duration ffmpegTimeout, Duration sweepInterval)`; test constructors must be updated.

## Verified with yt-dlp 2026.10.26 (local HTTP server, direct m4a and a local HLS playlist; Architect, 2026-11-29)

1. `--no-simulate --print "pre_process:%(.{...})j"` prints one JSON line on stdout before the filter and the download, and nothing else. Unset fields are **omitted** (no `"playlist_index": null`), so `isMissingNode()` stays the right test.
2. A video that fails `--match-filters` is skipped before any download: exit 0, no file, no message. The guards `duration>0` and `!playlist_index` are in the filter (a missing duration fails `duration>0`; `playlist_index` present fails `!playlist_index`; checked: a filter with `playlist_index` skips a plain video, `!playlist_index` lets it through), so zero/negative/missing durations and playlist entries are refused before download, as in T8. Java repeats the same checks on the printed line to pick the message.
3. `--max-filesize` with a known `Content-Length` skips the download: exit 0, no file. The reason is on stdout only with `--no-quiet`: `[download] File is larger than max-filesize (176842 bytes > 1000 bytes). Aborting.` (with plain `--print` yt-dlp is quiet and nothing is printed, and `--no-warnings` is not the cause). This line is the observable evidence for the known-size refusal; if a yt-dlp update changes its text, the result is the generic `FAILED` (safe direction) and the watchdog still stops real growth. A unit test pins the exact line. It does **not** stop an HLS download: with `--max-filesize 1000` a 20 s HLS source was downloaded in full. So the watchdog is the only protection for unknown sizes, and an estimated or unknown size alone never rejects a source: only actual bytes on disk (watchdog, final check) or a known length above the limit (`--max-filesize`) do (R3).
4. A real playlist-only link (local XSPF, checked 2026-11-29): the entry is skipped by `!playlist_index` before `pre_process`, so there is no `v2p-meta`; the `playlist:` print gives the `v2p-playlist` marker in the same run. Not checked: a `watch?v=..&list=..` link on a real site (the `--no-playlist` path prints `v2p-meta` as for a single video, as the T8 comment in `YtDlpClient` says). Also that a plain byte count is accepted by `--max-filesize` (accepted in the runs above).
If one fails, tell the Architect.
