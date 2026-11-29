# TD18 flows

## Main: source to chunks to transcript

```mermaid
sequenceDiagram
  participant P as PipelineService
  participant F as FfmpegRunner
  participant S as ChunkSplitter
  participant R as ProcessRunner (ffmpeg)
  participant T as TranscriptionClient
  P->>F: toChunks(source, jobDir)
  F->>F: create jobDir/chunks
  F->>S: deleteExisting(chunksDir)
  F->>R: run(chunkArgs(source, chunksDir), ffmpegTimeout)
  R-->>F: exit 0
  F->>S: collect(chunksDir)
  S-->>F: chunk-000.wav ... chunk-NNN.wav
  F-->>P: List<Path>
  P->>T: transcribe(jobDir, chunks, progress)
  T->>T: write transcript.txt, delete chunks/ (best effort)
```

## Failure: ffmpeg exits non-zero

```mermaid
sequenceDiagram
  participant P as PipelineService
  participant F as FfmpegRunner
  participant R as ProcessRunner
  P->>F: toChunks(source, jobDir)
  F->>R: run(args)
  R-->>F: exit != 0
  F-->>P: JobFailure(FAILED)
  P->>P: delete job directory, rethrow
```

## Failure: ffmpeg timeout

`ProcessRunner` throws `JobFailure(TIMEOUT)`; `FfmpegRunner` does not catch it; the pipeline deletes the job directory and rethrows (as for the old two runs).

## Failure: exit 0 but no chunk (for example a source without an audio stream)

`collect` returns an empty list, `toChunks` throws `JobFailure(FAILED)`; the pipeline deletes the job directory. Same outcome as before (old `toWav` threw `FAILED` for no or an empty `audio.wav`).
