# TD18 contracts

## `media.FfmpegRunner` (public)

Removed: `Path toWav(Path source, Path jobDir)` and `List<Path> split(Path wav, Path jobDir)`.

Added:
```java
/**
 * Writes {@code <jobDir>/chunks/chunk-NNN.wav} (16 kHz, mono, pcm_s16le, 600 s each, the last one
 * shorter) straight from {@code source} in one ffmpeg run. Chunks left by an earlier run are
 * deleted first. No full-length WAV is written.
 *
 * @return the chunks in name order, never empty
 * @throws JobFailure FAILED (non-zero exit, no chunk produced, an I/O error on the chunks dir) or
 *     TIMEOUT
 */
public List<Path> toChunks(Path source, Path jobDir);
```
Steps: `Files.createDirectories(jobDir/chunks)` (I/O error is `FAILED`), `ChunkSplitter.deleteExisting`, `run(ChunkSplitter.chunkArgs(source, chunksDir))`, `ChunkSplitter.collect`, empty list is `FAILED`. `encodeM4a`, `probeAudioCodec` are unchanged.

## `media.ChunkSplitter` (package-private)

```java
static List<String> chunkArgs(Path source, Path chunksDir);   // replaces splitArgs
static List<Path> collect(Path chunksDir);                     // unchanged
static void deleteExisting(Path chunksDir);                    // unchanged
static final int SEGMENT_SECONDS = 600;                        // unchanged
```
`chunkArgs` returns exactly, in this order:

```
ffmpeg -nostdin -hide_banner -loglevel error -y
-i <source>
-vn -ar 16000 -ac 1 -c:a pcm_s16le
-f segment -segment_time 600 -reset_timestamps 1
<chunksDir with % replaced by %%>/chunk-%03d.wav
```
Rules: `-c copy` is gone; the `-vn -ar 16000 -ac 1 -c:a pcm_s16le` options come before `-f segment` and apply to the output. The segment format is taken from the `.wav` extension of the pattern. The `%`-escaping of the directory is as before.

## `job.PipelineService`

```java
List<Path> chunks = ffmpeg.toChunks(source, dir);
Transcription transcribed = transcription.transcribe(dir, chunks, progress::transcribing);
```
The `Path wav` variable and the two old calls are removed. Failures propagate unchanged (`JobFailure` kinds FAILED and TIMEOUT).

## `transcript.TranscriptionClient`

`transcribe(Path jobDir, List<Path> chunks, ProgressListener progress)`: signature and behaviour unchanged, except that on success it deletes `<jobDir>/chunks/*` and `<jobDir>/chunks/` and no longer `audio.wav`. Javadoc: "deletes `<jobDir>/chunks/`; keeps source.*".

## Files and configuration

- `job.json`: unchanged. No new property. `jobs.ffmpegTimeout` now covers the one combined run (it used to cover each of two runs; the combined run takes about the time of the old first run plus a small part of the second).
- Job directory after success: `source.*`, `transcript.txt`, `job.json`, and the Telegram-ready `out.m4a` if made. After failure the directory is deleted.

## Scenarios to rewrite (Analyst) and steps (Tester)

Every scenario that names `audio.wav` now checks the chunks instead (the file list is from `grep -n audio.wav src/features`):

| Feature | Line | Rewrite as |
|---|---|---|
| T8 | 104 | `source.m4a` and `chunks/chunk-000.wav` are nonempty; `audio.wav` is not mentioned |
| T8 | 162, 174 | `chunks/chunk-000.wav` contains 16000 Hz mono PCM s16le audio |
| T8 | 220 | the chunks contain 16000 Hz mono PCM s16le audio |
| T8 | 229 (manual) | concatenating the chunks in name order gives the audio of the source without dropped or duplicated intervals (no `audio.wav` to compare with) |
| T8 | 294, 301, 306 | the ffmpeg mock exits 0 but creates no chunk; the mock creates fixture chunks; the chunks contain the fixture bytes. There is one ffmpeg call now, so scenarios about a failing "second" run (`ffmpeg split`) merge into the single failing run |
| T9 | 86 | `source.m4a` and every chunk remain unchanged |
| T9 | 251 | after success the `chunks` directory does not exist in the job directory (no `audio.wav` clause) |
| T19 | 74 | same as T9 251 |
| T11 | 94 | `chunks` does not exist in the job directory (drop `audio.wav`) |

New check the Analyst should add to T8: a source whose ffmpeg run produces no chunk fails with FAILED (the old "no audio.wav" scenario, now about chunks).

Mock contract for the Tester: the single ffmpeg call is recognised by `-f segment`; the mock creates `chunks/chunk-NNN.wav` files and never `audio.wav`.

## Verification

- Unit: `FfmpegRunnerTest` (`toChunks` runs one command with the arguments above, deletes stale chunks, `FAILED` on non-zero exit and on no chunk, `TIMEOUT` propagates, runner called once), `ChunkSplitterTest.chunkArgs` (arguments, `%` escaping), `PipelineServiceTest` (one `toChunks` call, order before `transcribe`, failures delete the job dir), `TranscriptionClientTest` (no `audio.wav` handling).
- `./mvnw verify`, `./mvnw verify -Pmutation`.

Note from the Analyst: held-Whisper T8 scenarios also assert `audio.wav` is absent while the chunks still exist. This holds by design: `toChunks` never writes it.
