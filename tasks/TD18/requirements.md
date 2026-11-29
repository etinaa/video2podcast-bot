# TD18 requirements — direct source-to-chunk conversion

Date: 2026-11-29. Authority: [brief](brief.md), TD18 in [todo](../todo.md), and [SPEC.md](../../SPEC.md). This is a technical delta; existing product behavior remains applicable.

## R1 — Produce Whisper chunks directly

Acceptance criteria:
- One ffmpeg invocation reads the downloaded source and writes `chunks/chunk-NNN.wav`, starting at `chunk-000.wav`, with 600-second segments and a final remainder.
- Chunks contain 16000 Hz mono signed 16-bit little-endian PCM (`pcm_s16le`) in WAV containers. Video is excluded. Source and output are separate process arguments.
- No full-length intermediate WAV is written. The existing held-Whisper scenarios check a nonempty/compatible chunk and the absence of `audio.wav` before successful transcription can remove temporary files. The process-mock scenarios check one invocation with the source input and `chunks/chunk-%03d.wav` output pattern, encoding and segmentation options together.
- The source stays unchanged, including separate m4a, combined mp4 and WebM sources. Existing chunk order and remainder checks remain: 1250 seconds gives approximately 600, 600 and 50 seconds; the 59/45/600-second and three-hour checks remain in their existing scenarios.
- The existing manual continuity check compares concatenated decoded chunk PCM with the downloaded source independently decoded to the same PCM format, without dropped or duplicated intervals. Compare audio samples rather than WAV headers; a test reference must be outside the application's job directory and is not a pipeline intermediate.

## R2 — Preserve transcription, cleanup and failure behavior

Acceptance criteria:
- Existing Whisper request order, retry/progress/language behavior and transcript text assertions are unchanged. In particular, the three-hour English/Russian scenarios still cover all 18 chunks.
- While a later Whisper answer is held, the source and every chunk remain unchanged and no transcript is published. After the complete transcript is persisted, the chunks directory is removed and the source remains available. T11 continues checking the published transcript and retained source with no temporary chunks.
- The existing missing-output, nonzero-exit and timeout scenarios now target the single chunk-producing operation. Keep the same generic/timeout replies and stderr masking. The former WAV/split timeout rows collapse into one `chunks` row; the ffmpeg error outline becomes the same existing scenario for the single `chunks` operation.

## R3 — Update existing scenarios only

Acceptance criteria:
- Change only the affected existing scenarios in `T8-media.feature`, `T9-transcription.feature`, `T11-summary-flow.feature` and `T19-language.feature`; do not add a feature, scenario or example case. Existing requirement tags keep their original task meanings; `@TD18` marks the revised scenarios.
- Besides direct `audio.wav` checks, adapt the existing two-stage timeout/error cases and stream-copy argument check, which otherwise contradict R1. The orchestrator confirmed this scope on 2026-11-29.
- Keep existing manual checks tagged `@manual_media`. Tester owns matching steps and mock behavior in `src/it`; Developer owns unit checks of the command arguments and production changes. Internal Java APIs are not Gherkin steps.

## Verification and scope limits

Analyst validation: parse the four features with the repository's Gherkin parser, confirm the scenario count is unchanged, and inspect the diff. After implementation and step adaptation, Developer/Tester run `./mvnw verify` and `./mvnw verify -Pmutation` as required by the brief. Parsing alone does not establish runnable step coverage or passing behavior.

Out of scope: new scenarios, new product behavior, changed chunk length/naming, transcript/language/retry rules, audio delivery/re-encoding, unrelated scenarios, new configuration, and implementation design beyond the observable command/file contract above. No open product question.

## Existing-step clarification — Q-tester-1

The existing T14 live-retention step in `RetentionAssertionSteps.liveFiles()` also embeds an `audio.wav` expectation. Tester should require source plus chunk files instead and preserve `liveUnchanged()` byte checks for all snapshotted files. T14's Gherkin already describes source and transcription inputs correctly and stays unchanged. This necessary step adaptation is in scope; retention behavior and scenario scope do not change.
