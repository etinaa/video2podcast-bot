# TD17 research

Checked: **2026-11-29**. Official upstream documentation/source was read through the web tool. These are observations of the linked upstream pages on this date, not claims that every installed yt-dlp build behaves identically. Developer/tester must exercise the project's installed tool against local fixtures.

## External sources

### 1. CLI filters, printing and size flag

Source: [yt-dlp README](https://github.com/yt-dlp/yt-dlp#video-selection), also [verbosity/simulation options](https://github.com/yt-dlp/yt-dlp#verbosity-and-simulation-options).

Facts: `--max-filesize` rejects oversized files. Match filters accept field comparisons and conjunctions; repeated filters are alternatives. `--print` can select a processing stage and implies simulation unless explicitly disabled or a later stage is selected. `--no-playlist` handles a video URL with playlist context.

Implication (analysis): combine eligibility conditions carefully, ensure printing still downloads, and preserve refusal metadata. CLI flags alone do not prove unknown-size protection. No dependency change is needed merely to obtain metadata and download in one invocation.

### 2. Native HTTP downloader checks size when length is known

Source: [official `downloader/http.py`](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/downloader/http.py), specifically `establish_connection` / `download`.

Facts: the max-filesize check is inside the known `data_len` branch. The read/write loop increments `byte_counter`, writes blocks and reports progress; it does not repeat the max-filesize comparison for an unknown total. The comparison for a known length is strictly greater than the configured maximum.

Implication (analysis): retain an inclusive exact-byte boundary and add active protection for unknown/understated lengths. Supplying `--max-filesize` and checking a final file are insufficient evidence for R4. A held chunked response after crossing a small limit can test cancellation without downloading gigabytes.

### 3. Fragmented downloads have additional temporary files

Source: [official `downloader/fragment.py`](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/downloader/fragment.py).

Facts: fragment downloading uses temporary fragment paths and `.ytdl` bookkeeping and can download fragments concurrently. The inspected file contains no `max_filesize` enforcement.

Implication (analysis): HTTP known-length tests alone do not establish a cap on a complete HLS/DASH source. A fragmented fixture and cancellation/cleanup checks must cover temporary files as well as the final source. The architecture must account for in-flight fragments and bounded transient overshoot.

### 4. Filter/printing execution order matters

Source: [official `YoutubeDL.py`](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/YoutubeDL.py), `_match_entry`, `process_info`, and the `before_dl` stage.

Facts: `process_info` checks the match result and can return before the `video` and `before_dl` processing stages; downloading follows `before_dl`.

Implication (analysis): do not assume metadata printed only at a post-filter stage will exist for a duration/live rejection. A successful process exit is also not proof of a downloaded source. Preserve typed user explanations through a defined evidence contract and verify real filter skips with local fixtures.

### 5. Spring size-unit semantics

Source: [Spring Framework `DataSize` API](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/util/unit/DataSize.html).

Facts: sizes are measured in bytes; `KB`, `MB` and `GB` use binary multiples. `1GB` is 1,073,741,824 bytes. Parsing an unqualified number uses bytes by default. The API supports explicit `B` values.

Implication (confirmed by architect in Q-analyst-1): use Spring DataSize, default `2GB` = 2,147,483,648 bytes, and explicit small byte overrides in tests. The owner approved a displayed `2 GB` limit; the architect selected the precise configuration contract. The same answer removes METADATA_TIMEOUT and gives the combined run DOWNLOAD_TIMEOUT (PT30M).

## Repository evidence

- `tasks/TD17/brief.md` and `tasks/todo.md`, TD17: owner requires one invocation, default 2 GB, limit-bearing text, cancellation of unknown-size downloads, cleanup and no retry/deferred retry. Existing private/unsupported/duration messages stay.
- `SPEC.md`: three-hour pre-download duration boundary; single-video flow; audio format preference with combined-video fallback; no upload before taps; failure cleanup; process argument safety; 90% unit line and branch coverage.
- `tasks/plan.md`: single shared video worker, file-backed state and external process wrapper. Its historical metadata/download split is superseded by TD17.
- `src/main/java/com/video2podcast/media/YtDlpClient.java`: current separate metadata/download invocations; bounded selected metadata fields; protocol-filtered format selection; proxy lease and final URL argument; source template and completed-file validation.
- `src/main/java/com/video2podcast/job/PipelineService.java`: currently calls metadata then download; title/duration enter the published job record; failed jobs are discarded.
- `src/main/java/com/video2podcast/job/JobFailure.java` and `media/StderrClassifier.java`: exact current safe messages and private/sign-in/member/age markers; only model-service outage kinds qualify for deferred retries.
- `src/features/T8-media.feature`, `T16-failure-modes.feature`, `T18-deferred-jobs.feature`, `whoami.feature`: reusable Telegram/process/HTTP/file step vocabulary. T8 wording explicitly referring to two invocations needs updating, with tester adapting its step definitions.

## Research conclusion

One invocation is feasible, but there are two independent hazards: a filter skip can lose the evidence needed for the existing message, and max-filesize alone cannot protect unknown-length/fragmented media. Requirements R2 and R4 make both observable without prescribing the internal Java design. This analyst step changes requirements/scenarios only; no runtime safety claim is made before implementation and tests.

## Architect verification follow-up — 2026-11-29

Source: `tasks/TD17/comms/questions.md`, answer A: Q-architect-2, and `tasks/TD17/api.md`, “Verified with yt-dlp 2026.10.26”. This is the architect's reported local experiment, not an analyst-run runtime test.

- The combined filter now includes `duration>0` and `!playlist_index`. Reported local checks reject missing duration, playlist-entry metadata and excessive duration before download. Unset metadata keys are omitted by the pre_process print template. A real playlist-only link remains to be verified by developer/tester.
- With quiet/print arguments, known-length max-filesize refusal can exit zero without a diagnostic message or source file. This finding led to Q-analyst-3; the final command disables quiet mode to retain positive diagnostic evidence, as described below.
- The reported HLS test downloaded the entire 20-second source despite a 1000-byte max-filesize option, reinforcing the need for active growth cancellation. No behavior for an oversized filesize_approx estimate has been verified; scenarios do not claim it.
- The proposed inference “valid metadata + zero exit + no source = too large” also describes an unexplained missing output. The architect accepted Q-analyst-3 and replaced this inference with positive diagnostic evidence, preserving the generic missing-file scenarios and R6.

### Final refusal-evidence contract — answer A: Q-architect-3

Source: `tasks/TD17/comms/questions.md` and `tasks/TD17/api.md`; architect-reported local verification with yt-dlp 2026.10.26, 2026-11-29.

The size-refusal diagnostic is on stdout when quiet mode is disabled. The final command uses `--no-quiet --no-progress` and tags metadata lines with `v2p-meta ` so informational stdout does not get parsed as metadata. A known-size refusal requires valid eligible metadata, zero exit, no completed source and the precise size-refusal line reporting a byte count above the configured limit. Missing output without that evidence keeps the generic failure message. The source's actual size and raw diagnostic text remain absent from the user message. Runtime growth/final-file size checks remain independent evidence for oversize. This closes Q-analyst-3 without changing the owner's requested messages.

## Fixture clarification — Q-tester-5, 2026-11-29

Repository evidence: `media/StderrClassifier.java` deliberately matches `private` as a substring. The original TD17 generic-error example `ERROR: connection reset /private/secret` therefore exercised the existing PRIVATE branch. Requiring a generic reply for that exact input would expand TD17 into classifier changes, contrary to preserving existing failure mapping. The analyst corrected the generic fixture to `ERROR: connection reset /tmp/secret` and added an explicit no-raw-stderr assertion to the failure outline. Private-video examples keep their existing message. No production classifier change is requested.
