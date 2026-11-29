# TD18 research — scenario migration only

Date checked: 2026-11-29. Repository sources are sufficient for this scoped analyst change; no new third-party API claim or ffmpeg option design is needed.

| Source | Fact used |
| --- | --- |
| [TD18 brief](brief.md), [task entry](../todo.md) | One source-to-chunks ffmpeg run; no full WAV; retain 600-second duration, names and transcript results. Update existing scenarios only. |
| [SPEC.md](../../SPEC.md) | Transcription covers the whole recording, supports English/Russian, retains the source for later delivery, and removes working data under the existing lifecycle rules. |
| [FfmpegRunner.java](../../src/main/java/com/video2podcast/media/FfmpegRunner.java), [ChunkSplitter.java](../../src/main/java/com/video2podcast/media/ChunkSplitter.java) | Current flow creates `audio.wav`, then segments it using audio copy. The existing WAV/split stage assumptions and stream-copy assertion must change with direct PCM chunk encoding. These describe the pre-TD18 code, not a new implementation prescription. |
| [T8](../../src/features/T8-media.feature), [T9](../../src/features/T9-transcription.feature), [T11](../../src/features/T11-summary-flow.feature), [T19](../../src/features/T19-language.feature) | Existing checks already cover source preservation, chunk format/order/remainder, full transcripts, cleanup and language. Replace the intermediate-file dependency in place; continuity needs a source-derived PCM reference rather than `audio.wav`. |
| [MediaAssertionSteps.java](../../src/it/java/com/video2podcast/functional/MediaAssertionSteps.java) | Several steps bind old WAV/split process stages or multiple file arguments. Tester must adapt those definitions and mocks; feature parsing alone cannot validate execution. |

The one-run command contract and ffmpeg compatibility verification belong to Architect/Developer. No new acceptance scenario or broader research is requested.
