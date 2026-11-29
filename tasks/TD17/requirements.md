# TD17 requirements — one bounded yt-dlp run

Status: analyst draft for team review. Date: 2026-11-29.

## Objective and authority

Download one video's source and obtain its metadata in one yt-dlp invocation, while protecting the disk from oversized sources. Authority: `SPEC.md`, TD17 in `tasks/todo.md`, and the owner decisions in `tasks/TD17/brief.md`. This delta replaces T8's separate metadata/download sequence; other product limits and TD5/TD7 protections remain applicable.

The default limit is **2 GB**, supplied by `MAX_DOWNLOAD_SIZE`. It limits the downloaded source, including a combined video-and-audio fallback, rather than Telegram's later 50 MiB audio upload or the generated WAV/transcript. The architect confirmed Spring DataSize binary units in the answer to Q-analyst-1: `2GB` = 2,147,483,648 bytes, `1MB` = 1,048,576 bytes, and an unqualified integer is bytes. Use explicit `1048576B` in small-fixture tests. Formatting uses the largest exactly divisible GB/MB/KB unit, otherwise bytes (e.g. `1000 bytes`).

## Requirements and acceptance criteria

### R1 — One invocation obtains metadata and downloads one source

- A permitted submission that reaches media acquisition starts exactly one yt-dlp process. That run supplies the title and duration used in the summary and `job.json`, and writes the source used for transcription and later audio delivery.
- There is no separate metadata-only process, second probe, or fallback process to recover metadata. A rejected source can still have one invocation; “no download” means no media payload, not no yt-dlp invocation. Preflight or URL rejection can have zero invocations.
- Retain the preference `bestaudio[ext=m4a]/bestaudio/best` with TD7's protocol restrictions. A source with only combined video/audio remains supported.
- A URL with video and playlist context processes only that video; a playlist-only URL is refused rather than downloading its first entry. Preserve the title-independent `source.<ext>` output and exactly one nonempty completed source requirement.

### R2 — Enforce duration and metadata eligibility before media download

- Default `MAX_VIDEO_DURATION=PT3H` accepts 10800 seconds and refuses 10800.1 or 10801 seconds before media payload is fetched. `PT2H` accepts 7200 and refuses 7201. The refusal names the configured limit.
- A live stream, missing/null/nonnumeric/zero/negative duration, or collection is refused before media payload is fetched. Live streams retain their specific message; other unsupported metadata retains the unsupported message.
- Malformed/nonobject metadata and a missing/blank title cannot produce a successful summary or proceed to transcription. They retain the generic processing-failure message. The no-payload guarantee applies to the live/duration/collection guards above. Corrupt printed metadata or an invalid title can be discovered after the acquisition run; those failures make no claim that the run fetched zero media bytes.
- Metadata must still be available to distinguish filter refusal reasons even if yt-dlp skips an entry without a nonzero exit. A skipped entry must never be mistaken for success or reported as a generic missing-file failure when a known refusal reason is available.

### R3 — Configurable source size with an inclusive boundary

- `MAX_DOWNLOAD_SIZE` defaults to 2 GB and is configurable independently from video duration, deadlines and Telegram's audio upload limit. Use a positive byte limit; invalid/nonpositive/overflowing configuration must fail before accepting work rather than disable protection.
- A selected source with a known exact size greater than the limit is refused before its media payload is downloaded. Exactly the limit is allowed; a source one byte larger is refused.
- Unknown or estimated size alone must not prevent an otherwise eligible source from downloading. Actual bytes remain subject to R4. A final source larger than the limit cannot proceed, including when the estimate understated its size or completion races with limit detection.
- Tests may use a small explicit byte limit rather than allocate a 2 GB fixture. The default's byte conversion and configuration validation are unit/configuration checks.

### R4 — Stop growing downloads while they run

- Enforce actual downloaded source size during download for unknown-length HTTP, fragmented HLS/DASH and underestimated sources. Checking only metadata, the final completed file, or the process deadline is insufficient.
- Once downloaded data passes the limit, stop the downloader and its child processes promptly, without waiting for the remaining source, the end of a held stream, or `DOWNLOAD_TIMEOUT`. No further media stage starts.
- Partial source files, fragment files and download bookkeeping must not provide a path to unbounded disk growth. Protection applies to the combined-video fallback as well as audio-only sources.
- A deterministic test holds the remaining stream open after bytes exceed a small configured limit; the size refusal and cleanup occur while the stream is still held. Repeat for a fragmented source. Architecture must document the detection interval/buffer bound and how fragment temporary files are accounted for; this requirement does not invent a zero-byte transient overshoot guarantee.

### R5 — Size failure is clear, terminal and cleaned up

- Both known-size refusal and runtime cancellation give the same English message: `The video file is larger than <configured limit>.` With the default, exactly `The video file is larger than 2 GB.` A configured 1 MB limit is shown as `1 MB`, rather than a hard-coded 2 GB.
- Do not expose stderr, source URLs, credentials, filesystem paths or stack traces in the chat. No retry button is offered; no deferred entry is created and no scheduled download retry occurs for this failure.
- Remove the failed job's entire working directory, including completed/partial sources, fragments, metadata and bookkeeping. Send no summary/download keyboard, audio or transcript; make no ffmpeg, Whisper inference or Ollama chat request for the refused source. Health probes before media acquisition are allowed.
- Cleanup is scoped to the failed job: other retained jobs, access data and unrelated deferred entries stay intact. A following queued submission can succeed after cancellation.

### R6 — Preserve existing media failure messages

- Retain the existing stderr classifier for these legacy failures; refining broad private/sign-in/member/age marker detection is outside TD17. Generic-error fixtures must not contain those legacy markers (Q-tester-5).
- Private/sign-in/member-only/age-restricted refusal: `This video is private or needs a sign-in.`
- Unsupported URL, blocked destination, collection, or unusable duration: `This link is not a supported video.`
- Live stream: `Live streams are not supported.`
- Duration refusal: `The video is longer than 3 hours.` by default, or the configured duration, e.g. `The video is longer than 2 hours.`
- Other download/process/metadata/completed-file failure: `Could not process this video. Please try again later.` Deadline expiry: `Processing took too long and was stopped.`
- A missing completed source alone is not evidence of oversize: a zero exit with valid metadata but no file, only partial/bookkeeping files, or multiple sources retains the generic processing-failure message unless positive size-refusal evidence exists. Per the answer to Q-analyst-3, the command enables the stdout size-refusal line with `--no-quiet --no-progress` and tags metadata separately; the known-size classification requires the precise refusal diagnostic reporting bytes above the configured limit. Raw diagnostic numbers are never shown to the user. Unit tests cover diagnostic parsing and false matches.
- Every failure cleans up the job and produces no summary or upload. A duration filter rejection must retain the duration explanation even if the tool exits zero. Size classification must not turn unrelated errors into size refusals. Raw tool text remains private.

### R7 — Preserve the safe execution and successful user flow

- Keep existing URL validation and the TD7 egress proxy/DNS/redirect restrictions. Every network request made by the single run stays behind the guarded proxy; no extra network-capable downloader is introduced.
- The URL is one literal final argument after `--`; punctuation is never executed by a shell. Retain single-video selection and bounded stdout/stderr draining.
- Keep deadlines and process-tree cancellation. Per the architect answer to Q-analyst-1, `DOWNLOAD_TIMEOUT` (default PT30M) covers extraction and download together. Remove `METADATA_TIMEOUT`; a stale environment value is ignored and must not create a second timer/process. A size stop must remain a size refusal rather than a timeout when it is detected first; a proxy block keeps TD7 precedence.
- For eligible source bytes at or below the size limit, existing queued/downloading/transcribing/summarizing progress and the summary with its real title, duration and both download buttons remain. No audio/transcript is sent before a button tap; existing delivery and retention behavior is unchanged.

### R8 — Document and verify the contract

- Developer/orchestrator update the environment list in `SPEC.md`, `.env.example`, runtime configuration and `docs/host-setup.md` with the default, units, positive-value rule, removal of `METADATA_TIMEOUT`, combined `DOWNLOAD_TIMEOUT`, unknown-size protection and clear distinction from Telegram's upload limit. Analyst does not edit files owned by those roles.
- Functional acceptance uses Telegram updates, fake-process recordings, files and local HTTP mocks. Real-tool local fixtures must also verify duration filtering and unknown-size/fragment cancellation; fake exit codes alone cannot prove disk protection.
- Internal failure-kind mapping, byte formatting/conversion, invalid configuration, process cancellation races, bounded output and deadline mechanics belong in unit/configuration/process tests. Gherkin must not call internal Java classes or methods.
- Final task verification is `./mvnw verify`, with the existing independent 90% unit line/branch coverage gates and static checks preserved. No external services, credentials or public video hosts are needed.

## Scenario coverage and existing features

`src/features/TD17-bounded-download.feature` covers R1–R7. R8 is checked by documentation review and the task's verification command. Existing T8 scenarios remain regression coverage for URL limits, extraction/chunks and media formats. Wording that assumed two yt-dlp processes is updated to one run; tester-owned step definitions must follow that wording without changing `.feature` files. Per Q-tester-1, process mocks assert one invocation plus the pre-download guard arguments and absence of downstream ffmpeg/model requests; they do not prove that the real tool fetched zero payload. The real-tool TD17 eligibility scenarios establish zero media payload requests. Malformed/nonobject or title-invalid metadata scenarios assert one invocation and safe failure with no downstream work, without claiming that media payload could not have been fetched by that invocation. Existing T18 scenarios remain authoritative for real model-service outages; oversized media must never enter that path.

## Out of scope

- Changing audio conversion, chunk creation, transcription, summary generation or delivery compression; TD18's direct-to-chunks optimization.
- New source formats/protocols, playlist expansion, automatic retries of permanent media failures, per-user quotas, concurrent video jobs or a configurable whole-volume quota.
- Changing access control, retention, service-outage retry policy, public hosting or Telegram upload approach.
- A precise zero-overshoot filesystem quota. The agreed behavior permits detection after downloaded data passes the limit, but requires active bounded cancellation.

## Open technical coordination

Q-analyst-1 is answered: binary DataSize units, one DOWNLOAD_TIMEOUT, METADATA_TIMEOUT removed. Q-analyst-2 is answered: the pre-download filter now includes positive duration and exclusion of playlist entries; pre_process printing omits unset keys. The architect verified local tool behavior for missing duration and filter skips. Q-analyst-3 is answered: disable quiet output, tag metadata, and use positive stdout refusal evidence to distinguish known-size rejection from unexplained missing output. No analyst questions remain open. The real playlist-only fixture still needs developer/tester verification. The current design polls aggregate `source.*` sizes every 250 ms and checks the final source for completion races. Tests must allow bounded scheduling/termination time, but cannot wait for download completion. Any unresolved product decision goes to owner through the append-only questions log.
