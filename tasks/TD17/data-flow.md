# TD17 data flow

```mermaid
flowchart LR
  URL[link] --> YC[YtDlpClient]
  YC -->|one argument list| YT[yt-dlp via egress proxy]
  YT -->|stdout: v2p-meta JSON line, and the size line when refused| YC
  YT -->|source.ext, source.ext.part, fragments| DIR[(jobDir)]
  DIR -->|sum of sizes of source.*, every 250 ms| WD[size watchdog]
  WD -->|JobFailure TOO_LARGE| PR[ProcessRunner kills the tree]
  YC -->|DownloadedMedia| PS[PipelineService]
```

- **Metadata** is one JSON line on stdout, printed at `pre_process` (after extraction, before the match filter and before any download): `%(.{title,duration,is_live,_type,playlist_index})j`. Same fields and same parsing as the old metadata call. It is printed even when the filter then skips the video, so the client always knows why nothing was downloaded.
- **Collection evidence**: `--print "playlist:v2p-playlist %(.{_type})j"` prints one tagged line only when the link is a playlist/collection (never for a single video). A playlist-only link's entry is skipped by `!playlist_index` before the `pre_process` print, so this line, not `v2p-meta`, is the evidence; the message stays "This link is not a supported video.".
- **Duration limit**: `--match-filters "!is_live & duration>0 & duration<=<maxVideoDuration seconds> & !playlist_index"`. A video that fails it (live, no or non-positive duration, too long, a playlist entry) is skipped by yt-dlp before any download (exit 0, no file). The client decides the user-visible failure from the printed metadata, not from yt-dlp's text.
- **Size limit, size known** (an exact length yt-dlp learns from the response, `Content-Length`; `filesize_approx` and other estimates are not relied on, and an estimate alone never rejects a source): `--max-filesize <bytes>`; yt-dlp skips the download: exit 0, no file, and the line `[download] File is larger than max-filesize (N bytes > M bytes). Aborting.` on stdout (needs `--no-quiet`); that line is the evidence for the message.
- **Size limit, size unknown or wrong** (`--max-filesize` does not stop these; verified with an HLS source) (HLS, chunked HTTP, an understated length): the watchdog sums the sizes of every `source.*` file in `jobDir` (the file, `.part`, `.ytdl`, fragment files) and fails the run as soon as the sum is **greater than** the limit. Accounting covers `source.<ext>`, `source.<ext>.part`, `source.<ext>.ytdl` and fragment files such as `source.<ext>.part-Frag12` (all match `source.*`; yt-dlp keeps them in `jobDir` because `-o` puts them there). Nominal poll interval 250 ms. There is **no strict byte bound** on the overshoot: it is what is written during one interval plus the time to list and size the files, thread scheduling and the process-tree kill (a few hundred ms in practice; the runner allows its 5 s cleanup budget). Tests must therefore assert only that the refusal and cleanup happen while the held response is still open and well before `DOWNLOAD_TIMEOUT`, not a byte count or an exact time.
- Units: `MAX_DOWNLOAD_SIZE` is a Spring `DataSize`, binary (`2GB` = 2 147 483 648 bytes, `1MB` = 1 048 576, `1048576B` exact). The same byte count goes to `--max-filesize` and to the watchdog. Stored nowhere; nothing new in `job.json`.
- Files: on every failure of the run the client removes `source.*` in `jobDir` at once (frees the disk before anything else), and `PipelineService` deletes the whole job directory as for every failure.
