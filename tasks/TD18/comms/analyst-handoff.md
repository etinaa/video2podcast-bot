# Analyst handoff — 2026-11-29

Ready for design review: `requirements.md`, `research.md`, and four existing feature files. No new scenarios. Revised blocks: T8 10, T9 2, T11 1, T19 1 (14 total). Original requirement tags remain; `@TD18` identifies edits.

Tester step/mock changes:
- Use one `chunks` process stage instead of `WAV`/`split`. Existing timeout examples are acquisition + chunks; the ffmpeg-error outline is now one scenario for chunks. The existing missing-conversion-output scenario uses the same no-chunks setup wording as the existing empty-split scenario; both blocks remain.
- Accept a pair of nonempty files (`source.m4a`, `chunks/chunk-000.wav`), and a single chunk format assertion. The existing single-file `in the job directory contains ...` wording is reused.
- Assert exactly one ffmpeg invocation with separate source and `chunks/chunk-%03d.wav` output arguments; encode and segment in that command. Segment assertion now expects `pcm_s16le`, not stream copy. Fixtures are written to chunks, not `audio.wav`.
- Snapshot/hash the source and chunks when checking that pending transcription leaves them unchanged; omit the nonexistent intermediate. Existing success cleanup checks target the chunks directory only.
- In held-Whisper T8 checks, verify `audio.wav` is absent while chunks still exist. This verifies elimination of the intermediate independently of final cleanup. Check helpers must not wait for completion while Whisper is held.
- Manual continuity compares concatenated decoded chunk PCM against independently decoded source PCM; ignore WAV headers and keep any test-only reference outside the application job directory. Existing `@manual_media` stays manual.

Validation performed: all four features parsed without errors with local Gherkin 42.0.1/messages 34.2.1; `git diff --check` passed. Scenario-block counts unchanged: T8 26, T9 20, T11 26, T19 20. Expanded cases now 77/37/49/42 respectively; the two obsolete second-stage example cases were removed. No production or `src/it` files edited. Runtime verification remains for Developer/Tester after implementation (`./mvnw verify`, `./mvnw verify -Pmutation`).
