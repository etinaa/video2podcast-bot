package com.video2podcast.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.video2podcast.config.AppProperties;
import com.video2podcast.job.JobFailure;
import com.video2podcast.storage.Json;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Asks yt-dlp for a video's metadata and downloads its audio. */
public class YtDlpClient {

  private static final Logger LOG = LoggerFactory.getLogger(YtDlpClient.class);

  /**
   * Only the fields {@link #parse} reads; a full dump of a long video is over 10 MB. {@code
   * --print} shows the selected entry, not the playlist around it, so a collection is recognised by
   * {@code playlist_index}, which yt-dlp sets on an entry of a playlist-only link and not on a
   * single video (also not on {@code watch?v=..&list=..} with {@code --no-playlist}).
   */
  private static final String PRINT_FIELDS = "%(.{title,duration,is_live,_type,playlist_index})j";

  private static final Set<String> COLLECTIONS = Set.of("playlist", "multi_video");

  /**
   * Formats are chosen before any downloader, so a format whose protocol needs ffmpeg's own network
   * code (rtmp, rtsp, ftp, ...), which ignores the egress proxy, is never selected.
   */
  private static final String PROTOCOLS =
      "[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']";

  static final String FORMAT =
      "bestaudio[ext=m4a]" + PROTOCOLS + "/bestaudio" + PROTOCOLS + "/best" + PROTOCOLS;

  private final ProcessRunner runner;
  private final UrlValidator validator;
  private final EgressProxy proxy;
  private final AppProperties.Jobs jobs;

  public YtDlpClient(
      ProcessRunner runner, UrlValidator validator, EgressProxy proxy, AppProperties.Jobs jobs) {
    this.runner = runner;
    this.validator = validator;
    this.proxy = proxy;
    this.jobs = jobs;
  }

  /**
   * @throws JobFailure UNSUPPORTED (bad URL, live or no duration), TOO_LONG, PRIVATE, FAILED,
   *     TIMEOUT
   */
  public VideoMetadata fetchMetadata(String url) {
    validator.validateResolved(url);
    ProcessResult result =
        runProxied(
            List.of(
                "yt-dlp",
                "--no-playlist",
                "--playlist-items",
                "1",
                "--no-warnings",
                "--skip-download",
                "--print",
                PRINT_FIELDS),
            url,
            jobs.metadataTimeout(),
            null);
    requireSuccess(result, url);
    return parse(result.stdout());
  }

  /**
   * Downloads into {@code jobDir} as {@code source.<ext>} and returns that file.
   *
   * @throws JobFailure as for {@link #fetchMetadata}
   */
  public Path downloadAudio(String url, Path jobDir) {
    validator.validateResolved(url);
    if (!Files.isDirectory(jobDir)) {
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    for (Path stale : sourceFiles(jobDir, true)) {
      try {
        Files.deleteIfExists(stale);
      } catch (IOException e) {
        throw JobFailure.of(JobFailure.Kind.FAILED, e);
      }
    }
    // yt-dlp reads % in -o as a template marker, and the work directory is configurable.
    String template = jobDir.toString().replace("%", "%%") + "/source.%(ext)s";
    ProcessResult result =
        runProxied(
            List.of(
                "yt-dlp",
                "--no-playlist",
                "--playlist-items",
                "1",
                "--no-warnings",
                "-f",
                FORMAT,
                "--match-filter",
                "!is_live",
                "-o",
                template),
            url,
            jobs.downloadTimeout(),
            jobDir);
    requireSuccess(result, url);
    List<Path> sources = sourceFiles(jobDir, false);
    if (sources.size() != 1) {
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    return sources.get(0);
  }

  /**
   * Runs yt-dlp with every connection going through the egress proxy. A block recorded by the proxy
   * wins over the exit code and over a runner failure: the call ends with {@code UNSUPPORTED} and
   * the downloaded files (when {@code jobDir} is given) are removed. Without a running proxy yt-dlp
   * is never started.
   */
  private ProcessResult runProxied(
      List<String> options, String url, Duration timeout, Path jobDir) {
    EgressProxy.Lease lease;
    try {
      lease = proxy.open();
    } catch (IllegalStateException e) {
      throw JobFailure.of(JobFailure.Kind.FAILED, e);
    }
    try (lease) {
      List<String> args = new ArrayList<>(options);
      args.addAll(List.of("--downloader", "native", "--hls-prefer-native"));
      args.addAll(List.of("--proxy", lease.proxyUrl(), "--", url));
      ProcessResult result;
      try {
        result = runner.run(args, timeout);
      } catch (JobFailure failure) {
        if (lease.blocked()) {
          throw blocked(jobDir, failure);
        }
        throw failure;
      }
      if (lease.blocked()) {
        throw blocked(jobDir, null);
      }
      return result;
    }
  }

  private static JobFailure blocked(Path jobDir, JobFailure cause) {
    if (jobDir != null) {
      try {
        for (Path file : sourceFiles(jobDir, true)) {
          Files.deleteIfExists(file);
        }
      } catch (IOException | JobFailure e) {
        LOG.warn("Could not remove the files of a blocked download", e);
      }
    }
    return cause == null
        ? JobFailure.of(JobFailure.Kind.UNSUPPORTED)
        : JobFailure.of(JobFailure.Kind.UNSUPPORTED, cause);
  }

  private void requireSuccess(ProcessResult result, String url) {
    if (result.exitCode() != 0) {
      String stderr = result.stderr() == null ? "" : result.stderr();
      if (LOG.isWarnEnabled()) {
        LOG.warn("yt-dlp exited with {}: {}", result.exitCode(), LogMask.forLog(stderr, url));
      }
      throw JobFailure.of(StderrClassifier.classify(stderr));
    }
  }

  // The Jackson exception quotes stdout, which can be a link, so it is not kept as the cause.
  @SuppressWarnings("PMD.PreserveStackTrace")
  private VideoMetadata parse(String stdout) {
    JsonNode root;
    try {
      root = Json.MAPPER.readTree(stdout);
    } catch (IOException | RuntimeException e) {
      if (LOG.isWarnEnabled()) {
        LOG.warn(
            "yt-dlp printed metadata that is not valid JSON ({})", e.getClass().getSimpleName());
      }
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    if (root == null || !root.isObject()) {
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    if (COLLECTIONS.contains(root.path("_type").asText(""))
        || !root.path("playlist_index").isMissingNode()) {
      throw JobFailure.of(JobFailure.Kind.UNSUPPORTED);
    }
    JsonNode title = root.path("title");
    if (!title.isTextual() || title.asText().isBlank()) {
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    JsonNode live = root.path("is_live");
    if (live.isBoolean() && live.booleanValue()) {
      throw JobFailure.unsupportedLiveStream();
    }
    JsonNode seconds = root.path("duration");
    if (!seconds.isNumber() || seconds.decimalValue().signum() <= 0) {
      throw JobFailure.of(JobFailure.Kind.UNSUPPORTED);
    }
    // Round up, so 10800.1 s never slips under a 3 h limit.
    long whole =
        seconds
            .decimalValue()
            .setScale(0, RoundingMode.CEILING)
            .min(BigDecimal.valueOf(Long.MAX_VALUE / 2))
            .longValueExact();
    Duration duration = Duration.ofSeconds(whole);
    if (duration.compareTo(jobs.maxVideoDuration()) > 0) {
      throw JobFailure.tooLong(jobs.maxVideoDuration());
    }
    return new VideoMetadata(title.asText(), duration);
  }

  /** {@code source.*} files in {@code jobDir}; partial downloads only when {@code withPartial}. */
  private static List<Path> sourceFiles(Path jobDir, boolean withPartial) {
    List<Path> found = new ArrayList<>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(jobDir, "source.*")) {
      for (Path path : stream) {
        String name = Objects.toString(path.getFileName(), "");
        boolean partial = name.endsWith(".part") || name.endsWith(".ytdl");
        if (Files.isRegularFile(path) && (withPartial || !partial)) {
          found.add(path);
        }
      }
    } catch (IOException e) {
      throw JobFailure.of(JobFailure.Kind.FAILED, e);
    }
    return found;
  }
}
