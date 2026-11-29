package com.video2podcast.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.video2podcast.config.AppProperties;
import com.video2podcast.job.JobFailure;
import com.video2podcast.storage.Json;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Downloads a video's audio and reads its metadata in one yt-dlp run. */
public class YtDlpClient {

  private static final Logger LOG = LoggerFactory.getLogger(YtDlpClient.class);

  /**
   * Only the fields {@link #parse} reads; a full dump of a long video is over 10 MB. {@code
   * --print} shows the selected entry, not the playlist around it, so a collection is recognised by
   * {@code playlist_index}, which yt-dlp sets on an entry of a playlist-only link and not on a
   * single video (also not on {@code watch?v=..&list=..} with {@code --no-playlist}).
   */
  private static final String PRINT_FIELDS = "%(.{title,duration,is_live,_type,playlist_index})j";

  /** Starts the one stdout line with the metadata; yt-dlp's other lines are ignored. */
  private static final String META_TAG = "v2p-meta ";

  /**
   * Printed once for a collection and never for a single video. The filter skips a playlist entry
   * before the metadata line, so this line is the evidence that the link is a collection.
   */
  private static final String PLAYLIST_TAG = "v2p-playlist ";

  /** What yt-dlp prints on stdout, without quiet mode, when a known size is above the limit. */
  private static final Pattern SIZE_REFUSAL =
      Pattern.compile(
          "\\[download] File is larger than max-filesize \\((\\d+) bytes > \\d+ bytes\\)\\. Aborting\\.");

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
   * One yt-dlp run: it prints the metadata, skips a video that fails the duration filter, refuses a
   * known size above the limit and otherwise downloads into {@code jobDir} as {@code source.<ext>}
   * while a watchdog bounds the bytes on disk. The files of a failed run are removed.
   *
   * @throws JobFailure UNSUPPORTED (bad URL, collection, live, no duration, blocked), TOO_LONG,
   *     TOO_LARGE, PRIVATE, FAILED, TIMEOUT
   */
  public DownloadedMedia download(String url, Path jobDir) {
    validator.validateResolved(url);
    if (!Files.isDirectory(jobDir)) {
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    removeSources(jobDir);
    try {
      return runOnce(url, jobDir);
    } catch (JobFailure failure) {
      removeSources(jobDir);
      throw failure;
    }
  }

  private DownloadedMedia runOnce(String url, Path jobDir) {
    long limit = jobs.maxDownloadSize().toBytes();
    // yt-dlp reads % in -o as a template marker, and the work directory is configurable.
    String template = jobDir.toString().replace("%", "%%") + "/source.%(ext)s";
    List<String> options =
        List.of(
            "yt-dlp",
            "--no-playlist",
            "--playlist-items",
            "1",
            "--no-warnings",
            "--no-simulate",
            "--no-quiet",
            "--no-progress",
            "--print",
            "pre_process:" + META_TAG + PRINT_FIELDS,
            "--print",
            "playlist:" + PLAYLIST_TAG + "%(.{_type})j",
            "-f",
            FORMAT,
            "--match-filters",
            "!is_live & duration>0 & duration<="
                + jobs.maxVideoDuration().toSeconds()
                + " & !playlist_index",
            "--max-filesize",
            Long.toString(limit),
            "-o",
            template);
    ProcessResult result = runProxied(options, url, jobDir, () -> watch(jobDir, limit));
    if (lines(result.stdout()).stream().anyMatch(line -> line.startsWith(PLAYLIST_TAG))) {
      throw JobFailure.of(JobFailure.Kind.UNSUPPORTED);
    }
    VideoMetadata metadata = metadataOf(result, url);
    if (result.exitCode() != 0) {
      requireSuccess(result, url);
    }
    List<Path> completed = sourceFiles(jobDir, false);
    Path source = completed.size() == 1 ? completed.get(0) : null;
    if (source != null && sizeOf(source) == 0) {
      source = null;
    }
    if (source == null) {
      if (completed.isEmpty() && refusedAsTooLarge(result.stdout(), limit)) {
        throw JobFailure.tooLarge(jobs.maxDownloadSize());
      }
      throw JobFailure.of(JobFailure.Kind.FAILED);
    }
    if (sizeOf(source) > limit) {
      throw JobFailure.tooLarge(jobs.maxDownloadSize());
    }
    return new DownloadedMedia(metadata, source);
  }

  /** The failure to stop the run with once the files of the download are over the limit. */
  private JobFailure watch(Path jobDir, long limit) {
    long total = 0;
    for (Path file : sourceFiles(jobDir, true)) {
      total += sizeOf(file);
    }
    return total > limit ? JobFailure.tooLarge(jobs.maxDownloadSize()) : null;
  }

  private static long sizeOf(Path file) {
    try {
      return Files.size(file);
    } catch (IOException e) {
      return 0;
    }
  }

  private static boolean refusedAsTooLarge(String stdout, long limit) {
    for (String line : lines(stdout)) {
      Matcher match = SIZE_REFUSAL.matcher(line);
      if (match.matches()
          && new BigInteger(match.group(1)).compareTo(BigInteger.valueOf(limit)) > 0) {
        return true;
      }
    }
    return false;
  }

  private static List<String> lines(String text) {
    return text == null ? List.of() : text.lines().toList();
  }

  private static void removeSources(Path jobDir) {
    try {
      for (Path file : sourceFiles(jobDir, true)) {
        Files.deleteIfExists(file);
      }
    } catch (IOException | JobFailure e) {
      LOG.warn("Could not remove the files of a download", e);
    }
  }

  /**
   * Runs yt-dlp with every connection going through the egress proxy. A block recorded by the proxy
   * wins over the exit code, a runner failure and the watchdog: the call ends with {@code
   * UNSUPPORTED}. Without a running proxy yt-dlp is never started.
   */
  private ProcessResult runProxied(
      List<String> options, String url, Path jobDir, Supplier<JobFailure> watchdog) {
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
        result = runner.run(args, jobs.downloadTimeout(), watchdog);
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
    removeSources(jobDir);
    return cause == null
        ? JobFailure.of(JobFailure.Kind.UNSUPPORTED)
        : JobFailure.of(JobFailure.Kind.UNSUPPORTED, cause);
  }

  /** The metadata the run printed; without it a failed run is classified from stderr. */
  private VideoMetadata metadataOf(ProcessResult result, String url) {
    for (String line : lines(result.stdout())) {
      if (line.startsWith(META_TAG)) {
        return parse(line.substring(META_TAG.length()));
      }
    }
    if (result.exitCode() != 0) {
      requireSuccess(result, url);
    }
    throw JobFailure.of(JobFailure.Kind.FAILED);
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
