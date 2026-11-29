# TD18 brief

## Owner's words

2026-11-29: "начни TD18" (the task was already in the backlog from the review of 2026-11-26, finding 10).

## Questions and answers

1. Task type? The change is invisible to the user, but about 15 existing scenarios (T8, T9, T11, T19) and their steps in `src/it` check `audio.wav`, which will no longer be written.
   Owner: technical task, with the Analyst and the Tester ("Technical + Analyst и Tester").
2. The task entry below. Owner: "да, записывай".

## Type and roles

Technical task. Roles: Architect, Analyst (only updates existing scenarios that check `audio.wav`; no new scenarios), Developer, Tester (updates the matching steps in `src/it`), reviewer-claude, reviewer-codex. Design approvals: developer, tester, orchestrator.

## Agreed task

- [~] **TD18 [debt]: Chunks straight from the source in one ffmpeg run** (S)
  - Why: review 2026-11-26, finding 10. The source becomes one full WAV, which is then copied into chunks: about 690 MB of extra disk for a 3-hour video.
  - Acceptance:
    - One ffmpeg command writes the 16 kHz mono pcm_s16le WAV chunks straight from the source; no full-length WAV is written.
    - Chunk length (600 s), naming (`chunks/chunk-NNN.wav`) and transcript results stay the same.
    - Scenarios in T8, T9, T11, T19 that check `audio.wav` are rewritten to check the chunks; they still pass.
  - Verify: `./mvnw verify` (chunk arguments in unit tests; existing transcription scenarios pass); `./mvnw verify -Pmutation`.
  - Depends on: T8
  - Files: `media/FfmpegRunner.java`, `media/ChunkSplitter.java`, `job/PipelineService.java`, `transcript/TranscriptionClient.java`, `src/features` (T8, T9, T11, T19), `src/it`, tests
