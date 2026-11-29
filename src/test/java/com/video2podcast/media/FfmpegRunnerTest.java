package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.video2podcast.config.AppProperties;
import com.video2podcast.job.JobFailure;
import com.video2podcast.job.JobFailure.Kind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.util.unit.DataSize;

class FfmpegRunnerTest {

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

  private static void write(Path file, String content) {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static ProcessResult ok() {
    return new ProcessResult(0, "", "");
  }

  private static void assertKind(Runnable action, Kind kind) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(JobFailure.class, f -> assertThat(f.kind()).isEqualTo(kind));
  }

  @Test
  void toChunksCommandAndOrderedResult() {
    Path source = dir.resolve("source.m4a");
    Path chunks = dir.resolve("chunks");
    write(chunks.resolve("chunk-009.wav"), "stale");
    write(chunks.resolve("keep.txt"), "other");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          assertThat(chunks.resolve("chunk-009.wav")).doesNotExist();
          write(chunks.resolve("chunk-002.wav"), "c");
          write(chunks.resolve("chunk-000.wav"), "a");
          write(chunks.resolve("chunk-001.wav"), "b");
          return ok();
        });

    List<Path> result = new FfmpegRunner(runner, JOBS).toChunks(source, dir);

    assertThat(result)
        .containsExactly(
            chunks.resolve("chunk-000.wav"),
            chunks.resolve("chunk-001.wav"),
            chunks.resolve("chunk-002.wav"));
    assertThat(chunks.resolve("keep.txt")).exists();
    assertThat(dir.resolve("audio.wav")).doesNotExist();
    assertThat(runner.calls).hasSize(1);
    assertThat(runner.calls.get(0))
        .containsExactly(
            "ffmpeg",
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            source.toString(),
            "-vn",
            "-ar",
            "16000",
            "-ac",
            "1",
            "-c:a",
            "pcm_s16le",
            "-f",
            "segment",
            "-segment_time",
            "600",
            "-reset_timestamps",
            "1",
            chunks + "/chunk-%03d.wav");
    assertThat(runner.timeouts.get(0)).isEqualTo(Duration.ofMinutes(20));
  }

  @Test
  void toChunksTimeoutPropagates() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          throw JobFailure.of(Kind.TIMEOUT);
        });
    assertKind(
        () -> new FfmpegRunner(runner, JOBS).toChunks(dir.resolve("s.m4a"), dir), Kind.TIMEOUT);
  }

  @Test
  void toChunksWithNoChunkIsFailed() {
    write(dir.resolve("chunks/chunk-000.wav"), "stale");
    FakeProcessRunner runner = FakeProcessRunner.returning(ok());

    assertKind(
        () -> new FfmpegRunner(runner, JOBS).toChunks(dir.resolve("s.m4a"), dir), Kind.FAILED);

    assertThat(dir.resolve("chunks/chunk-000.wav")).doesNotExist();
  }

  @Test
  void toChunksWithUnusableChunksDirIsFailed() {
    write(dir.resolve("chunks"), "a file, not a directory");
    FakeProcessRunner runner = FakeProcessRunner.returning(ok());

    assertKind(
        () -> new FfmpegRunner(runner, JOBS).toChunks(dir.resolve("s.m4a"), dir), Kind.FAILED);

    assertThat(runner.calls).isEmpty();
  }

  @Test
  void toChunksNonZeroExitIsFailedAndMasksStderr() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(1, "", "boom /x"));
    assertThatThrownBy(() -> new FfmpegRunner(runner, JOBS).toChunks(dir.resolve("s.m4a"), dir))
        .isInstanceOfSatisfying(
            JobFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(Kind.FAILED);
              assertThat(f.getMessage()).doesNotContain("boom");
            });
  }

  @Test
  void encodeM4aCommandAndResult() {
    Path source = dir.resolve("source.mp4");
    Path target = dir.resolve("out.m4a");
    write(target, "stale");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          assertThat(target).doesNotExist();
          write(target, "aac");
          return ok();
        });

    Path result = new FfmpegRunner(runner, JOBS).encodeM4a(source, target, 37, true);

    assertThat(result).isEqualTo(target);
    assertThat(runner.calls.get(0))
        .containsExactly(
            "ffmpeg",
            "-nostdin",
            "-hide_banner",
            "-loglevel",
            "error",
            "-y",
            "-i",
            source.toString(),
            "-vn",
            "-ac",
            "1",
            "-c:a",
            "aac",
            "-b:a",
            "37k",
            "-movflags",
            "+faststart",
            target.toString());
    assertThat(runner.timeouts.get(0)).isEqualTo(JOBS.ffmpegTimeout());
  }

  @Test
  void encodeM4aLimitsAMultichannelSourceToStereoWhenNotMono() {
    Path target = dir.resolve("out.m4a");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          write(target, "aac");
          return ok();
        });

    new FfmpegRunner(runner, JOBS).encodeM4a(dir.resolve("s.webm"), target, 128, false);

    assertThat(runner.calls.get(0)).contains("-ac", "2", "128k").doesNotContain("1");
  }

  @Test
  void probeAudioCodecCommandAndResult() {
    Path source = dir.resolve("source.m4a");
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(0, "eac3\n", ""));

    Optional<String> codec = new FfmpegRunner(runner, JOBS).probeAudioCodec(source);

    assertThat(codec).contains("eac3");
    assertThat(runner.calls.get(0))
        .containsExactly(
            "ffprobe",
            "-v",
            "error",
            "-select_streams",
            "a:0",
            "-show_entries",
            "stream=codec_name",
            "-of",
            "default=noprint_wrappers=1:nokey=1",
            source.toString());
    assertThat(runner.timeouts.get(0)).isEqualTo(JOBS.ffmpegTimeout());
  }

  @Test
  void probeAudioCodecLowercasesAndTrims() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(new ProcessResult(0, "\n  AAC \r\n", ""));

    assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a")))
        .contains("aac");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "\n", "   ", "N/A?", "two words", "aac; rm"})
  void probeAudioCodecIsUnknownWithoutAUsableName(String stdout) {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(0, stdout, ""));

    assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a"))).isEmpty();
  }

  @Test
  void probeAudioCodecIsUnknownOnANullStdout() {
    FakeProcessRunner runner = FakeProcessRunner.returning(new ProcessResult(0, null, ""));

    assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a"))).isEmpty();
  }

  @Test
  void probeAudioCodecIsUnknownOnAnExitCode() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(new ProcessResult(1, "aac", "moov atom not found"));

    assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a"))).isEmpty();
  }

  @Test
  void probeAudioCodecIsUnknownWhenTheProgramCannotRun() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          throw JobFailure.of(Kind.FAILED);
        });

    assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a"))).isEmpty();
  }

  @Test
  void probeAudioCodecPassesATimeoutOn() {
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          throw JobFailure.of(Kind.TIMEOUT);
        });

    assertKind(
        () -> new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("s.m4a")), Kind.TIMEOUT);
  }

  @Test
  void encodeM4aFailsOnAnExitCodeAndLeavesNothing() {
    Path target = dir.resolve("out.m4a");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          write(target, "partial");
          return new ProcessResult(1, "", "boom");
        });

    assertKind(
        () -> new FfmpegRunner(runner, JOBS).encodeM4a(dir.resolve("s.webm"), target, 64, true),
        Kind.FAILED);
    assertThat(target).doesNotExist();
  }

  @Test
  void encodeM4aFailsWhenNoOrEmptyOutputIsWritten() {
    Path target = dir.resolve("out.m4a");

    assertKind(
        () ->
            new FfmpegRunner(FakeProcessRunner.returning(ok()), JOBS)
                .encodeM4a(dir.resolve("s.webm"), target, 64, true),
        Kind.FAILED);

    FakeProcessRunner empty =
        new FakeProcessRunner((args, timeout) -> {
          write(target, "");
          return ok();
        });
    assertKind(
        () -> new FfmpegRunner(empty, JOBS).encodeM4a(dir.resolve("s.webm"), target, 64, true),
        Kind.FAILED);
    assertThat(target).doesNotExist();
  }

  @Test
  void encodeM4aPassesATimeoutOn() {
    Path target = dir.resolve("out.m4a");
    FakeProcessRunner runner =
        new FakeProcessRunner((args, timeout) -> {
          write(target, "partial");
          throw JobFailure.of(Kind.TIMEOUT);
        });

    assertKind(
        () -> new FfmpegRunner(runner, JOBS).encodeM4a(dir.resolve("s.webm"), target, 64, true),
        Kind.TIMEOUT);
    assertThat(target).doesNotExist();
  }

  @Test
  void encodeM4aFailsWhenTheTargetCannotBeReplaced() throws IOException {
    Path target = dir.resolve("out.m4a");
    Files.createDirectories(target.resolve("inner"));

    assertKind(
        () ->
            new FfmpegRunner(FakeProcessRunner.returning(ok()), JOBS)
                .encodeM4a(dir.resolve("s.webm"), target, 64, true),
        Kind.FAILED);
  }

  @Test
  void aFailedProbeLogsStderrWithoutLinks() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            new ProcessResult(1, "", "comment: https://example.com/watch?v=abc\nboom"));

    try (LogCapture log = new LogCapture()) {
      assertThat(new FfmpegRunner(runner, JOBS).probeAudioCodec(dir.resolve("source.m4a")))
          .isEmpty();

      assertThat(log.messages()).containsExactly("ffprobe exited with 1: comment: <url> boom");
    }
  }

  @Test
  void aFailedEncodeLogsStderrWithoutLinks() {
    FakeProcessRunner runner =
        FakeProcessRunner.returning(
            new ProcessResult(1, "", "comment: https://example.com/watch?v=abc\nboom"));

    try (LogCapture log = new LogCapture()) {
      assertKind(
          () -> new FfmpegRunner(runner, JOBS).toChunks(dir.resolve("source.m4a"), dir),
          Kind.FAILED);

      assertThat(log.messages()).containsExactly("ffmpeg exited with 1: comment: <url> boom");
    }
  }
}
