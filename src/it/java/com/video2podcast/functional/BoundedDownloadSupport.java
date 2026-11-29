package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.video2podcast.job.JobFailure;
import com.video2podcast.media.ProcessResult;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;

/** TD17 fake-process arrangements and isolated filesystem snapshots. */
final class BoundedDownloadSupport implements AutoCloseable {
  final PipelineWorld w;
  long sourceBytes = -1, exactRefusal = -1;
  String files;
  boolean growing;
  ProcessResult lastResult;
  BoundedMediaServer media;
  final Map<Path, byte[]> retained = new LinkedHashMap<>();
  byte[] deferredBefore;
  Path retainedDir;
  DeferredSupport.Schedule schedule;

  BoundedDownloadSupport(PipelineWorld w) {
    this.w = w;
  }

  ProcessResult acquire(List<String> args, Supplier<JobFailure> watchdog) throws IOException {
    Path dir = PipelineWorld.output(args).getParent();
    String metadata =
        "v2p-meta "
            + (w.metadata == null
                ? PipelineWorld.stringify(Map.of("title", w.title, "duration", w.seconds))
                : w.metadata);
    String stdout = metadata;
    long limit = Long.parseLong(args.get(args.indexOf("--max-filesize") + 1));
    if (exactRefusal >= 0) {
      stdout +=
          "\n[download] File is larger than max-filesize ("
              + exactRefusal
              + " bytes > "
              + limit
              + " bytes). Aborting.";
    } else if (growing) {
      // Each file individually fits: only aggregate partial + fragment + bookkeeping size crosses.
      resize(dir.resolve("source.m4a.part"), 600000);
      resize(dir.resolve("source.m4a.part-Frag1"), 500000);
      Files.writeString(dir.resolve("source.m4a.ytdl"), "fragment bookkeeping");
      JobFailure failure = watchdog.get();
      assertThat(failure)
          .as("watchdog must reject aggregate growth during the process")
          .isNotNull();
      throw failure;
    } else if (files != null) {
      switch (files) {
        case "no files" -> {}
        case "only source.m4a.part" -> Files.writeString(dir.resolve("source.m4a.part"), "partial");
        case "only source.m4a.ytdl" ->
            Files.writeString(dir.resolve("source.m4a.ytdl"), "bookkeeping");
        case "an empty source.m4a" -> Files.createFile(dir.resolve("source.m4a"));
        case "source.m4a and source.webm" -> {
          Files.writeString(dir.resolve("source.m4a"), "one");
          Files.writeString(dir.resolve("source.webm"), "two");
        }
        default -> throw new AssertionError("Unknown fixture: " + files);
      }
    } else {
      Path source = dir.resolve("source.m4a");
      Files.copy(MediaFixtures.recording(1, "m4a"), source, StandardCopyOption.REPLACE_EXISTING);
      if (sourceBytes >= 0) resize(source, sourceBytes);
    }
    lastResult = new ProcessResult(0, stdout, "");
    return lastResult;
  }

  static void resize(Path path, long length) throws IOException {
    try (var file = new RandomAccessFile(path.toFile(), "rw")) {
      file.setLength(length);
    }
  }

  void seedRetained() throws IOException {
    retainedDir =
        Files.createDirectories(w.root.resolve("work").resolve(UUID.randomUUID().toString()));
    var j = PipelineWorld.JSON.createObjectNode();
    j.put("jobId", retainedDir.getFileName().toString())
        .put("ownerUserId", 101)
        .put("chatId", 101)
        .put("summaryMessageId", 701)
        .put("title", "Retained talk")
        .put("durationSeconds", 300)
        .put("createdAt", w.clock.instant().toString());
    var f = j.putObject("files");
    for (String kind : List.of("AUDIO", "TRANSCRIPT"))
      f.putObject(kind)
          .put("path", kind.equals("AUDIO") ? "source.m4a" : "transcript.txt")
          .put("state", "AVAILABLE")
          .put("expiresAt", w.clock.instant().plusSeconds(3600).toString());
    Files.writeString(retainedDir.resolve("job.json"), j.toString());
    Files.writeString(retainedDir.resolve("source.m4a"), "retained audio");
    Files.writeString(retainedDir.resolve("transcript.txt"), "retained transcript");
    Files.writeString(
        w.root.resolve("allowed-users.json"),
        PipelineWorld.stringify(
            Map.of(
                "users",
                List.of(
                    Map.of("id", 101, "addedAt", w.clock.instant().toString(), "addedBy", 1),
                    Map.of("id", 202, "addedAt", w.clock.instant().toString(), "addedBy", 1)),
                "pending",
                List.of(),
                "denied",
                List.of())));
    // Startup acknowledgements must not rewrite the seeded access file.
    w.allowed = false;
    w.user = 202;
  }

  void snapshot() throws IOException {
    try (var paths = Files.walk(retainedDir)) {
      for (Path p : paths.filter(Files::isRegularFile).toList())
        retained.put(p, Files.readAllBytes(p));
    }
    Path access = w.root.resolve("allowed-users.json");
    retained.put(access, Files.readAllBytes(access));
  }

  void seedDeferred() throws IOException {
    Files.writeString(
        w.root.resolve("deferred-jobs.json"),
        PipelineWorld.stringify(
            Map.of(
                "jobs",
                List.of(
                    Map.of(
                        "id",
                        UUID.randomUUID().toString(),
                        "url",
                        "http://videos.example/unrelated",
                        "ownerUserId",
                        303,
                        "chatId",
                        303,
                        "statusMessageId",
                        909,
                        "attempts",
                        0,
                        "parkedAt",
                        w.clock.instant().toString())))));
    deferredBefore = Files.readAllBytes(w.root.resolve("deferred-jobs.json"));
    schedule = new DeferredSupport.Schedule();
    // Use real Spring registration, but advance only the retry task explicitly at the final step.
  }

  void noDeferredForSubmission() {
    Path path = w.root.resolve("deferred-jobs.json");
    if (Files.exists(path)) {
      JsonNode jobs = PipelineWorld.json(PipelineWorld.read(path)).path("jobs");
      assertThat(jobs.valueStream()).noneMatch(j -> j.path("url").asText().equals(w.lastUrl));
    }
  }

  @Override
  public void close() {
    if (media != null) media.close();
    if (schedule != null) schedule.shutdown();
  }
}
