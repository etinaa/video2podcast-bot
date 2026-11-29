package com.video2podcast.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
    Telegram telegram,
    Access access,
    Ollama ollama,
    Whisper whisper,
    Jobs jobs,
    Health health,
    Deferred deferred) {

  /** {@code apiUrl} overrides the Telegram Bot API base URL (blank means the real API). */
  public record Telegram(String botToken, long adminUserId, boolean enabled, String apiUrl) {}

  public record Access(Path file, Duration requestCooldown, int maxPendingRequests) {
    public Access {
      if (maxPendingRequests < 1) {
        throw new IllegalArgumentException("MAX_PENDING_REQUESTS must be at least 1");
      }
    }
  }

  /**
   * {@code numCtx} is sent as {@code options.num_ctx} on every request; {@code timeout} is how long
   * one request may wait for its answer.
   */
  public record Ollama(String baseUrl, String model, int numCtx, Duration timeout) {}

  /** {@code timeout} is how long one chunk may wait for its answer. */
  public record Whisper(String baseUrl, Duration timeout) {}

  /** {@code timeout} is how long one service check may take, at startup and before each job. */
  public record Health(Duration timeout) {}

  /**
   * {@code maxDownloadSize} is the largest source yt-dlp may write (binary units); {@code
   * downloadTimeout} bounds the one yt-dlp run, extraction and download together; {@code
   * botCheckRetryPauses} are the waits before each quick retry of a download that YouTube refused
   * as a bot check (empty: no quick retries).
   */
  public record Jobs(
      Path workDir,
      Duration maxVideoDuration,
      DataSize maxDownloadSize,
      Duration retention,
      Duration downloadTimeout,
      Duration ffmpegTimeout,
      Duration sweepInterval,
      List<Duration> botCheckRetryPauses) {

    public Jobs {
      botCheckRetryPauses =
          botCheckRetryPauses == null ? List.of() : List.copyOf(botCheckRetryPauses);
      if (botCheckRetryPauses.stream().anyMatch(Duration::isNegative)) {
        throw new IllegalArgumentException(
            "BOT_CHECK_RETRY_PAUSES must not contain a negative duration");
      }
      if (maxDownloadSize == null || maxDownloadSize.toBytes() <= 0) {
        throw new IllegalArgumentException("MAX_DOWNLOAD_SIZE must be a positive size");
      }
    }
  }

  /**
   * {@code retryInterval} is the wait between two passes over the parked links (and before the
   * first one after a start); {@code maxAttempts} is how many retries an entry gets.
   */
  public record Deferred(Duration retryInterval, int maxAttempts) {

    public Deferred {
      if (retryInterval == null || retryInterval.isZero() || retryInterval.isNegative()) {
        throw new IllegalArgumentException("DEFERRED_RETRY_INTERVAL must be a positive duration");
      }
      if (maxAttempts < 1) {
        throw new IllegalArgumentException("DEFERRED_MAX_ATTEMPTS must be at least 1");
      }
    }
  }
}
