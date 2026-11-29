package com.video2podcast.functional;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.video2podcast.job.JobFailure;
import com.video2podcast.media.ProcessResult;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.telegram.telegrambots.meta.api.objects.Update;

/** TD16 controls only external HTTP/process boundaries and application lifecycle. */
final class DeliveryConcurrencySupport implements AutoCloseable {
  static final String SECOND = "22222222-2222-4222-8222-222222222222";
  static final String THIRD = "33333333-3333-4333-8333-333333333333";
  static final String FOURTH = "44444444-4444-4444-8444-444444444444";
  final TranscriptWorld w;
  final Map<String, Upload> uploads = new ConcurrentHashMap<>();
  final List<TranscriptWorld.Call> appliedEdits = new CopyOnWriteArrayList<>();
  final Set<Long> occupyingChats = new LinkedHashSet<>();
  final AtomicInteger nextMessage = new AtomicInteger(900);
  final CountDownLatch editArrived = new CountDownLatch(1);
  final CountDownLatch releaseEdit = new CountDownLatch(1);
  final List<Update> submittedUpdates = new CopyOnWriteArrayList<>();
  volatile boolean holdEveryUpload, holdNextEdit;
  boolean childMode;
  int heldEditMessage = 701;
  volatile long heldEditIndex;
  volatile int rejectNextEditMessage = -1;
  Process child;
  int childUpdate;
  long videoUser = 202;
  String accessDecision;
  Future<?> scheduled;

  DeliveryConcurrencySupport(TranscriptWorld w) {
    this.w = w;
  }

  ProcessResult run(
      List<String> args, Duration timeout, java.util.function.Supplier<JobFailure> watchdog) {
    if (args.getFirst().equals("ffprobe")
        || (args.getFirst().equals("ffmpeg") && args.getLast().endsWith("out.m4a"))) {
      w.retention.commands.add(List.copyOf(args));
      return w.audio.run(args, timeout, watchdog);
    }
    return w.retention.run(args, timeout, watchdog);
  }

  void seedAccess() {
    Path path = w.root.resolve("allowed-users.json");
    if (Files.exists(path)) return;
    try {
      var users =
          w.allowed.stream()
              .map(id ->
                  Map.of("id", id, "addedAt", w.clock.instant().toString(), "addedBy", w.admin))
              .toList();
      Files.writeString(
          path,
          PipelineWorld.stringify(
              Map.of("users", users, "pending", List.of(), "denials", List.of())));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  boolean started() {
    return w.context != null || child != null;
  }

  void allow(long id) {
    if (started()) update(Updates.privateMessage(w.admin, "/allow " + id));
  }

  void tap(Update update) {
    update(update);
  }

  void update(Update update) {
    w.start();
    submittedUpdates.add(update);
    if (childMode) {
      try {
        Path file = w.root.resolve("update-" + (++childUpdate) + ".json");
        Path temp = w.root.resolve("update-writing.json");
        Files.writeString(temp, PipelineWorld.JSON.writeValueAsString(update));
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
        PipelineWorld.until(() -> assertThat(w.root.resolve("done-" + childUpdate)).exists());
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    } else {
      // This is the library's normal list entry point: it enqueues each update on its one consumer.
      // A following marker observes completion on that same stream, never a concurrent direct
      // handler.
      w.bot().consume(List.of(update));
      long marker = 8_000_000L + submittedUpdates.size();
      w.bot().consume(List.of(Updates.privateMessage(marker, "/whoami")));
    }
    long marker = 8_000_000L + submittedUpdates.size();
    PipelineWorld.until(() ->
        assertThat(w.calls("sendMessage"))
            .anySatisfy(c -> assertThat(c.json().path("chat_id").asLong()).isEqualTo(marker)));
    w.events.removeIf(
        c -> !c.request().isMultipart() && c.json().path("chat_id").asLong() == marker);
  }

  void cloneJob(String id, long owner, int message) throws Exception {
    ObjectNode job = w.job();
    job.put("jobId", id)
        .put("ownerUserId", owner)
        .put("chatId", owner)
        .put("summaryMessageId", message);
    Path dir = Files.createDirectories(w.root.resolve("work").resolve(id));
    Files.writeString(dir.resolve("job.json"), PipelineWorld.stringify(job));
    for (String name : List.of("source.m4a", "transcript.txt"))
      Files.copy(w.dir.resolve(name), dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
    w.allowed.add(owner);
    allow(owner);
  }

  void occupy() throws Exception {
    cloneJob(SECOND, 505, 705);
    cloneJob(THIRD, 606, 706);
    holdEveryUpload = true;
    occupyingChats.addAll(List.of(505L, 606L));
    w.audio.queued = true;
    w.tap("audio:" + SECOND, 505, 705, 505, "private");
    assertHeld("audio", 505);
    w.tap("transcript:" + THIRD, 606, 706, 606, "private");
    assertHeld("document", 606);
    // All subsequently started deliveries run normally; only these two responses stay held.
    holdEveryUpload = false;
    w.events.clear();
    w.telegram.resetRequests();
    w.before.clear();
    w.before.putAll(w.snapshot());
  }

  List<TranscriptWorld.Call> callsFor(String method, long chat) {
    return w.calls(method).stream().filter(c -> chat(c.request()) == chat).toList();
  }

  static long chat(Request request) {
    return request.isMultipart()
        ? Long.parseLong(request.getPart("chat_id").getBody().asString())
        : PipelineWorld.json(request.getBodyAsString()).path("chat_id").asLong();
  }

  static String method(String kind) {
    return kind.equals("audio") ? "sendaudio" : "senddocument";
  }

  static String key(String kind, long chat) {
    return method(kind) + ":" + chat;
  }

  Upload upload(String kind, long chat) {
    PipelineWorld.until(() -> assertThat(uploads).containsKey(key(kind, chat)));
    return uploads.get(key(kind, chat));
  }

  void assertHeld(String kind, long chat) {
    Upload upload = upload(kind, chat);
    assertThat(upload.release.getCount()).as("upload %s/%s still held", kind, chat).isEqualTo(1);
    assertThat(upload.finished.getCount()).isEqualTo(1);
  }

  void assertAnyHeld() {
    assertThat(uploads.values()).anySatisfy(u -> assertThat(u.release.getCount()).isEqualTo(1));
  }

  void resolve(String kind, long chat, boolean success) {
    Upload upload = upload(kind, chat);
    upload.success = success;
    upload.release.countDown();
    awaitLatch(upload.finished, "upload response released");
    if (chat == 101) {
      String file = kind.equals("audio") ? "AUDIO" : "TRANSCRIPT";
      state(TranscriptWorld.JOB, file, success ? "SENT" : "AVAILABLE");
    }
  }

  void releaseHeldUploads() {
    List<Upload> held = uploads.values().stream().filter(u -> u.release.getCount() == 1).toList();
    assertThat(held).isNotEmpty();
    held.forEach(u -> u.release.countDown());
    held.forEach(u -> awaitLatch(u.finished, "held response finished"));
    if (!w.calls("answerCallbackQuery").isEmpty()) {
      PipelineWorld.until(() -> {
        try {
          assertThat(w.job().path("files").findValuesAsText("state")).doesNotContain("SENDING");
        } catch (Exception e) {
          throw new AssertionError(e);
        }
      });
    }
  }

  void state(String id, String kind, String expected) {
    PipelineWorld.until(() -> {
      try {
        JsonNode file =
            PipelineWorld.JSON
                .readTree(
                    Files.readAllBytes(w.root.resolve("work").resolve(id).resolve("job.json")))
                .path("files")
                .path(kind);
        assertThat(file.path("state").asText()).isEqualTo(expected);
        boolean sent = expected.equals("SENT");
        assertThat(file.path("sentAt").isNull() || file.path("sentAt").isMissingNode())
            .isEqualTo(!sent);
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  void labels(String audio, String transcript) {
    PipelineWorld.until(() -> {
      var edits =
          appliedEdits.stream().filter(c -> c.json().path("message_id").asInt() == 701).toList();
      assertThat(edits).isNotEmpty();
      w.labels(edits.getLast(), audio, transcript);
    });
  }

  boolean editHeld() {
    return editArrived.getCount() == 0 && releaseEdit.getCount() == 1;
  }

  void tickDuringEdit() throws Exception {
    w.before.clear();
    w.before.putAll(w.snapshot());
    scheduled =
        w.updates.submit(() -> {
          try {
            w.retention.schedule.pass();
          } catch (Exception e) {
            throw new IllegalStateException(e);
          }
        });
    PipelineWorld.until(() -> assertThat(w.dir).doesNotExist());
  }

  ResponseDefinition response(Request request, String method) {
    if (method.equals("sendaudio") || method.equals("senddocument")) {
      long chat = chat(request);
      Upload upload = new Upload(method, chat);
      Upload previous = uploads.putIfAbsent(method + ":" + chat, upload);
      assertThat(previous).as("exactly one upload per kind/chat in TD16").isNull();
      if (!holdEveryUpload && !w.hold) upload.release.countDown();
      w.uploadReceived.countDown();
      w.uploads.incrementAndGet();
      awaitLatch(upload.release, "upload hold released");
      if (upload.success) w.uploadSuccess = w.clock.instant();
      upload.finished.countDown();
      return upload.success ? ok(FunctionalTest.MESSAGE_OK) : rejected();
    }
    if (method.equals("editmessagereplymarkup")) {
      int id = PipelineWorld.json(request.getBodyAsString()).path("message_id").asInt();
      if (id == rejectNextEditMessage) {
        rejectNextEditMessage = -1;
        return rejected();
      }
      if (id == w.retention.rejectMessage) return rejected();
      if (holdNextEdit && id == heldEditMessage) {
        holdNextEdit = false;
        heldEditIndex =
            w.calls("editMessageReplyMarkup").stream()
                .filter(edit -> edit.json().path("message_id").asInt() == id)
                .count();
        editArrived.countDown();
        awaitLatch(releaseEdit, "keyboard hold released");
      }
      appliedEdits.add(new TranscriptWorld.Call(method, request, null));
    }
    if (method.equals("answercallbackquery")) return ok("{\"ok\":true,\"result\":true}");
    if (method.equals("sendmessage")) {
      long chat = chat(request);
      // Real access requests need the message id of their actual owner notification.
      int id = chat == w.admin ? 803 : nextMessage.incrementAndGet();
      return ok(
          "{\"ok\":true,\"result\":{\"message_id\":"
              + id
              + ",\"date\":1700000000,\"chat\":{\"id\":"
              + chat
              + ",\"type\":\"private\"}}}");
    }
    return ok(FunctionalTest.MESSAGE_OK);
  }

  static ResponseDefinition ok(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body).build();
  }

  static ResponseDefinition rejected() {
    return aResponse()
        .withStatus(400)
        .withHeader("Content-Type", "application/json")
        .withBody("{\"ok\":false,\"error_code\":400,\"description\":\"fixture rejection\"}")
        .build();
  }

  static void awaitLatch(CountDownLatch latch, String description) {
    try {
      assertThat(latch.await(45, TimeUnit.SECONDS)).as(description).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  void remainsAbsent(Runnable assertion) {
    await()
        .during(Duration.ofMillis(250))
        .atMost(Duration.ofSeconds(2))
        .untilAsserted(assertion::run);
  }

  void startChild() {
    if (child != null) return;
    try {
      Path ready = w.root.resolve("child-ready");
      Files.deleteIfExists(ready);
      child =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-cp",
                  System.getProperty("java.class.path"),
                  DeliveryCrashApplication.class.getName(),
                  w.root.toAbsolutePath().toString(),
                  w.telegram.baseUrl(),
                  w.whisper.baseUrl(),
                  w.ollama.baseUrl(),
                  w.clock.instant().toString())
              .redirectErrorStream(true)
              .redirectOutput(w.root.resolve("child.log").toFile())
              .start();
      PipelineWorld.until(() -> {
        assertThat(child.isAlive()).as("child alive; see %s", w.root.resolve("child.log")).isTrue();
        assertThat(ready).exists();
      });
      for (long id : w.allowed) update(Updates.privateMessage(w.admin, "/allow " + id));
      w.events.clear();
      w.telegram.resetRequests();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  void killChild() {
    assertThat(child).isNotNull();
    child.destroyForcibly();
    try {
      assertThat(child.waitFor(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    child = null;
  }

  public void close() {
    if (child != null) killChild();
    releaseEdit.countDown();
    uploads.values().forEach(u -> u.release.countDown());
  }

  static final class Upload {
    final String method;
    final long chat;
    final CountDownLatch release = new CountDownLatch(1), finished = new CountDownLatch(1);
    volatile boolean success = true;

    Upload(String method, long chat) {
      this.method = method;
      this.chat = chat;
    }
  }
}
