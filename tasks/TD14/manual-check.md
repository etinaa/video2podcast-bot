# TD14 manual checks

Date: 2026-11-26. Bot image `e8c4207a7bba`, built from `main` at `929270c` (TD14 and TD21), container recreated with `podman compose up -d --build` and then `podman compose up -d --force-recreate` (the first command rebuilt the image but kept the old container). yt-dlp 2026.10.26, ffmpeg 8.0.1 in the container.

## 1. Real link through the bot: passed

The owner sent `https://www.youtube.com/watch?v=jNQXAC9IVRw` in Telegram. The job (title "Me at the zoo", 19 s) downloaded `source.m4a` (309 KB) through the egress proxy, Whisper produced the transcript and the summary message was sent (`summaryMessageId` 110 in `job.json`). The bot log has no proxy block and no job error.

## 2. No ffmpeg-only protocol is chosen: passed

Inside the container: a local page `file:///tmp/rtmpcheck/p<port>.html` whose only media is `<source src="rtmp://127.0.0.1:<port>/app/stream">` (yt-dlp `--enable-file-urls` lists one format, protocol `rtmp`), and an RTMP listener `ffmpeg -v debug -listen 1 -i rtmp://127.0.0.1:<port>/app/stream` on that port. The container has no `nc`, so ffmpeg's listen mode was used.

| Run | yt-dlp arguments | yt-dlp result | Listener |
|---|---|---|---|
| A, control | `--downloader ffmpeg -f best` | started an RTMP download (timed out) | connection received: RTMP handshake done, `app = app, fname = stream` |
| B | the bot's download arguments: `--downloader native --hls-prefer-native --match-filter '!is_live' -f <YtDlpClient.FORMAT>` | exit 1, "Requested format is not available" | no connection |
| C | as in `docs/host-setup.md`: `--simulate -f <YtDlpClient.FORMAT>` | exit 1, "Requested format is not available" | no connection |

Also seen: with `--downloader native -f best` (no protocol filter) yt-dlp picks the RTMP format and fails only because `rtmpdump` is not installed. The `-f` protocol allow-list is what keeps it from being chosen. The test files were removed from the container afterwards.
