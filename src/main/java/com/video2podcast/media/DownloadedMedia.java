package com.video2podcast.media;

import java.nio.file.Path;

/** The result of the one yt-dlp run: what it printed about the video and the file it wrote. */
public record DownloadedMedia(VideoMetadata metadata, Path source) {}
