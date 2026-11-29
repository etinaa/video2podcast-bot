# TD18 data flow

| From | To | Data | Format / place |
|---|---|---|---|
| yt-dlp | `FfmpegRunner` | the source file | `<jobDir>/source.<ext>` (unchanged) |
| `FfmpegRunner` (one ffmpeg process) | disk | chunks | `<jobDir>/chunks/chunk-NNN.wav`, NNN = 000, 001, …; 16000 Hz, mono, pcm_s16le; each 600 s except the last |
| `FfmpegRunner` | `PipelineService` | `List<Path>` | chunk paths sorted by name |
| `PipelineService` | `TranscriptionClient` | `jobDir`, the chunk list | unchanged |
| `TranscriptionClient` | disk | `transcript.txt`; then `chunks/` is removed | unchanged apart from `audio.wav` |

Removed: `<jobDir>/audio.wav` (about 690 MB for a 3-hour video, per review finding 10). Peak disk use is now source + chunks, not source + WAV + chunks.

```mermaid
flowchart LR
  S[source.ext] -->|ffmpeg: -vn -ar 16000 -ac 1 -c:a pcm_s16le -f segment| C[chunks/chunk-000.wav ... chunk-NNN.wav]
  C --> T[TranscriptionClient] --> TT[transcript.txt]
  T -. deletes .-> C
```

Timing note: the chunks are re-encoded from the source in one pass and cut by the segment muxer at about 600 s. Whether the boundaries are sample-exact is not promised; the manual continuity check (decoded chunk PCM against independently decoded source PCM) verifies that nothing is dropped or duplicated.
