package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.video2podcast.config.AppProperties;
import com.video2podcast.job.JobFailure;
import com.video2podcast.job.JobFailure.Kind;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class YtDlpClientTest {

  private static final String URL = "https://example.com/v";

  private static final AppProperties.Jobs JOBS =
      new AppProperties.Jobs(
          Path.of("w"),
          Duration.ofHours(3),
          Duration.ofHours(1),
          Duration.ofMinutes(1),
          Duration.ofMinutes(30),
          Duration.ofMinutes(20),
          Duration.ofMinutes(1));

  @TempDir Path dir;

  private static final InetAddress PUBLIC = address(93, 184, 216, 34);
  private static final InetAddress LOOPBACK = address(127, 0, 0, 1);

  private EgressProxy proxy;
  private UrlValidator validator;

  private static InetAddress address(int a, int b, int c, int d) {
    try {
      return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }

  private static InetAddress[] resolve(String host) throws UnknownHostException {
    if (host.startsWith("internal")) {
      return new InetAddress[] {LOOPBACK};
    }
    if (host.equals("dead.test")) {
      throw new UnknownHostException(host);
    }
    return new InetAddress[] {PUBLIC};
  }

  @BeforeEach
  void startProxy() throws IOException {
    proxy =
        new EgressProxy(
            YtDlpClientTest::resolve,
            (checked, port, timeout) -> {
              throw new IOException("no network in a unit test");
            });
    proxy.start();
    validator = new UrlValidator(YtDlpClientTest::resolve);
  }

  @AfterEach
  void stopProxy() {
    proxy.close();
  }

  private YtDlpClient clientWith(ProcessRunner runner, AppProperties.Jobs jobs) {
    return new YtDlpClient(runner, validator, proxy, jobs);
  }

  /** What yt-dlp would do: one CONNECT through the proxy of this run; returns the status line. */
  private static String connectThroughProxy(List<String> args, String target) {
    URI proxyUri = URI.create(args.get(args.indexOf("--proxy") + 1));
    String credentials = proxyUri.getUserInfo();
    String basic = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    try (Socket socket = new Socket(proxyUri.getHost(), proxyUri.getPort())) {
      socket.setSoTimeout(5000);
      socket
          .getOutputStream()
          .write(
              ("CONNECT "
                      + target
                      + " HTTP/1.1\r\nHost: "
                      + target
                      + "\r\nProxy-Authorization: Basic "
                      + basic
                      + "\r\n\r\n")
                  .getBytes(StandardCharsets.ISO_8859_1));
      return new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
          .readLine();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static ProcessResult ok(String stdout) {
    return new ProcessResult(0, stdout, "");
  }

  private YtDlpClient client(FakeProcessRunner runner) {
    return clientWith(runner, JOBS);
  }

  private static void assertKind(Runnable action, Kind kind) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(JobFailure.class, f -> assertThat(f.kind()).isEqualTo(kind));
  }

  private static void touch(Path file) {
    try {
      Files.writeString(file, "x");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void metadataCommandAndResult() {
    FakeProcessRunner runner = FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":61}"));

    VideoMetadata meta = client(runner).fetchMetadata(URL);

    assertThat(meta).isEqualTo(new VideoMetadata("T", Duration.ofSeconds(61)));
    List<String> args = runner.calls.get(0);
    assertThat(args.subList(0, 8))
        .containsExactly(
            "yt-dlp",
            "--no-playlist",
            "--playlist-items",
            "1",
            "--no-warnings",
            "--skip-download",
            "--print",
            "%(.{title,duration,is_live,_type,playlist_index})j");
    assertThat(args.subList(8, 12))
        .containsExactly("--downloader", "native", "--hls-prefer-native", "--proxy");
    assertThat(args.get(12)).matches("http://egress:[0-9a-f]{32}@127\\.0\\.0\\.1:" + proxy.port());
    assertThat(args.subList(13, args.size())).containsExactly("--", URL);
    assertThat(runner.timeouts.get(0)).isEqualTo(Duration.ofMinutes(1));
  }

  /**
   * Real yt-dlp 2026.10.26 output for a playlist-only link, see tasks/TD7/comms/dev-evidence.md.
   */
  @Test
  void anEntryOfAPlaylistOnlyLinkIsUnsupported() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            ok("{\"title\": \"T\", \"duration\": 234, \"is_live\": false, \"playlist_index\": 1}"));

    assertKind(() -> client(runner).fetchMetadata(URL), Kind.UNSUPPORTED);
  }

  @Test
  void aNullPlaylistIndexCountsAsACollectionEntryToo() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            ok("{\"title\": \"T\", \"duration\": 5, \"playlist_index\": null}"));

    assertKind(() -> client(runner).fetchMetadata(URL), Kind.UNSUPPORTED);
  }

  /** A real 156 s video answers a full {@code --dump-single-json} with 11.7 MB. */
  @Test
  void metadataOfAVideoWhoseFullJsonIsOverTheOutputLimitIsStillRead() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) ->
            args.contains("--dump-single-json")
                ? ok("x".repeat(DefaultProcessRunner.MAX_OUTPUT_BYTES + 1))
                : ok("{\"title\": \"T\", \"duration\": 156, \"is_live\": false}"));

    VideoMetadata meta = client(runner).fetchMetadata(URL);

    assertThat(meta).isEqualTo(new VideoMetadata("T", Duration.ofSeconds(156)));
  }

  private static final AppProperties.Jobs TWO_HOURS =
      new AppProperties.Jobs(
          Path.of("w"),
          Duration.ofHours(2),
          Duration.ofHours(1),
          Duration.ofSeconds(7),
          Duration.ofSeconds(11),
          Duration.ofSeconds(13),
          Duration.ofMinutes(1));

  @Test
  void configuredLimitAndTimeoutsAreUsed() {
    FakeProcessRunner at = FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":7200}"));
    YtDlpClient client = clientWith(at, TWO_HOURS);
    assertThat(client.fetchMetadata(URL).duration()).isEqualTo(Duration.ofHours(2));
    assertThat(at.timeouts).containsExactly(Duration.ofSeconds(7));

    FakeProcessRunner over = FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":7201}"));
    assertThatThrownBy(() -> clientWith(over, TWO_HOURS).fetchMetadata(URL))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LONG);
              assertThat(f).hasMessage("The video is longer than 2 hours.");
            });

    FakeProcessRunner download =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          return ok("");
        });
    clientWith(download, TWO_HOURS).downloadAudio(URL, dir);
    assertThat(download.timeouts).containsExactly(Duration.ofSeconds(11));
  }

  @Test
  void hostileUrlAndSpacedDirectoryStayOneArgumentEach() throws IOException {
    String url = "https://example.com/a?x=1&y=2;z=$(id)&w=%7Cq";
    Path spaced = Files.createDirectory(dir.resolve("my job dir"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(spaced.resolve("source.m4a"));
          return ok("{\"title\":\"T\",\"duration\":5}");
        });
    YtDlpClient client = client(runner);

    client.fetchMetadata(url);
    client.downloadAudio(url, spaced);

    for (List<String> args : runner.calls) {
      assertThat(args.get(args.size() - 1)).isEqualTo(url);
      assertThat(args.get(args.size() - 2)).isEqualTo("--");
      assertThat(args.stream().filter(a -> a.contains("$(id)"))).hasSize(1);
    }
    List<String> download = runner.calls.get(1);
    assertThat(download.get(download.indexOf("-o") + 1))
        .isEqualTo(spaced + "/source.%(ext)s")
        .contains("my job dir");
  }

  @Test
  void invalidUrlStartsNoProcess() {
    FakeProcessRunner runner = FakeProcessRunner.returning(ok("{}"));
    assertKind(() -> client(runner).fetchMetadata("http://internal.test/x"), Kind.UNSUPPORTED);
    assertKind(() -> client(runner).downloadAudio("http://internal.test/x", dir), Kind.UNSUPPORTED);
    assertKind(() -> client(runner).fetchMetadata("http://localhost/x"), Kind.UNSUPPORTED);
    assertKind(() -> client(runner).downloadAudio("http://localhost/x", dir), Kind.UNSUPPORTED);
    assertThat(runner.calls).isEmpty();
  }

  @Test
  void durationRoundsUpAndLimitIsInclusive() {
    assertThat(
            client(FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":10800}")))
                .fetchMetadata(URL)
                .duration())
        .isEqualTo(Duration.ofHours(3));
    assertThat(
            client(FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":59.2}")))
                .fetchMetadata(URL)
                .duration())
        .isEqualTo(Duration.ofSeconds(60));
    FakeProcessRunner tooLong =
        FakeProcessRunner.returning(ok("{\"title\":\"T\",\"duration\":10800.1}"));
    assertThatThrownBy(() -> client(tooLong).fetchMetadata(URL))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LONG);
              assertThat(f).hasMessage("The video is longer than 3 hours.");
            });
  }

  @Test
  void badMetadata() {
    String[] unsupported = {
      "{\"_type\":\"playlist\",\"title\":\"T\",\"duration\":5}",
      "{\"_type\":\"multi_video\",\"title\":\"T\",\"duration\":5}",
      "{\"title\":\"T\"}",
      "{\"title\":\"T\",\"duration\":null}",
      "{\"title\":\"T\",\"duration\":\"5\"}",
      "{\"title\":\"T\",\"duration\":0}",
      "{\"title\":\"T\",\"duration\":-3}",
      "{\"title\":\"T\",\"duration\":5,\"is_live\":true}",
    };
    for (String json : unsupported) {
      assertKind(
          () -> client(FakeProcessRunner.returning(ok(json))).fetchMetadata(URL), Kind.UNSUPPORTED);
    }
    String[] failed = {
      "",
      "not json",
      "[1]",
      "{\"duration\":5}",
      "{\"title\":\" \",\"duration\":5}",
      "{\"title\":3,\"duration\":5}",
      "{\"title\":\"T\",\"duration\":5} trailing",
    };
    for (String json : failed) {
      assertKind(
          () -> client(FakeProcessRunner.returning(ok(json))).fetchMetadata(URL), Kind.FAILED);
    }
  }

  @Test
  void liveStreamHasItsOwnMessage() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(ok("{\"title\":\"T\",\"is_live\":true,\"duration\":5}"));
    assertThatThrownBy(() -> client(runner).fetchMetadata(URL))
        .hasMessage("Live streams are not supported.");
  }

  @Test
  void liveFalseIsFine() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(ok("{\"title\":\"T\",\"is_live\":false,\"duration\":5}"));
    assertThat(client(runner).fetchMetadata(URL).duration()).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void nonZeroExitIsClassifiedAndHidesStderr() {
    String secret = "ERROR: Private video at /secret/path";
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(1, "", secret));
    assertThatThrownBy(() -> client(runner).fetchMetadata(URL))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.PRIVATE);
              assertThat(f.getMessage()).doesNotContain("secret").doesNotContain(URL);
            });
    FakeProcessRunner unsupported =
        FakeProcessRunner.returning(new ProcessResult(1, "", "Unsupported URL: x"));
    assertKind(() -> client(unsupported).fetchMetadata(URL), Kind.UNSUPPORTED);
    FakeProcessRunner other = FakeProcessRunner.returning(new ProcessResult(2, "", null));
    assertKind(() -> client(other).fetchMetadata(URL), Kind.FAILED);
  }

  @Test
  void timeoutFromRunnerPropagates() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          throw JobFailure.of(Kind.TIMEOUT);
        });
    assertKind(() -> client(runner).fetchMetadata(URL), Kind.TIMEOUT);
  }

  @Test
  void downloadTimeoutPropagatesUnchanged() {
    touch(dir.resolve("source.m4a"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          throw JobFailure.of(Kind.TIMEOUT);
        });

    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.TIMEOUT);

    assertThat(dir.resolve("source.m4a")).doesNotExist();
  }

  @Test
  void warningsOnStderrDoNotFailAnExitZeroRun() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            new ProcessResult(
                0,
                "{\"title\":\"T\",\"duration\":61}",
                "WARNING: private playlist skipped, sign in for more"));

    assertThat(client(runner).fetchMetadata(URL))
        .isEqualTo(new VideoMetadata("T", Duration.ofSeconds(61)));
  }

  @Test
  void downloadWithPrivateWordInStderrStillSucceedsOnExitZero() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          return new ProcessResult(0, "", "members-only extras are private");
        });

    assertThat(client(runner).downloadAudio(URL, dir)).isEqualTo(dir.resolve("source.m4a"));
  }

  @Test
  void downloadCommandAndResult() {
    Path source = dir.resolve("source.m4a");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(source);
          return ok("");
        });

    Path result = client(runner).downloadAudio(URL, dir);

    assertThat(result).isEqualTo(source);
    List<String> args = runner.calls.get(0);
    String protocols = "[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']";
    assertThat(args.subList(0, 13))
        .containsExactly(
            "yt-dlp",
            "--no-playlist",
            "--playlist-items",
            "1",
            "--no-warnings",
            "-f",
            "bestaudio[ext=m4a]" + protocols + "/bestaudio" + protocols + "/best" + protocols,
            "--match-filter",
            "!is_live",
            "-o",
            dir + "/source.%(ext)s",
            "--downloader",
            "native");
    assertThat(args.subList(13, 15)).containsExactly("--hls-prefer-native", "--proxy");
    assertThat(args.get(15)).startsWith("http://egress:").endsWith(":" + proxy.port());
    assertThat(args.subList(16, args.size())).containsExactly("--", URL);
    assertThat(runner.timeouts.get(0)).isEqualTo(Duration.ofMinutes(30));
  }

  @Test
  void percentInJobDirIsEscaped() throws IOException {
    Path odd = Files.createDirectory(dir.resolve("a%b%(x)s"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(odd.resolve("source.webm"));
          return ok("");
        });

    Path result = client(runner).downloadAudio(URL, odd);

    assertThat(result).isEqualTo(odd.resolve("source.webm"));
    List<String> args = runner.calls.get(0);
    assertThat(args.get(args.indexOf("-o") + 1)).isEqualTo(dir + "/a%%b%%(x)s/source.%(ext)s");
  }

  @Test
  void staleSourceFilesAreRemovedBeforeRunning() {
    touch(dir.resolve("source.m4a"));
    touch(dir.resolve("source.webm.part"));
    touch(dir.resolve("source.m4a.ytdl"));
    touch(dir.resolve("audio.wav"));
    FakeProcessRunner runner = FakeProcessRunner.returning(ok(""));

    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.FAILED);

    assertThat(dir.resolve("source.m4a")).doesNotExist();
    assertThat(dir.resolve("source.webm.part")).doesNotExist();
    assertThat(dir.resolve("source.m4a.ytdl")).doesNotExist();
    assertThat(dir.resolve("audio.wav")).exists();
  }

  @Test
  void partialFilesDoNotCountAsSuccess() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.webm.part"));
          touch(dir.resolve("source.webm.ytdl"));
          return ok("");
        });
    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.FAILED);
  }

  @Test
  void moreThanOneSourceIsFailed() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          touch(dir.resolve("source.webm"));
          return ok("");
        });
    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.FAILED);
  }

  @Test
  void downloadNonZeroExitIsClassified() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(1, "", "sign in"));
    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.PRIVATE);
  }

  @Test
  void missingJobDirIsFailed() {
    FakeProcessRunner runner = FakeProcessRunner.returning(ok(""));
    assertKind(() -> client(runner).downloadAudio(URL, dir.resolve("nope")), Kind.FAILED);
    assertThat(runner.calls).isEmpty();
  }

  @Test
  void bothCallsPinTheDownloaderAndUseOneFreshLeaseEach() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          return ok("{\"title\":\"T\",\"duration\":5}");
        });
    YtDlpClient client = client(runner);

    client.fetchMetadata(URL);
    client.downloadAudio(URL, dir);

    for (List<String> args : runner.calls) {
      int at = args.indexOf("--downloader");
      assertThat(args.subList(at, at + 3))
          .containsExactly("--downloader", "native", "--hls-prefer-native");
      assertThat(args.indexOf("--proxy")).isEqualTo(args.size() - 4);
    }
    assertThat(runner.calls.get(0).get(runner.calls.get(0).indexOf("--proxy") + 1))
        .isNotEqualTo(runner.calls.get(1).get(runner.calls.get(1).indexOf("--proxy") + 1));
  }

  @Test
  void theLeaseIsClosedAfterTheRun() {
    List<String> seen = new java.util.ArrayList<>();
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          seen.add(args.get(args.indexOf("--proxy") + 1));
          return ok("{\"title\":\"T\",\"duration\":5}");
        });

    client(runner).fetchMetadata(URL);

    assertThat(connectThroughProxy(List.of("--proxy", seen.get(0)), "public.test:443"))
        .contains("407");
  }

  @Test
  void aBlockedConnectionEndsMetadataAsUnsupportedWhateverTheExitCode() {
    for (int exit : new int[] {0, 1}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            assertThat(connectThroughProxy(args, "internal.test:443")).contains("403");
            return new ProcessResult(exit, "{\"title\":\"T\",\"duration\":5}", "ERROR: boom");
          });
      assertKind(() -> client(runner).fetchMetadata(URL), Kind.UNSUPPORTED);
    }
  }

  @Test
  void aBlockedConnectionBeatsARunnerFailure() {
    for (Kind kind : new Kind[] {Kind.TIMEOUT, Kind.FAILED}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            connectThroughProxy(args, "internal.test:443");
            throw JobFailure.of(kind);
          });
      assertKind(() -> client(runner).fetchMetadata(URL), Kind.UNSUPPORTED);
    }
  }

  @Test
  void aRunnerFailureWithoutABlockKeepsItsKind() {
    for (Kind kind : new Kind[] {Kind.TIMEOUT, Kind.FAILED}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            assertThat(connectThroughProxy(args, "dead.test:443")).contains("502");
            throw JobFailure.of(kind);
          });
      assertKind(() -> client(runner).fetchMetadata(URL), kind);
    }
  }

  @Test
  void aBlockedDownloadRemovesEverySourceFileAndKeepsOthers() {
    touch(dir.resolve("audio.wav"));
    for (int exit : new int[] {0, 1}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            touch(dir.resolve("source.m4a"));
            touch(dir.resolve("source.webm.part"));
            touch(dir.resolve("source.m4a.ytdl"));
            connectThroughProxy(args, "internal.test:443");
            return new ProcessResult(exit, "", "");
          });

      assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.UNSUPPORTED);

      assertThat(dir.resolve("source.m4a")).doesNotExist();
      assertThat(dir.resolve("source.webm.part")).doesNotExist();
      assertThat(dir.resolve("source.m4a.ytdl")).doesNotExist();
      assertThat(dir.resolve("audio.wav")).exists();
    }
  }

  @Test
  void aBlockedDownloadThatThenTimesOutLeavesNoFile() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a.part"));
          connectThroughProxy(args, "internal.test:443");
          throw JobFailure.of(Kind.TIMEOUT);
        });

    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.UNSUPPORTED);

    assertThat(dir.resolve("source.m4a.part")).doesNotExist();
  }

  @Test
  void aBlockIsUnsupportedEvenWhenTheFilesCannotBeRemoved() {
    Path jobDir = dir.resolve("job");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          connectThroughProxy(args, "internal.test:443");
          try {
            Files.delete(jobDir);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          return ok("");
        });
    try {
      Files.createDirectory(jobDir);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }

    assertKind(() -> client(runner).downloadAudio(URL, jobDir), Kind.UNSUPPORTED);
  }

  @Test
  void aStoppedProxyFailsTheCallAndStartsNothing() {
    proxy.close();
    FakeProcessRunner runner = FakeProcessRunner.returning(ok("{}"));

    assertKind(() -> client(runner).fetchMetadata(URL), Kind.FAILED);
    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.FAILED);

    assertThat(runner.calls).isEmpty();
  }

  @Test
  void aNameThatDoesNotResolveIsLeftToYtDlp() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(2, "", ""));

    assertKind(() -> client(runner).fetchMetadata("https://dead.test/x"), Kind.FAILED);

    assertThat(runner.calls).hasSize(1);
  }

  @Test
  void aBlockedDownloadLeavesNoFileEvenWhenTheRunnerSucceedsAfterWriting() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          connectThroughProxy(args, "internal.test:443");
          return ok("");
        });
    assertKind(() -> client(runner).downloadAudio(URL, dir), Kind.UNSUPPORTED);
    try (var files = Files.list(dir)) {
      assertThat(files).isEmpty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void logTextIsTruncatedAndOneLine() {
    String text = YtDlpClient.forLog("a\r\nb" + "c".repeat(5000));
    assertThat(text).hasSize(2000).doesNotContain("\n").doesNotContain("\r");
  }
}
