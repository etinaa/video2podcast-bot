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
import org.springframework.util.unit.DataSize;

class YtDlpClientTest {

  private static final String URL = "https://example.com/v";

  private static final AppProperties.Jobs JOBS =
      new AppProperties.Jobs(
          Path.of("w"),
          Duration.ofHours(3),
          DataSize.ofGigabytes(2),
          Duration.ofHours(1),
          Duration.ofMinutes(30),
          Duration.ofMinutes(20),
          Duration.ofMinutes(1),
          List.of());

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

  private static String meta(String json) {
    return "yt-dlp info line\nv2p-meta " + json + "\nanother info line\n";
  }

  private static final String GOOD = meta("{\"title\":\"T\",\"duration\":61}");

  /** A run that prints {@code stdout} and leaves a finished {@code source.m4a} in dir. */
  private FakeProcessRunner writing(String stdout) {
    return new FakeProcessRunner((args, timeout) -> {
      touch(dir.resolve("source.m4a"));
      return ok(stdout);
    });
  }

  private DownloadedMedia download(FakeProcessRunner runner) {
    return client(runner).download(URL, dir);
  }

  private static String sizeLine(long actual, long limit) {
    return "[download] File is larger than max-filesize ("
        + actual
        + " bytes > "
        + limit
        + " bytes). Aborting.\n";
  }

  private void assertNoSourceFiles() {
    try (var files = Files.list(dir)) {
      assertThat(files.map(f -> f.getFileName().toString()).filter(n -> n.startsWith("source.")))
          .isEmpty();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void oneRunWithTheWholeCommandAndTheResult() {
    FakeProcessRunner runner = writing(GOOD);

    DownloadedMedia media = download(runner);

    assertThat(media.metadata()).isEqualTo(new VideoMetadata("T", Duration.ofSeconds(61)));
    assertThat(media.source()).isEqualTo(dir.resolve("source.m4a"));
    assertThat(runner.calls).hasSize(1);
    List<String> args = runner.calls.get(0);
    String protocols = "[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']";
    assertThat(args.subList(0, 22))
        .containsExactly(
            "yt-dlp",
            "--no-playlist",
            "--playlist-items",
            "1",
            "--no-warnings",
            "--no-simulate",
            "--no-quiet",
            "--no-progress",
            "--print",
            "pre_process:v2p-meta %(.{title,duration,is_live,_type,playlist_index})j",
            "--print",
            "playlist:v2p-playlist %(.{_type})j",
            "-f",
            "bestaudio[ext=m4a]" + protocols + "/bestaudio" + protocols + "/best" + protocols,
            "--match-filters",
            "!is_live & duration>0 & duration<=10800 & !playlist_index",
            "--max-filesize",
            "2147483648",
            "-o",
            dir + "/source.%(ext)s",
            "--downloader",
            "native");
    assertThat(args.subList(22, 24)).containsExactly("--hls-prefer-native", "--proxy");
    assertThat(args.get(24)).matches("http://egress:[0-9a-f]{32}@127\\.0\\.0\\.1:" + proxy.port());
    assertThat(args.subList(25, args.size())).containsExactly("--", URL);
    assertThat(args).doesNotContain("--skip-download");
    assertThat(runner.timeouts).containsExactly(Duration.ofMinutes(30));
  }

  @Test
  void configuredLimitsAreUsed() {
    AppProperties.Jobs jobs =
        new AppProperties.Jobs(
            Path.of("w"),
            Duration.ofHours(2),
            DataSize.ofBytes(1_048_576),
            Duration.ofHours(1),
            Duration.ofSeconds(11),
            Duration.ofSeconds(13),
            Duration.ofMinutes(1),
            List.of());
    FakeProcessRunner at = writing(meta("{\"title\":\"T\",\"duration\":7200}"));

    DownloadedMedia media = clientWith(at, jobs).download(URL, dir);

    assertThat(media.metadata().duration()).isEqualTo(Duration.ofHours(2));
    assertThat(at.timeouts).containsExactly(Duration.ofSeconds(11));
    List<String> args = at.calls.get(0);
    assertThat(args.get(args.indexOf("--max-filesize") + 1)).isEqualTo("1048576");
    assertThat(args.get(args.indexOf("--match-filters") + 1)).contains("duration<=7200 ");

    FakeProcessRunner over = writing(meta("{\"title\":\"T\",\"duration\":7201}"));
    assertThatThrownBy(() -> clientWith(over, jobs).download(URL, dir))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LONG);
              assertThat(f).hasMessage("The video is longer than 2 hours.");
            });
  }

  @Test
  void hostileUrlAndSpacedDirectoryStayOneArgumentEach() throws IOException {
    String url = "https://example.com/a?x=1&y=2;z=$(id)&w=%7Cq";
    Path spaced = Files.createDirectory(dir.resolve("my job dir"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(spaced.resolve("source.m4a"));
          return ok(GOOD);
        });

    client(runner).download(url, spaced);

    List<String> args = runner.calls.get(0);
    assertThat(args.get(args.size() - 1)).isEqualTo(url);
    assertThat(args.get(args.size() - 2)).isEqualTo("--");
    assertThat(args.stream().filter(a -> a.contains("$(id)"))).hasSize(1);
    assertThat(args.get(args.indexOf("-o") + 1))
        .isEqualTo(spaced + "/source.%(ext)s")
        .contains("my job dir");
  }

  @Test
  void invalidUrlStartsNoProcess() {
    FakeProcessRunner runner = FakeProcessRunner.returning(ok("{}"));
    assertKind(() -> client(runner).download("http://internal.test/x", dir), Kind.UNSUPPORTED);
    assertKind(() -> client(runner).download("http://localhost/x", dir), Kind.UNSUPPORTED);
    assertThat(runner.calls).isEmpty();
  }

  @Test
  void durationRoundsUpAndLimitIsInclusive() {
    assertThat(
            download(writing(meta("{\"title\":\"T\",\"duration\":10800}"))).metadata().duration())
        .isEqualTo(Duration.ofHours(3));
    assertThat(download(writing(meta("{\"title\":\"T\",\"duration\":59.2}"))).metadata().duration())
        .isEqualTo(Duration.ofSeconds(60));
    FakeProcessRunner tooLong = writing(meta("{\"title\":\"T\",\"duration\":10800.1}"));
    assertThatThrownBy(() -> download(tooLong))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LONG);
              assertThat(f).hasMessage("The video is longer than 3 hours.");
            });
  }

  @Test
  void aVideoSkippedByTheFilterGivesTheReasonFromItsMetadata() {
    for (int exit : new int[] {0, 1}) {
      FakeProcessRunner runner =
          FakeProcessRunner.returning(
              new ProcessResult(exit, meta("{\"title\":\"T\",\"duration\":11000}"), ""));
      assertThatThrownBy(() -> download(runner))
          .isInstanceOfSatisfying(
              JobFailure.class, f -> assertThat(f.kind()).isEqualTo(Kind.TOO_LONG));
    }
  }

  @Test
  void badMetadata() {
    String[] unsupported = {
      "{\"_type\":\"playlist\",\"title\":\"T\",\"duration\":5}",
      "{\"_type\":\"multi_video\",\"title\":\"T\",\"duration\":5}",
      "{\"title\": \"T\", \"duration\": 234, \"is_live\": false, \"playlist_index\": 1}",
      "{\"title\":\"T\",\"duration\":5,\"playlist_index\":null}",
      "{\"title\":\"T\"}",
      "{\"title\":\"T\",\"duration\":null}",
      "{\"title\":\"T\",\"duration\":\"5\"}",
      "{\"title\":\"T\",\"duration\":0}",
      "{\"title\":\"T\",\"duration\":-3}",
      "{\"title\":\"T\",\"duration\":5,\"is_live\":true}",
    };
    for (String json : unsupported) {
      assertKind(() -> download(writing(meta(json))), Kind.UNSUPPORTED);
      assertNoSourceFiles();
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
      assertKind(() -> download(writing(meta(json))), Kind.FAILED);
      assertNoSourceFiles();
    }
  }

  /** Real yt-dlp 2026.10.26, local XSPF playlist: exit 0, no file, no v2p-meta line. */
  @Test
  void aPlaylistOnlyLinkIsUnsupportedFromItsPlaylistLine() {
    String stdout =
        "[download] First talk does not pass filter (!playlist_index), skipping ..\n"
            + "v2p-playlist {\"_type\": \"playlist\"}\n";
    for (int exit : new int[] {0, 1}) {
      FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(exit, stdout, ""));
      assertThatThrownBy(() -> download(runner))
          .isInstanceOfSatisfying(
              JobFailure.class,
              f -> {
                assertThat(f.kind()).isEqualTo(Kind.UNSUPPORTED);
                assertThat(f).hasMessage("This link is not a supported video.");
              });
    }
  }

  @Test
  void liveStreamHasItsOwnMessage() {
    FakeProcessRunner runner = writing(meta("{\"title\":\"T\",\"is_live\":true,\"duration\":5}"));
    assertThatThrownBy(() -> download(runner)).hasMessage("Live streams are not supported.");
  }

  @Test
  void liveFalseIsFine() {
    FakeProcessRunner runner = writing(meta("{\"title\":\"T\",\"is_live\":false,\"duration\":5}"));
    assertThat(download(runner).metadata().duration()).isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void onlyTheTaggedLineIsMetadata() {
    FakeProcessRunner bare = writing("{\"title\":\"T\",\"duration\":5}\n");
    assertKind(() -> download(bare), Kind.FAILED);

    FakeProcessRunner two =
        writing(
            meta("{\"title\":\"First\",\"duration\":5}")
                + meta("{\"title\":\"Second\",\"duration\":6}"));
    assertThat(download(two).metadata().title()).isEqualTo("First");
  }

  @Test
  void noMetadataAndNonZeroExitIsClassifiedFromStderr() {
    String secret = "ERROR: Private video at /secret/path";
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(1, "", secret));
    assertThatThrownBy(() -> download(runner))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.PRIVATE);
              assertThat(f.getMessage()).doesNotContain("secret").doesNotContain(URL);
            });
    FakeProcessRunner unsupported =
        FakeProcessRunner.returning(new ProcessResult(1, "", "Unsupported URL: x"));
    assertKind(() -> download(unsupported), Kind.UNSUPPORTED);
    FakeProcessRunner other = FakeProcessRunner.returning(new ProcessResult(2, "", null));
    assertKind(() -> download(other), Kind.FAILED);
    FakeProcessRunner silent = FakeProcessRunner.returning(ok(""));
    assertKind(() -> download(silent), Kind.FAILED);
  }

  @Test
  void validMetadataAndNonZeroExitIsClassifiedFromStderrAndCleaned() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a.part"));
          return new ProcessResult(1, GOOD, "ERROR: Sign in to confirm");
        });

    assertKind(() -> download(runner), Kind.PRIVATE);

    assertNoSourceFiles();
  }

  @Test
  void timeoutFromRunnerPropagatesAndRemovesTheFiles() {
    touch(dir.resolve("source.m4a"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a.part"));
          throw JobFailure.of(Kind.TIMEOUT);
        });

    assertKind(() -> download(runner), Kind.TIMEOUT);

    assertNoSourceFiles();
  }

  @Test
  void warningsOnStderrDoNotFailAnExitZeroRun() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          return new ProcessResult(0, GOOD, "members-only extras are private");
        });

    assertThat(download(runner).source()).isEqualTo(dir.resolve("source.m4a"));
  }

  @Test
  void percentInJobDirIsEscaped() throws IOException {
    Path odd = Files.createDirectory(dir.resolve("a%b%(x)s"));
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(odd.resolve("source.webm"));
          return ok(GOOD);
        });

    DownloadedMedia result = client(runner).download(URL, odd);

    assertThat(result.source()).isEqualTo(odd.resolve("source.webm"));
    List<String> args = runner.calls.get(0);
    assertThat(args.get(args.indexOf("-o") + 1)).isEqualTo(dir + "/a%%b%%(x)s/source.%(ext)s");
  }

  @Test
  void staleSourceFilesAreRemovedBeforeRunning() {
    touch(dir.resolve("source.m4a"));
    touch(dir.resolve("source.webm.part"));
    touch(dir.resolve("source.m4a.ytdl"));
    touch(dir.resolve("audio.wav"));
    FakeProcessRunner runner = FakeProcessRunner.returning(ok(GOOD));

    assertKind(() -> download(runner), Kind.FAILED);

    assertNoSourceFiles();
    assertThat(dir.resolve("audio.wav")).exists();
  }

  @Test
  void noCompletedSourceWithoutTheSizeLineIsFailed() {
    String[][] cases = {
      {}, {"source.webm.part", "source.webm.ytdl"}, {"source.m4a", "source.webm"}
    };
    for (String[] files : cases) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            for (String file : files) {
              touch(dir.resolve(file));
            }
            return ok(GOOD);
          });
      assertKind(() -> download(runner), Kind.FAILED);
      assertNoSourceFiles();
    }
  }

  @Test
  void anEmptySourceIsNoCompletedSource() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          try {
            Files.createFile(dir.resolve("source.m4a"));
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          return ok(GOOD);
        });
    assertKind(() -> download(runner), Kind.FAILED);
    assertNoSourceFiles();
  }

  @Test
  void aKnownOversizedSourceIsRefusedFromTheSizeLine() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(ok(GOOD + sizeLine(2147483649L, 2147483648L)));

    assertThatThrownBy(() -> download(runner))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LARGE);
              assertThat(f).hasMessage("The video file is larger than 2 GB.");
              assertThat(f.isServiceOutage()).isFalse();
            });
  }

  @Test
  void theSizeLineCountsOnlyWhenItsSizeIsAboveTheLimit() {
    String[] notRefusals = {
      sizeLine(2147483648L, 2147483648L),
      sizeLine(5, 2147483648L),
      "[download] File is larger than max-filesize (abc bytes > 1 bytes). Aborting.\n",
      "something [download] File is larger than max-filesize (2147483649 bytes > 2147483648 bytes). Aborting.\n",
      "[download] File is larger than max-filesize (2147483649 bytes > 2147483648 bytes).\n",
    };
    for (String line : notRefusals) {
      FakeProcessRunner runner = FakeProcessRunner.returning(ok(GOOD + line));
      assertKind(() -> download(runner), Kind.FAILED);
    }
  }

  @Test
  void aSizeLineWithAFinishedSourceDoesNotRefuseIt() {
    FakeProcessRunner runner = writing(GOOD + sizeLine(2147483649L, 2147483648L));
    assertThat(download(runner).source()).isEqualTo(dir.resolve("source.m4a"));
  }

  @Test
  void aSourceExactlyAtTheLimitPassesAndOneByteMoreIsRefused() throws IOException {
    AppProperties.Jobs jobs =
        new AppProperties.Jobs(
            Path.of("w"),
            Duration.ofHours(3),
            DataSize.ofBytes(10),
            Duration.ofHours(1),
            Duration.ofMinutes(30),
            Duration.ofMinutes(20),
            Duration.ofMinutes(1),
            List.of());
    for (int size : new int[] {9, 10}) {
      FakeProcessRunner ok = bytesRunner(size);
      assertThat(clientWith(ok, jobs).download(URL, dir).source()).exists();
    }
    FakeProcessRunner over = bytesRunner(11);

    assertThatThrownBy(() -> clientWith(over, jobs).download(URL, dir))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.TOO_LARGE);
              assertThat(f).hasMessage("The video file is larger than 10 bytes.");
            });
    assertNoSourceFiles();
  }

  private FakeProcessRunner bytesRunner(int size) {
    return new FakeProcessRunner((args, timeout) -> {
      try {
        Files.write(dir.resolve("source.m4a"), new byte[size]);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return ok(GOOD);
    });
  }

  @Test
  void theWatchdogSumsEverySourceFileAndFailsOnlyAboveTheLimit() throws IOException {
    AppProperties.Jobs jobs =
        new AppProperties.Jobs(
            Path.of("w"),
            Duration.ofHours(3),
            DataSize.ofBytes(10),
            Duration.ofHours(1),
            Duration.ofMinutes(30),
            Duration.ofMinutes(20),
            Duration.ofMinutes(1),
            List.of());
    List<JobFailure> seen = new java.util.ArrayList<>();
    FakeProcessRunner runner =
        new FakeProcessRunner(
            (args, timeout) -> {
              throw new IllegalStateException("replaced below");
            }) {
          @Override
          public ProcessResult run(
              List<String> args, Duration timeout, java.util.function.Supplier<JobFailure> dog) {
            try {
              seen.add(dog.get());
              Files.write(dir.resolve("source.m4a.part"), new byte[6]);
              seen.add(dog.get());
              Files.write(dir.resolve("source.m4a.part-Frag3"), new byte[4]);
              seen.add(dog.get());
              Files.write(dir.resolve("source.m4a.ytdl"), new byte[1]);
              Files.write(dir.resolve("audio.wav"), new byte[100]);
              seen.add(dog.get());
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
            throw seen.get(3);
          }
        };

    assertThatThrownBy(() -> clientWith(runner, jobs).download(URL, dir))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> assertThat(f.getMessage()).isEqualTo("The video file is larger than 10 bytes."));

    assertThat(seen.subList(0, 3)).containsOnlyNulls();
    assertThat(seen.get(3).kind()).isEqualTo(Kind.TOO_LARGE);
    assertNoSourceFiles();
    assertThat(dir.resolve("audio.wav")).exists();
  }

  @Test
  void aWatchdogFailureLeavesNoFilesAndIsNotAnOutage() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a.part"));
          throw JobFailure.tooLarge(DataSize.ofMegabytes(1));
        });

    assertKind(() -> download(runner), Kind.TOO_LARGE);

    assertNoSourceFiles();
  }

  @Test
  void bothFilesystemQuirksCountAsZero() {
    // a missing job directory is a failed call and starts nothing
    FakeProcessRunner runner = FakeProcessRunner.returning(ok(GOOD));
    assertKind(() -> client(runner).download(URL, dir.resolve("nope")), Kind.FAILED);
    assertThat(runner.calls).isEmpty();
  }

  @Test
  void theLeaseIsOneFreshOnePerRunAndClosedAfterIt() {
    List<String> seen = new java.util.ArrayList<>();
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          seen.add(args.get(args.indexOf("--proxy") + 1));
          touch(dir.resolve("source.m4a"));
          return ok(GOOD);
        });

    client(runner).download(URL, dir);
    client(runner).download(URL, dir);

    assertThat(seen.get(0)).isNotEqualTo(seen.get(1));
    assertThat(connectThroughProxy(List.of("--proxy", seen.get(0)), "public.test:443"))
        .contains("407");
  }

  @Test
  void aBlockedConnectionIsUnsupportedWhateverTheExitCodeAndRemovesEverySourceFile() {
    touch(dir.resolve("audio.wav"));
    for (int exit : new int[] {0, 1}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            touch(dir.resolve("source.m4a"));
            touch(dir.resolve("source.webm.part"));
            touch(dir.resolve("source.m4a.ytdl"));
            assertThat(connectThroughProxy(args, "internal.test:443")).contains("403");
            return new ProcessResult(exit, GOOD, "ERROR: boom");
          });

      assertKind(() -> download(runner), Kind.UNSUPPORTED);

      assertNoSourceFiles();
      assertThat(dir.resolve("audio.wav")).exists();
    }
  }

  @Test
  void aBlockedConnectionBeatsARunnerFailureAndAWatchdogFailure() {
    for (Kind kind : new Kind[] {Kind.TIMEOUT, Kind.FAILED, Kind.TOO_LARGE}) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            touch(dir.resolve("source.m4a.part"));
            connectThroughProxy(args, "internal.test:443");
            throw JobFailure.of(kind);
          });
      assertKind(() -> download(runner), Kind.UNSUPPORTED);
      assertNoSourceFiles();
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
      assertKind(() -> download(runner), kind);
    }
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

    assertKind(() -> client(runner).download(URL, jobDir), Kind.UNSUPPORTED);
  }

  @Test
  void aStoppedProxyFailsTheCallAndStartsNothing() {
    proxy.close();
    FakeProcessRunner runner = FakeProcessRunner.returning(ok("{}"));

    assertKind(() -> download(runner), Kind.FAILED);

    assertThat(runner.calls).isEmpty();
  }

  @Test
  void aNameThatDoesNotResolveIsLeftToYtDlp() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(2, "", ""));

    assertKind(() -> client(runner).download("https://dead.test/x", dir), Kind.FAILED);

    assertThat(runner.calls).hasSize(1);
  }

  // ---- what reaches the log (TD15) ----

  private static final String SECRET_URL = "https://example.com/v?token=abc";
  private static final String ID = "jNQXAC9IVRw";

  private LogCapture log;

  @BeforeEach
  void captureLog() {
    log = new LogCapture();
  }

  @AfterEach
  void releaseLog() {
    log.close();
  }

  private void assertNoSecretInLog() {
    assertThat(log.text())
        .doesNotContain(ID)
        .doesNotContain("token=abc")
        .doesNotContain("example.com")
        .doesNotContain("https://")
        .doesNotContain("secret/path")
        .doesNotContain("private-videos");
  }

  private static String noisyStderr() {
    return "[youtube] Extracting URL: "
        + SECRET_URL
        + "\n[youtube] "
        + ID
        + ": Downloading player\nWARNING: redirect to https://example.com/redirect?token=abc\n"
        + "ERROR: [youtube] "
        + ID
        + ": Video unavailable (example.com/v?token=abc)\n";
  }

  private static final String EXPECTED_LINE =
      "yt-dlp exited with 1: [youtube] Extracting URL: <url> [youtube] <id>: Downloading player"
          + " WARNING: redirect to <url> ERROR: [youtube] <id>: Video unavailable (<url> ";

  @Test
  void aFailedRunLogsOneMaskedLine() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(1, "", noisyStderr()));

    assertKind(() -> client(runner).download(SECRET_URL, dir), Kind.FAILED);

    assertThat(log.messages()).containsExactly(EXPECTED_LINE);
    assertNoSecretInLog();
  }

  @Test
  void aMarkerInsideALinkStillClassifiesButIsNotLogged() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            new ProcessResult(
                1, "", "ERROR: Unable to open https://x.example/members-only-videos"));

    assertKind(() -> client(runner).download(SECRET_URL, dir), Kind.PRIVATE);

    assertThat(log.messages()).containsExactly("yt-dlp exited with 1: ERROR: Unable to open <url>");
    assertNoSecretInLog();
  }

  @Test
  void aTimeoutAndARunnerFailureLogNothingFromTheClient() {
    for (JobFailure failure :
        new JobFailure[] {
          JobFailure.of(Kind.TIMEOUT),
          JobFailure.of(Kind.FAILED, new IOException("Cannot run program \"yt-dlp\""))
        }) {
      FakeProcessRunner runner =
          new FakeProcessRunner((args, timeout) -> {
            throw failure;
          });
      assertThatThrownBy(() -> client(runner).download(SECRET_URL, dir))
          .isInstanceOf(JobFailure.class);
    }

    assertThat(log.events()).isEmpty();
    assertNoSecretInLog();
  }

  @Test
  void aBlockedDownloadLogsOnlyTheProxyLine() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          connectThroughProxy(args, "internal.example:443");
          return new ProcessResult(1, "", noisyStderr());
        });

    assertKind(() -> client(runner).download(SECRET_URL, dir), Kind.UNSUPPORTED);

    assertThat(log.messages()).hasSize(1);
    assertThat(log.messages().get(0)).startsWith("egress blocked: range=").contains("port=443");
    assertThat(log.text()).doesNotContain("internal.example").doesNotContain("secret");
    assertNoSecretInLog();
  }

  @Test
  void theLineAboutFilesThatCannotBeRemovedHoldsNoLink() {
    Path jobDir = dir.resolve("job2");
    try {
      Files.createDirectory(jobDir);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          connectThroughProxy(args, "internal.example:443");
          try {
            Files.delete(jobDir);
          } catch (IOException e) {
            throw new UncheckedIOException(e);
          }
          return ok("");
        });

    assertKind(() -> client(runner).download(SECRET_URL, jobDir), Kind.UNSUPPORTED);

    assertThat(log.messages()).contains("Could not remove the files of a download");
    assertNoSecretInLog();
  }

  @Test
  void metadataThatIsNotJsonLogsOnlyTheExceptionClass() {
    for (String text : new String[] {SECRET_URL, "not json", "{\"title\":\"T\"} " + SECRET_URL}) {
      FakeProcessRunner runner = writing(meta(text));
      assertThatThrownBy(() -> client(runner).download(SECRET_URL, dir))
          .isInstanceOfSatisfying(
              JobFailure.class,
              f -> {
                assertThat(f.kind()).isEqualTo(Kind.FAILED);
                assertThat(f.getCause()).isNull();
              });
    }

    assertThat(log.messages())
        .hasSize(3)
        .allMatch(m -> m.matches("yt-dlp printed metadata that is not valid JSON \\(\\w+\\)"));
    assertThat(log.messages().get(0)).endsWith("(JsonParseException)");
    assertNoSecretInLog();
  }

  @Test
  void metadataThatParsesButIsNotAnObjectLogsNothing() {
    for (String text : new String[] {"[1]", ""}) {
      FakeProcessRunner runner = writing(meta(text));
      assertThatThrownBy(() -> client(runner).download(SECRET_URL, dir))
          .isInstanceOfSatisfying(
              JobFailure.class,
              f -> {
                assertThat(f.kind()).isEqualTo(Kind.FAILED);
                assertThat(f.getCause()).isNull();
              });
    }

    assertThat(log.events()).isEmpty();
  }

  @Test
  void aSuccessfulRunLogsNothingWhateverStderrHolds() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          touch(dir.resolve("source.m4a"));
          return new ProcessResult(0, GOOD, noisyStderr());
        });

    client(runner).download(SECRET_URL, dir);

    assertThat(log.events()).isEmpty();
  }

  @Test
  void aNullStderrOnFailureLogsAnEmptyText() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(2, "", null));

    assertKind(() -> client(runner).download(SECRET_URL, dir), Kind.FAILED);

    assertThat(log.messages()).containsExactly("yt-dlp exited with 2: ");
  }
}
