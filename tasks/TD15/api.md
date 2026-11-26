# TD15 api.md: masking links and video IDs in yt-dlp logs

Technical task: no HTTP, no files, no configuration. The contract is one new package-private class and the rules for every log line on the yt-dlp path. The Developer builds against this file; the unit tests in `src/test/java` check it.

## 1. Where the leak is today

| # | Place | What it logs | Leak |
|---|-------|--------------|------|
| L1 | `YtDlpClient.requireSuccess` | `"yt-dlp exited with {}: {}"` + `forLog(stderr)` (2000 chars) | **Yes.** stderr holds `[youtube] Extracting URL: https://...`, `ERROR: [youtube] <id>: ...`, redirect URLs, "Unsupported URL: ..." |
| L2 | `YtDlpClient.parse` | nothing directly, but the Jackson exception is attached as the cause of the `JobFailure` (`FAILED`). `UrlMessageHandler.describeCause` logs its first message line. | **Possible.** `JsonParseException` says `Unrecognized token 'https': ...` and quotes stdout (`[Source: (String)"..."`). Stdout of a broken yt-dlp can be a link. `describeCause` only redacts words with `/` or `\`, so `https` alone slips through. |
| L3 | `FfmpegRunner` (two WARN lines) | `YtDlpClient.forLog(stderr)` of ffprobe/ffmpeg | Not the submitted link, but source tags (`comment: https://...`) can be echoed. Same helper, so it is fixed by the same change (see 5). |
| L4 | `YtDlpClient.blocked` | `"Could not remove the files of a blocked download", e` | No link: the exception carries a path under the job directory (`source.*`). Pinned by a test. |
| L5 | `DefaultProcessRunner.outputTooLarge` | `args.get(0)` (program name only) and a fixed cause | No. `args` (which hold the link) is never logged. Rule: keep it so. |
| L6 | `EgressProxy` (3 lines) | `"egress blocked: range={} port={}"`; accept-loop error; debug "Closing a half-closed tunnel" | No. Host, path and the request line are never logged. Pinned by a test. |
| L7 | `UrlMessageHandler.logFailure` | kind + class and first line of the cause, words with `/` or `\` replaced, 200 chars | No change needed once L2 is closed: after TD15 no cause on the yt-dlp path carries yt-dlp text. |
| L8 | `PipelineService`, `DeferredJobRunner`, `JobQueue` | job id, kind; `LOG.error(..., e)` only for non-`JobFailure` runtime errors | No. The yt-dlp path throws only `JobFailure`. |

`JobFailure` messages are fixed sentences already (they never hold the link).

## 2. The new class

`com.video2podcast.media.LogMask` (package-private `final`, no state, no Spring bean). Details in `components.md`.

```java
final class LogMask {

  /** Replaces every http/https URL and the submitted link. */
  static final String URL_PLACEHOLDER = "<url>";
  /** Replaces the video ID after "[extractor] ". */
  static final String ID_PLACEHOLDER = "<id>";
  /** Raw text longer than this is cut before masking (guards the regexes). */
  static final int INPUT_LIMIT = 65_536;
  /** Length of the logged text, counted after masking. */
  static final int LOG_LIMIT = 2000;

  private LogMask() {}

  /**
   * The text for a log line: masked, then cut to LOG_LIMIT, then on one line.
   * @param text           yt-dlp (or ffmpeg) output; null counts as ""
   * @param submittedLink  the link the user sent; null or blank when there is none (ffmpeg)
   * @return never null; contains no CR or LF; at most LOG_LIMIT chars
   */
  static String forLog(String text, String submittedLink);

  /** The masking step alone (no cut, no line flattening). Same rules, for tests. */
  static String mask(String text, String submittedLink);
}
```

No exception is thrown for any input (null, empty, malformed percent escapes, a link that is not a valid `URI`).

## 3. What is masked, exactly

`mask` applies the steps in this order. Matching is case-insensitive where it says so.

1. **The submitted link, in every form yt-dlp may echo.** Build the set of forms from `submittedLink` (skip when null/blank), then replace each form with `<url>`, longest first, case-insensitive literal match:
   - as submitted (trimmed);
   - without the fragment (`#...`);
   - without the scheme (`//host/path?q`, `host/path?q`);
   - the percent-decoded form and the form re-encoded by `java.net.URI` (when parsing fails, only the other forms are used);
   - each of those without a trailing `/`.
   Forms shorter than 4 characters are not used (they would eat ordinary words). The host alone is **not** a form: the redirect case is covered by step 2, and a bare host rarely identifies a video.
2. **Every http/https URL.** Regex `(?i)https?://[^\s'"<>]+` → `<url>`. It stops at whitespace, quotes and angle brackets; trailing `)`, `,` or `.` are masked with the link (over-masking is fine). This catches `Extracting URL: ...`, redirects, "Unsupported URL: ...", `Downloading webpage` messages that quote a manifest URL, and URLs inside JSON snippets.
3. **The video ID after the extractor tag.** Regex `(\[[^\]\s]+\]) [^\s:]+?:(?=\s|$)` → `$1 <id>:`, except when the tag is `[download]` (its `Destination:` / `Got error:` lines carry no ID). The extractor tag (`[youtube]`, `[youtube:tab]`, `[generic]`, `[info]`) and the text after the colon stay. Examples:
   - `ERROR: [youtube] jNQXAC9IVRw: Video unavailable` → `ERROR: [youtube] <id>: Video unavailable`
   - `[info] jNQXAC9IVRw: Downloading 1 format(s)` → `[info] <id>: Downloading 1 format(s)`
   - `[youtube] Extracting URL: <url>` stays as is (`Extracting` is followed by a space, not a colon).
   - `[download] Destination: /w/j1/source.m4a` stays as is.
4. **The same ID elsewhere.** Every ID found in step 3 with 6 or more characters is replaced with `<id>` in the rest of the text where it stands as a whole token (not preceded or followed by `[A-Za-z0-9_-]`). Shorter IDs (for example `v` from `[generic] v:`) are masked only at the place found in step 3, so ordinary words are not destroyed.

The result keeps the extractor name and the reason readable. The video cannot be identified from the log. Masking is idempotent: `mask(mask(x)) == mask(x)`.

Not masked on purpose: the program name, exit code, file names under the job directory (`source.m4a`; the job ID is already logged everywhere), titles (yt-dlp prints no title to stderr here: `--print` goes to stdout, which is never logged).

## 4. Order of work in `YtDlpClient.requireSuccess`

```java
private void requireSuccess(ProcessResult result, String url) {
  if (result.exitCode() != 0) {
    String stderr = result.stderr() == null ? "" : result.stderr();
    if (LOG.isWarnEnabled()) {
      LOG.warn("yt-dlp exited with {}: {}", result.exitCode(), LogMask.forLog(stderr, url));
    }
    throw JobFailure.of(StderrClassifier.classify(stderr));
  }
}
```

Order, by data:

1. **Classification first, on the raw stderr.** `StderrClassifier.classify(stderr)` is called with the unmasked text, exactly as today. A marker inside a link (`.../private-videos`) still counts, as in TD7. `StderrClassifier` does not change. The classified kind is not changed by masking: the masked text is used only for the log line.
2. **Masking before the cut.** `LogMask.forLog` cuts to `INPUT_LIMIT` (65,536), masks, then cuts to `LOG_LIMIT` (2000), then replaces CR/LF with spaces. Masking before the 2000-char cut means a link that straddles the cut is never left as a readable prefix. The 65,536 pre-cut only bounds the regex work. A half link at that edge still matches step 2 as a prefix (`https://exa...`), and the 2000-char cut shows only text in front of it.
3. Line flattening comes last (links hold no whitespace, so it cannot split a match).

`requireSuccess` gets the `url` argument from `fetchMetadata` and `downloadAudio` (they already have it). Visibility of `forLog` in `YtDlpClient` is removed; the call sites in `FfmpegRunner` move to `LogMask` (section 5).

## 5. Every changed or pinned log line

| Line | Change |
|------|--------|
| L1 `YtDlpClient.requireSuccess` | `LogMask.forLog(stderr, url)` as above. |
| L2 `YtDlpClient.parse` | Do **not** attach the Jackson exception. Replace `throw JobFailure.of(FAILED, e)` by a log line plus a plain failure: `LOG.warn("yt-dlp printed metadata that is not valid JSON ({})", e.getClass().getSimpleName()); throw JobFailure.of(JobFailure.Kind.FAILED);` The line has no stdout text. (Guard it with `LOG.isWarnEnabled()` like the neighbours.) The other bad-metadata outcomes (`UNSUPPORTED`, `TOO_LONG`, live, no title) already log nothing and carry no cause. |
| L3 `FfmpegRunner` x2 | `YtDlpClient.forLog(x)` becomes `LogMask.forLog(x, null)`. Two-line change; it is outside the files named in TD15, but it is the same helper, so the owner's rule "no link in logs" holds for ffmpeg stderr too. If the orchestrator wants a strict scope, keep `forLog` as a thin package-private delegate in `YtDlpClient`; the design works either way. |
| L4, L5, L6, L7, L8 | No code change. A test pins each (section 7). |

Rule for everyone who touches the yt-dlp path later: never log `args`, the `url`, `ProcessResult.stdout()`, or an exception message that came from yt-dlp or from Jackson; log stderr only through `LogMask.forLog`.

## 6. Unchanged

`StderrClassifier`, `JobFailure`, `UrlMessageHandler`, `EgressProxy`, `DefaultProcessRunner`, config, `docs/`. No new dependency. No change in what the user sees in Telegram.

## 7. Unit tests (all in `src/test/java`, Developer-owned, `./mvnw verify -Dno-it`)

Log capture helper, shared by the client tests: a logback `ListAppender<ILoggingEvent>` attached to the **root** logger (like `DefaultProcessRunnerTest.capture()`, but on `Logger.ROOT_LOGGER_NAME`, so lines of `YtDlpClient`, `EgressProxy`, `DefaultProcessRunner` are all seen) and detached in `finally`/`@AfterEach`. A helper `logText()` joins, for every event, the formatted message and the message of every throwable in the cause chain. Each test asserts `logText()` contains none of the secrets of that test (`"jNQXAC9IVRw"`, the host, the path, a query value, a redirect URL, `"https://"`).

### `LogMaskTest` (new)

- URL in `Extracting URL:`, in `Unsupported URL:`, in a redirect line, inside quotes and brackets → `<url>`; text around it stays.
- Submitted link forms: as submitted; without scheme; without fragment; percent-decoded; upper-case host; trailing slash. A form of a link with a query string.
- ID: `ERROR: [youtube] jNQXAC9IVRw: Video unavailable` → `ERROR: [youtube] <id>: Video unavailable`; `[youtube:tab]`, `[generic] v:`; `[info] id: Downloading...`; the same ID later in the text is masked, a short ID (`v`) elsewhere is not; `[download] Destination: x` and `[youtube] Extracting URL:` unchanged.
- The extractor name and the reason stay readable (exact expected strings).
- Cut after masking: a link that starts at char 1990 of a longer text is gone (`doesNotContain("http")`), and the output is at most 2000 chars; a text of 5000 chars of other content is cut to exactly 2000.
- One line: CR and LF removed (the old `logTextIsTruncatedAndOneLine` test moves here).
- `null` text, empty text, `null`/blank link, a link that is not a valid URI (`"http://[bad"`), a malformed percent escape (`"https://e.com/%zz"`): no exception.
- Idempotent: `mask(mask(x)).equals(mask(x))`.
- Linear time: a 5 MB input of `"[a] "` repeated and one of 5 MB without spaces finish within a `assertTimeoutPreemptively(2 s)`.

### `YtDlpClientTest` (extended)

Each failure path of the issue, with the log captured:

1. **Non-zero exit**, metadata and download (two tests): stderr with `[youtube] Extracting URL: <submitted link>`, `ERROR: [youtube] jNQXAC9IVRw: Video unavailable`, a redirect URL and the link without scheme. The one WARN line equals `yt-dlp exited with 1: [youtube] Extracting URL: <url> ERROR: [youtube] <id>: Video unavailable ...` (exact string); no secret in `logText()`; the thrown kind is unchanged.
2. **Classification on raw text**: stderr whose only marker is inside a link (`https://x.example/private-videos`) is still `PRIVATE`, and the log line holds no `private-videos`.
3. **Timeout**: runner throws `JobFailure.of(TIMEOUT)` for metadata and download; no log line holds the link or the host.
4. **Runner failure**: runner throws `JobFailure.of(FAILED, new IOException("Cannot run program \"yt-dlp\""))`; no log line (the client adds none) and no secret in `logText()`.
5. **Blocked download**: the real proxy of this test class blocks a request to `internal.example/secret/path?token=abc`; the log has exactly the `egress blocked: range=... port=...` line from the proxy, no host, no path, no token. A second case: the removal of the files fails (existing test `aBlockIsUnsupportedEvenWhenTheFilesCannotBeRemoved`): the "Could not remove" line holds no link.
6. **Bad metadata**: stdout `https://example.com/v?token=abc`, `not json`, `[1]`, `{"title":"T"} trailing` (each `FAILED`): the log line is `yt-dlp printed metadata that is not valid JSON (JsonParseException)` (or the class of the exception), no secret in `logText()`, and `thrown.getCause()` is `null` for these (nothing from stdout reaches `describeCause`).
7. **Success** with stderr full of links and IDs (exit 0): no log event at all.
8. **No argument is logged**: any run with `"https://example.com/v?token=abc"` as the link, all of the above assert `doesNotContain("token=abc")`.

### `FfmpegRunnerTest` (small addition)

ffprobe exit 1 with stderr `comment: https://example.com/watch?v=abc` and ffmpeg exit 1: the logged text holds `<url>`, not the link.

### Other existing tests

`UrlMessageHandlerTest` already captures the failure log; it is unchanged and must stay green. `StderrClassifierTest` is unchanged.

## 8. Coverage / mutation

`LogMask` is pure and fully covered by `LogMaskTest`. For the 85% PIT gate the tests assert exact output strings, not `contains`, so changed placeholders, boundaries and the `>= 6` rule are killed by mutants.

## 9. Answers to the brief's questions

- Mask what: http/https URLs, the submitted link in all echoed forms, the video ID after `[extractor] ` (owner: ID masked too; extractor name and reason stay).
- Placeholders: `<url>` and `<id>`.
- Relative to `StderrClassifier`: classification runs first on the raw text; masking affects only the log string.
- Relative to the 2000-char cut: mask, then cut.
