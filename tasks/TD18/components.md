# TD18 components

Goal: one ffmpeg run turns the source into the 16 kHz mono pcm_s16le chunks. `audio.wav` is no longer written.

## What changes

| Component | Change | Why there |
|---|---|---|
| `media.FfmpegRunner` | `toWav(Path, Path)` and `split(Path, Path)` are replaced by one method `toChunks(Path source, Path jobDir): List<Path>`. It owns the chunks dir, the stale-chunk cleanup, the single `run(...)` and the empty-result check. | It already owns every ffmpeg call and the failure mapping (`FAILED`, `TIMEOUT`). |
| `media.ChunkSplitter` (package-private) | `splitArgs(wav, chunksDir)` becomes `chunkArgs(source, chunksDir)`: the arguments now also carry `-vn -ar 16000 -ac 1 -c:a pcm_s16le` and no longer `-c copy`. `collect`, `deleteExisting`, `SEGMENT_SECONDS` stay. | It is the pure argument and file-listing part; the `%` escaping lives here. |
| `job.PipelineService` | Two calls (`toWav`, `split`) become `List<Path> chunks = ffmpeg.toChunks(source, dir);`. | Orchestrates the steps. |
| `transcript.TranscriptionClient` | `deleteTemporaryAudio` no longer deletes `audio.wav`; it deletes `chunks/*` and `chunks/` only. Javadoc updated. | Nothing writes `audio.wav` any more. |
| `src/features` T8, T9, T11, T19 | Analyst rewrites the scenarios that name `audio.wav` (see the list in `api.md`). | Acceptance of the task. |
| `src/it` | Tester updates the ffmpeg mock and the steps that check `audio.wav`. | Owned by the Tester. |
| `docs/decisions.md` | New entry D23. D6 stays as history (its `audio.wav` sentence is superseded by D23). | Decision outlives the task. |

No new component, no new configuration property, no change in `job.json`, `AudioPreparer`, `WhisperClient`, `TranscriptionClient.transcribe` signature or the Telegram side.

```mermaid
flowchart LR
  PS[PipelineService] -->|toChunks source, jobDir| FR[FfmpegRunner]
  FR -->|chunkArgs, collect, deleteExisting| CS[ChunkSplitter]
  FR -->|run args| PR[ProcessRunner / ffmpeg]
  PS -->|transcribe jobDir, chunks| TC[TranscriptionClient]
  TC --> WC[WhisperClient]
  PR -. writes .-> CH[(chunks/chunk-NNN.wav)]
  TC -. deletes after success .-> CH
```

## Alternatives rejected

- Keep `toWav` and `split` but make `toWav` write to a pipe: still two ffmpeg runs, more code.
- A `-f segment` run with `-c copy` of the source: the chunk format would depend on the source codec; Whisper needs 16 kHz mono PCM.
