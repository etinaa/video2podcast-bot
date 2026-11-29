package com.video2podcast.functional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.video2podcast.Video2PodcastApplication;
import com.video2podcast.bot.TelegramBot;
import com.video2podcast.media.HostResolver;
import com.video2podcast.media.ProcessRunner;
import com.video2podcast.media.UpstreamConnector;
import io.cucumber.java.After;
import io.cucumber.java.Before;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.telegram.telegrambots.meta.api.objects.Update;

/** T12 fixtures use Telegram HTTP, updates and files only; no delivery service is called. */
public class TranscriptWorld implements AutoCloseable {
  static final String JOB = "11111111-1111-4111-8111-111111111111";
  static final Duration WAIT = Duration.ofSeconds(15);
  final PipelineWorld.MutableClock clock = new PipelineWorld.MutableClock();
  final List<Call> events = new CopyOnWriteArrayList<>();
  final List<Future<?>> pending = new ArrayList<>();
  final ExecutorService updates = Executors.newVirtualThreadPerTaskExecutor();
  final AtomicInteger callbackIds = new AtomicInteger();
  final AtomicInteger uploads = new AtomicInteger();
  final AtomicInteger edits = new AtomicInteger();
  final Set<Long> allowed = new HashSet<>();
  final CountDownLatch uploadReceived = new CountDownLatch(1);
  final CountDownLatch releaseUpload = new CountDownLatch(1);
  final Map<String, byte[]> before = new TreeMap<>();
  WireMockServer telegram, whisper, ollama;
  ConfigurableApplicationContext context;
  Path root, dir, sentinel;
  AudioSupport audio;
  RetentionSupport retention;
  DeliveryConcurrencySupport concurrency;
  boolean active, hold, drop, rejectAnswer, persistedStartup;
  int rejectUpload, rejectEdit, tapStart;
  long user = 101, admin = 999;
  String originalTitle = "Budget meeting";
  byte[] transcriptBytes;
  ObjectNode initial;
  volatile Instant uploadSuccess;
  String lastCallback;

  @Before(value = "@T12", order = 10)
  public void begin() throws Exception {
    active = true;
    root = Files.createTempDirectory(Path.of("target"), "transcript-it-");
    dir = Files.createDirectories(root.resolve("work").resolve(JOB));
    telegram = WireMocks.scenarioServer(new Boundary());
    whisper = WireMocks.scenarioServer();
    ollama = WireMocks.scenarioServer();
    telegram.stubFor(
        any(anyUrl()).willReturn(aResponse().withHeader("Content-Type", "application/json")));
    clock.now = Instant.parse("2026-11-19T12:30:00Z");
    initial = PipelineWorld.JSON.createObjectNode();
    initial
        .put("jobId", JOB)
        .put("ownerUserId", 101)
        .put("chatId", 101)
        .put("summaryMessageId", 701)
        .put("title", originalTitle)
        .put("durationSeconds", 300)
        .put("createdAt", "2026-11-19T12:00:00Z");
    ObjectNode files = initial.putObject("files");
    for (String kind : List.of("AUDIO", "TRANSCRIPT")) {
      files
          .putObject(kind)
          .put("path", kind.equals("AUDIO") ? "source.m4a" : "transcript.txt")
          .put("state", "AVAILABLE")
          .put("expiresAt", "2026-11-19T13:00:00Z")
          .remove("sentAt");
    }
    allowed.add(user);
    write(initial);
    Files.write(dir.resolve("source.m4a"), new byte[] {1, 2, 3, 4});
    transcriptBytes = "The budget meeting is on Tuesday.\n".getBytes(StandardCharsets.UTF_8);
    Files.write(dir.resolve("transcript.txt"), transcriptBytes);
  }

  @Before(value = "@T13", order = 10)
  public void beginAudio() throws Exception {
    begin();
    audio = new AudioSupport(this);
  }

  @Before(value = "@T14", order = 10)
  public void beginRetention() throws Exception {
    beginAudio();
    retention = new RetentionSupport(this);
  }

  @Before(value = "@TD16", order = 10)
  public void beginConcurrency(io.cucumber.java.Scenario scenario) throws Exception {
    beginRetention();
    concurrency = new DeliveryConcurrencySupport(this);
    concurrency.childMode =
        scenario
            .getName()
            .equals("Startup discards queued delivery intent and permits a fresh tap");
  }

  void start() {
    if (concurrency != null) concurrency.seedAccess();
    if (concurrency != null && concurrency.childMode) {
      concurrency.startChild();
      return;
    }
    assertThat(active)
        .as("retained-job scenario is active before starting its application")
        .isTrue();
    if (context != null) return;
    Map<String, String> props =
        new LinkedHashMap<>(
            FunctionalTest.applicationSettings(
                root, telegram.baseUrl(), whisper.baseUrl(), ollama.baseUrl()));
    props.put("app.telegram.admin-user-id", Long.toString(admin));
    props.put("spring.main.banner-mode", "off");
    props.put("logging.level.root", "WARN");
    props.put("app.jobs.sweep-interval", retention == null ? "P1D" : "PT0.1S");
    // T12/T13 describe callbacks against runtime records, including active SENDING claims.
    // Install those fixtures after startup recovery; T14 explicitly exercises persisted startup.
    Path staged = root.resolve("runtime-job");
    if (retention == null && !persistedStartup && Files.exists(dir)) {
      try {
        Files.move(dir, staged);
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
    }
    // Initializer registers only boundary fixtures, leaving all delivery wiring real.
    var builder = new SpringApplicationBuilder(Video2PodcastApplication.class, Fixtures.class);
    if (retention != null) builder.sources(RetentionSupport.Scheduling.class);
    context =
        builder
            .initializers(c -> {
              c.getBeanFactory().registerSingleton("transcriptFixtureClock", clock);
              if (retention != null)
                c.getBeanFactory().registerSingleton("retentionSchedule", retention.schedule);
              ProcessRunner runner =
                  concurrency != null
                      ? concurrency::run
                      : retention != null
                          ? retention::run
                          : audio == null
                              ? (command, timeout, watchdog) -> {
                                throw new AssertionError(
                                    "Transcript tap invoked a media process: " + command);
                              }
                              : audio::run;
              c.getBeanFactory().registerSingleton("retainedFixtureProcesses", runner);
              c.getBeanFactory()
                  .registerSingleton(
                      "retainedFixtureResolver", (HostResolver) PipelineWorld::fixtureAddresses);
              c.getBeanFactory()
                  .registerSingleton(
                      "retainedFixtureConnector",
                      (UpstreamConnector)
                          (address, port, timeout) -> {
                            if (audio == null || audio.media == null)
                              throw new java.io.IOException("No media fixture");
                            java.net.Socket socket = new java.net.Socket();
                            socket.connect(
                                new java.net.InetSocketAddress("127.0.0.1", audio.media.port()),
                                (int) timeout.toMillis());
                            return socket;
                          });
            })
            .run(
                props.entrySet().stream()
                    .map(e -> "--" + e.getKey() + "=" + e.getValue())
                    .toArray(String[]::new));
    if (retention == null && !persistedStartup && Files.exists(staged)) {
      try {
        Files.move(staged, dir);
      } catch (java.io.IOException e) {
        throw new IllegalStateException(e);
      }
    }
    if (retention == null || !retention.restarting) {
      for (long id : allowed) bot().consume(Updates.privateMessage(admin, "/allow " + id));
      events.clear();
      telegram.resetRequests();
    }
  }

  TelegramBot bot() {
    return context.getBean(TelegramBot.class);
  }

  void write(ObjectNode job) throws Exception {
    Files.writeString(dir.resolve("job.json"), PipelineWorld.JSON.writeValueAsString(job));
  }

  ObjectNode job() throws Exception {
    return (ObjectNode) PipelineWorld.JSON.readTree(Files.readAllBytes(dir.resolve("job.json")));
  }

  ObjectNode file(String kind) throws Exception {
    return (ObjectNode) job().path("files").path(kind);
  }

  void change(java.util.function.Consumer<ObjectNode> edit) throws Exception {
    ObjectNode j = job();
    edit.accept(j);
    write(j);
  }

  Map<String, byte[]> snapshot() throws Exception {
    Map<String, byte[]> result = new TreeMap<>();
    if (Files.exists(dir))
      try (var paths = Files.walk(dir)) {
        for (Path p : paths.filter(Files::isRegularFile).toList())
          result.put(dir.relativize(p).toString(), Files.readAllBytes(p));
      }
    return result;
  }

  void unchanged() throws Exception {
    sameFiles(before, snapshot());
  }

  static void sameFiles(Map<String, byte[]> expected, Map<String, byte[]> actual) {
    assertThat(actual.keySet()).isEqualTo(expected.keySet());
    expected.forEach((name, bytes) -> assertThat(actual.get(name)).as(name).containsExactly(bytes));
  }

  void tap(String data, long sender, int message, long chat, String type) throws Exception {
    start();
    before.clear();
    before.putAll(snapshot());
    tapStart = events.size();
    lastCallback = "transcript-tap-" + callbackIds.incrementAndGet();
    ObjectNode node = PipelineWorld.JSON.createObjectNode();
    node.put("update_id", callbackIds.get());
    ObjectNode callback = node.putObject("callback_query");
    callback.put("id", lastCallback).put("chat_instance", "1").put("data", data);
    callback.putObject("from").put("id", sender).put("is_bot", false).put("first_name", "Tester");
    callback
        .putObject("message")
        .put("message_id", message)
        .put("date", 1700000000)
        .putObject("chat")
        .put("id", chat)
        .put("type", type);
    Update update = PipelineWorld.JSON.treeToValue(node, Update.class);
    if (retention != null)
      retention.uploadMethod = data.startsWith("audio:") ? "sendaudio" : "senddocument";
    if (concurrency != null) {
      concurrency.tap(update);
      return;
    }
    boolean awaitFirstUpload = hold && releaseUpload.getCount() != 0 && pending.isEmpty();
    Future<?> task = updates.submit(() -> bot().consume(update));
    pending.add(task);
    if (awaitFirstUpload) {
      assertThat(uploadReceived.await(WAIT.toMillis(), TimeUnit.MILLISECONDS))
          .as("upload reached held HTTP response")
          .isTrue();
    } else task.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    if (audio != null) audio.afterTap(data);
    if (!hold
        && data.startsWith("transcript:")
        && tapCalls().stream()
            .anyMatch(c ->
                c.method().equals("answercallbackquery")
                    && c.json().path("text").asText().equals("Sending transcript…")))
      awaitTranscript();
  }

  void finishUpload() throws Exception {
    if (concurrency != null) {
      concurrency.releaseHeldUploads();
      return;
    }
    releaseUpload.countDown();
    for (Future<?> task : pending) task.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
    if (retention != null) retention.awaitUpload();
    else if (audio != null) audio.awaitDelivery();
    else awaitTranscript();
  }

  void awaitTranscript() {
    PipelineWorld.until(() -> {
      try {
        String state = file("TRANSCRIPT").path("state").asText();
        assertThat(state).isIn("SENT", "AVAILABLE");
        if (state.equals("AVAILABLE"))
          assertThat(calls("sendMessage"))
              .anySatisfy(c ->
                  assertThat(c.json().path("text").asText())
                      .isEqualTo("Could not send the transcript. Tap the button to try again."));
        else if (job().hasNonNull("summaryMessageId"))
          assertThat(calls("editMessageReplyMarkup")).hasSizeGreaterThanOrEqualTo(2);
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  List<Call> calls(String method) {
    return events.stream().filter(c -> c.method.equals(method.toLowerCase(Locale.ROOT))).toList();
  }

  List<Call> tapCalls() {
    List<Call> snapshot = List.copyOf(events);
    return snapshot.subList(tapStart, snapshot.size());
  }

  void refusal(String text) {
    assertThat(tapCalls())
        .singleElement()
        .satisfies(c -> {
          assertThat(c.method).isEqualTo("answercallbackquery");
          assertThat(c.json().path("text").asText()).isEqualTo(text);
          assertThat(c.json().path("callback_query_id").asText()).isEqualTo(lastCallback);
        });
  }

  void state(String expected, boolean sent) throws Exception {
    JsonNode f = file("TRANSCRIPT");
    assertThat(f.path("state").asText()).isEqualTo(expected);
    assertThat(f.path("sentAt").isMissingNode() || f.path("sentAt").isNull()).isEqualTo(!sent);
    if (sent) {
      Instant at = Instant.parse(f.path("sentAt").asText());
      assertThat(at).isEqualTo(clock.instant());
      if (uploadSuccess != null) assertThat(at).isAfterOrEqualTo(uploadSuccess);
    }
  }

  void noModels() {
    // Startup reachability GETs are expected; delivery must never invoke a model operation.
    assertThat(whisper.getAllServeEvents())
        .allSatisfy(e -> {
          assertThat(e.getRequest().getMethod().getName()).isEqualTo("GET");
          assertThat(e.getRequest().getUrl()).isEqualTo("/");
        });
    assertThat(ollama.getAllServeEvents())
        .allSatisfy(e -> {
          assertThat(e.getRequest().getMethod().getName()).isEqualTo("GET");
          assertThat(e.getRequest().getUrl()).isEqualTo("/api/version");
        });
  }

  JsonNode keyboard(Call call) {
    return call.json().path("reply_markup").path("inline_keyboard");
  }

  void labels(Call call, String audio, String transcript) {
    JsonNode rows = keyboard(call);
    assertThat(rows.size()).isEqualTo(1);
    assertThat(rows.get(0).size()).isEqualTo(2);
    assertThat(rows.get(0).get(0).path("text").asText()).isEqualTo(audio);
    assertThat(rows.get(0).get(1).path("text").asText()).isEqualTo(transcript);
    for (int i = 0; i < 2; i++) {
      String data = rows.get(0).get(i).path("callback_data").asText();
      assertThat(data).isEqualTo((i == 0 ? "audio:" : "transcript:") + JOB);
      assertThat(data.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(64);
    }
  }

  void multipart(String filename, long chat) {
    Request r = calls("sendDocument").getLast().request;
    assertThat(r.isMultipart()).isTrue();
    assertThat(r.getPart("chat_id").getBody().asString()).isEqualTo(Long.toString(chat));
    // Telegram's Java client uses a document=attach://<part-name> reference.
    String reference = r.getPart("document").getBody().asString();
    assertThat(reference).startsWith("attach://");
    var document = r.getPart(reference.substring("attach://".length()));
    assertThat(document).as("document attachment %s", reference).isNotNull();
    assertThat(document.getHeader("Content-Disposition").firstValue())
        .contains("filename=\"" + filename + "\"");
    assertThat(document.getBody().asBytes()).containsExactly(transcriptBytes);
    assertThat(r.getPart("caption")).isNull();
  }

  @After(value = "@T12 or @T13 or @T14 or @TD16", order = 100)
  public void close() {
    active = false;
    if (concurrency != null) concurrency.close();
    releaseUpload.countDown();
    if (retention != null) retention.releaseDownload.countDown();
    if (audio != null) audio.releaseWhisper.countDown();
    updates.shutdown();
    try {
      if (!updates.awaitTermination(20, TimeUnit.SECONDS)) updates.shutdownNow();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      updates.shutdownNow();
    }
    if (context != null) {
      // The test scheduler waits on a fixture permit, which must not delay Spring shutdown.
      if (retention != null) retention.schedule.shutdown();
      context.close();
      context = null;
    }
    if (audio != null) audio.close();
    for (WireMockServer server : Arrays.asList(telegram, whisper, ollama))
      if (server != null) server.stop();
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {
    @Bean
    @Primary
    HostResolver retainedResolver(
        @org.springframework.beans.factory.annotation.Qualifier("retainedFixtureResolver")
            HostResolver resolver) {
      return resolver;
    }

    @Bean
    @Primary
    UpstreamConnector retainedConnector(
        @org.springframework.beans.factory.annotation.Qualifier("retainedFixtureConnector")
            UpstreamConnector connector) {
      return connector;
    }

    @Bean
    @Primary
    Clock transcriptClock(
        @org.springframework.beans.factory.annotation.Qualifier("transcriptFixtureClock")
            Clock transcriptFixtureClock) {
      return transcriptFixtureClock;
    }

    @Bean
    @Primary
    ProcessRunner retainedProcesses(
        @org.springframework.beans.factory.annotation.Qualifier("retainedFixtureProcesses")
            ProcessRunner runner) {
      return runner;
    }
  }

  record Call(String method, Request request, JsonNode persisted) {
    JsonNode json() {
      return PipelineWorld.json(request.getBodyAsString());
    }
  }

  class Boundary implements ResponseDefinitionTransformerV2 {
    public String getName() {
      return "transcript-boundary";
    }

    public boolean applyGlobally() {
      return true;
    }

    public ResponseDefinition transform(ServeEvent serve) {
      Request request = serve.getRequest();
      String method =
          request
              .getUrl()
              .substring(request.getUrl().lastIndexOf('/') + 1)
              .toLowerCase(Locale.ROOT);
      JsonNode persisted;
      try {
        persisted = job();
      } catch (Exception e) {
        persisted = null;
      }
      events.add(new Call(method, request, persisted));
      if (concurrency != null) return concurrency.response(request, method);
      if (method.equals(
          retention != null
              ? retention.uploadMethod
              : audio == null ? "senddocument" : "sendaudio")) {
        int attempt = uploads.incrementAndGet();
        uploadReceived.countDown();
        if (hold)
          try {
            if (!releaseUpload.await(WAIT.toMillis(), TimeUnit.MILLISECONDS))
              throw new AssertionError("Held upload was never released");
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
          }
        if (drop) return aResponse().withFault(Fault.EMPTY_RESPONSE).build();
        if (attempt == rejectUpload) return rejected();
        // Mark the success boundary with application time, distinct from claim time.
        if (audio == null) clock.now = clock.instant().plusSeconds(1);
        uploadSuccess = clock.instant();
      }
      if (retention != null
          && method.equals("editmessagereplymarkup")
          && PipelineWorld.json(request.getBodyAsString()).path("message_id").asInt()
              == retention.rejectMessage) return rejected();
      if (method.equals("answercallbackquery") && rejectAnswer) return rejected();
      if (method.equals("editmessagereplymarkup") && edits.incrementAndGet() == rejectEdit)
        return rejected();
      if (method.equals("answercallbackquery"))
        return aResponse()
            .withHeader("Content-Type", "application/json")
            .withBody("{\"ok\":true,\"result\":true}")
            .build();
      return aResponse()
          .withHeader("Content-Type", "application/json")
          .withBody(FunctionalTest.MESSAGE_OK)
          .build();
    }

    ResponseDefinition rejected() {
      return aResponse()
          .withStatus(400)
          .withHeader("Content-Type", "application/json")
          .withBody(
              "{\"ok\":false,\"error_code\":400,\"description\":\"transport diagnostic /private/jobs/secret\"}")
          .build();
    }
  }
}
