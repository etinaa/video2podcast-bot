package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.cucumber.java.en.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** TD17 observable Telegram, process, upstream HTTP and file assertions. */
public class BoundedDownloadSteps {
  final PipelineWorld w;

  public BoundedDownloadSteps(PipelineWorld w) {
    this.w = w;
  }

  BoundedDownloadSupport support() {
    if (w.bounded == null) w.bounded = new BoundedDownloadSupport(w);
    return w.bounded;
  }

  BoundedMediaServer media() throws Exception {
    if (support().media == null) support().media = new BoundedMediaServer(w);
    return support().media;
  }

  List<List<String>> acquisitions() {
    return w.commands.stream()
        .filter(c -> c.getFirst().equals("yt-dlp") && c.getLast().equals(w.lastUrl))
        .toList();
  }

  List<String> command() {
    w.finishOne();
    assertThat(acquisitions()).hasSize(1);
    return acquisitions().getFirst();
  }

  @Given("^(MAX_DOWNLOAD_SIZE|DOWNLOAD_TIMEOUT) is \"([^\"]+)\"$")
  public void configuration(String key, String value) {
    w.prop(
        "app.jobs." + (key.equals("MAX_DOWNLOAD_SIZE") ? "max-download-size" : "download-timeout"),
        value);
  }

  @Given("MAX_DOWNLOAD_SIZE is not overridden")
  public void defaults() {
    assertThat(w.properties).doesNotContainKey("app.jobs.max-download-size");
  }

  @Given("a stale METADATA_TIMEOUT environment value is {string}")
  public void stale(String value) {
    assertThat(w.context).isNull();
    w.environment.put("METADATA_TIMEOUT", value);
  }

  @Given("the single yt-dlp mock reports a deadline expiry before printing metadata")
  public void deadline() {
    w.fake = true;
    w.failStage = "acquisition";
    w.timeout = true;
  }

  @Given("the single yt-dlp mock exits with code 1 and stderr {string}")
  public void failure(String stderr) {
    w.fake = true;
    w.failStage = "acquisition";
    w.stderr = stderr;
  }

  @Given("^the single yt-dlp mock exits with code 0 and metadata (.+) without a completed source$")
  public void metadata(String json) {
    w.fake = true;
    w.metadata = json;
    w.missing = "no files";
  }

  @Given(
      "the single yt-dlp mock prints metadata with title {string} and duration {double} seconds and skips media with exit code 0")
  public void skip(String title, double seconds) {
    metadata(PipelineWorld.stringify(Map.of("title", title, "duration", seconds)));
  }

  @Given(
      "the single yt-dlp mock reports an exact source size of {long} bytes and a max-filesize refusal with exit code 0")
  public void known(long bytes) {
    support().exactRefusal = bytes;
  }

  @Given(
      "^the single yt-dlp mock writes one completed source of (\\d+) bytes with valid 300 second metadata(?: immediately before exit)?$")
  public void completed(long bytes) {
    support().sourceBytes = bytes;
  }

  @Given(
      "^the single yt-dlp mock prints valid 300 second metadata and exits with code 0 leaving (.+) without a size-refusal marker$")
  public void files(String files) {
    support().files = files;
  }

  @Given("^the local media page exposes (.+) with a separately observable media payload URL$")
  public void ineligible(String metadata) throws Exception {
    media().ineligible(metadata);
  }

  @Given("the local media page offers only combined video with sound with exact size {long} bytes")
  public void knownVideo(long bytes) throws Exception {
    media().known(bytes);
  }

  @Given("^the local media page offers a finite 300 second (.+) with no exact total size$")
  public void unknown(String source) throws Exception {
    media().unknown(source, 300, 4194304);
  }

  @Given(
      "its media HTTP mock sends more than {long} source bytes and holds the remaining response open")
  public void hold(long limit) throws Exception {
    assertThat(limit).isEqualTo(1048576);
    media().holdPayload = true;
  }

  @Given(
      "the local media page offers a finite 30 second audio recording of {long} bytes without an exact total size")
  public void small(long bytes) throws Exception {
    media().unknown("audio-only chunked HTTP recording", 30, bytes);
  }

  @Given("the local media page estimates {long} bytes for a finite 300 second fragmented source")
  public void underestimate(long bytes) throws Exception {
    assertThat(bytes).isEqualTo(524288);
    media().unknown("fragmented HLS recording", 300, 4194304);
    // HLS bandwidth is an estimate, not an exact byte length.
    var data = support().media.assets.remove("/finite.m3u8");
    support().media.assets.put("/segments.m3u8", data);
    support()
        .media
        .assets
        .put(
            "/finite.m3u8",
            new BoundedMediaServer.Asset(
                ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=13981,CODECS=\"mp4a.40.2\"\nhttp://media.example/segments.m3u8\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "application/vnd.apple.mpegurl",
                false));
  }

  @Then("the yt-dlp mock records exactly one invocation for this submission")
  public void one() {
    command();
  }

  @Then("that invocation enables downloading and prints title and duration metadata")
  public void downloading() {
    var c = command();
    assertThat(c)
        .contains("--no-simulate", "--no-quiet", "--no-progress")
        .doesNotContain("--skip-download");
    assertThat(c).containsSubsequence("--print", "playlist:v2p-playlist %(.{_type})j");
    assertThat(c.get(c.indexOf("--print") + 1))
        .startsWith("pre_process:v2p-meta ")
        .contains("title", "duration");
  }

  @Then("that invocation uses the guarded egress proxy")
  public void proxy() {
    assertThat(command().get(command().indexOf("--proxy") + 1)).startsWith("http://egress:");
  }

  @Then(
      "that invocation uses the guarded egress proxy and the existing protocol-restricted audio format preference")
  public void guardedFormat() {
    proxy();
    new MediaAssertionSteps(w).formatSelector("bestaudio[ext=m4a]/bestaudio/best");
  }

  @Then("that invocation records {string}")
  public void argument(String flag) {
    assertThat(command()).contains(flag);
  }

  @Then("that invocation contains a pre-download duration guard for {string}")
  public void guard(String duration) {
    var c = command();
    assertThat(c)
        .containsSubsequence(
            "--match-filters",
            "!is_live & duration>0 & duration<="
                + Duration.parse(duration).toSeconds()
                + " & !playlist_index");
  }

  @Then(
      "that invocation contains pre-download guards for live streams, positive available duration and playlist entries")
  public void eligibility() {
    var c = command();
    assertThat(c.get(c.indexOf("--match-filters") + 1))
        .contains("!is_live", "duration>0", "!playlist_index");
  }

  @Then("the yt-dlp mock records a maximum file size of {long} bytes in its only invocation")
  public void maxSize(long bytes) {
    assertThat(command()).containsSubsequence("--max-filesize", Long.toString(bytes));
  }

  @Then(
      "the single yt-dlp invocation prints tagged valid metadata and stdout line {string} without a completed source file")
  public void evidence(String line) {
    command();
    assertThat(support().lastResult.stdout()).startsWith("v2p-meta {").contains(line);
    assertThat(w.dirs()).isEmpty();
  }

  @Then("the yt-dlp mock records exactly one invocation with deadline {string} for this submission")
  public void oneDeadline(String duration) {
    var c = command();
    assertThat(w.processTimeouts.get(w.commands.indexOf(c))).isEqualTo(Duration.parse(duration));
  }

  public void success() {
    assertThat(w.finishOne().text()).isEqualTo("Done.");
    assertThat(w.calls("sendMessage"))
        .anyMatch(e -> e.nanos() >= w.lastUpdateNanos && e.text().startsWith("Queued:"));
    new PipelineAssertionSteps(w).buttons("Download audio", "Download transcript");
  }

  @Then("this submission's job.json records title {string} and durationSeconds {long}")
  public void persisted(String title, long duration) {
    assertThat(w.record().path("title").asText()).isEqualTo(title);
    assertThat(w.record().path("durationSeconds").asLong()).isEqualTo(duration);
  }

  @Then("exactly one completed source file exists for this submission")
  public void source() throws Exception {
    w.finishOne();
    try (var paths = Files.list(w.publishedDir())) {
      assertThat(paths.filter(p -> p.getFileName().toString().startsWith("source.")).toList())
          .hasSize(1);
    }
  }

  @Then("no working directory for the oversized submission remains")
  public void cleanup() {
    w.finishOne();
    assertThat(w.dirs()).allMatch(p -> p.equals(support().retainedDir));
    if (support().media != null && support().media.holdPayload) support().media.assertHeld();
  }

  @Then("this submission produces no ffmpeg, Whisper inference or Ollama chat request")
  public void noDownstream() {
    w.finishOne();
    assertThat(w.commands).noneMatch(c -> c.getFirst().equals("ffmpeg"));
    assertThat(w.service("whisper")).isEmpty();
    assertThat(w.service("ollama")).isEmpty();
  }

  public void noSummary() {
    w.finishOne();
    assertThat(w.summaries()).isEmpty();
  }

  @Then(
      "this size failure offers no retry button and creates no deferred entry for this submission")
  public void terminal() {
    w.finishOne();
    support().noDeferredForSubmission();
    assertThat(w.calls("sendMessage").stream().filter(e -> e.nanos() >= w.lastUpdateNanos))
        .noneMatch(e -> e.json().has("reply_markup"));
  }

  @Then("the Telegram reply contains neither the actual size {string} nor raw yt-dlp output")
  public void safe(String number) {
    assertThat(w.calls("sendMessage").stream().map(PipelineWorld.Event::text))
        .noneMatch(s -> s.contains(number) || s.contains("[download]") || s.contains("v2p-meta"));
  }

  @Then("the local media HTTP mock receives no request for the media payload")
  public void noPayloadRequest() throws Exception {
    w.finishOne();
    assertThat(media().requests).noneMatch(s -> s.endsWith(" " + support().media.payload));
  }

  @Then("the local media HTTP mock has sent no media payload bytes for this submission")
  public void noPayloadBytes() throws Exception {
    w.finishOne();
    assertThat(media().payloadBytes.get()).isZero();
  }

  @Then("the bot replies with {string} while the remaining media response is still held")
  public void stoppedHeld(String reply) {
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(() -> {
          assertThat(w.calls("sendMessage").stream().map(PipelineWorld.Event::text))
              .contains(reply);
        });
    support().media.assertHeld();
  }

  @Then("that refusal arrives before the configured download deadline")
  public void beforeDeadline() {
    var reply =
        w.calls("sendMessage").stream()
            .filter(e -> e.text().equals("The video file is larger than 1 MB."))
            .findFirst()
            .orElseThrow();
    assertThat(reply.nanos() - w.lastUpdateNanos).isLessThan(Duration.ofSeconds(20).toNanos());
  }

  @Then("the downloader process and its children have stopped")
  public void stopped() {
    w.finishOne();
    assertThat(w.toolProcesses)
        .as("observed actual downloader processes during watchdog polling")
        .isNotEmpty();
    PipelineWorld.until(() -> assertThat(w.toolProcesses).noneMatch(ProcessHandle::isAlive));
  }

  public void retained() throws Exception {
    support().seedRetained();
  }

  public void secondUser() {
    assertThat(w.user).isEqualTo(202);
  }

  public void snapshots() throws Exception {
    support().snapshot();
  }

  @Given("an unrelated deferred entry has been recorded")
  public void deferred() throws Exception {
    support().seedDeferred();
  }

  @Given(
      "user 202's first download writes source partial and fragment files whose total exceeds {long} bytes while the process is still running")
  public void growth(long limit) {
    assertThat(limit).isEqualTo(1048576);
    support().growing = true;
  }

  public void sendSecond(String url) {
    w.send(url);
  }

  @Then("user 202 receives {string}")
  public void secondReply(String reply) {
    w.finishOne();
    assertThat(w.calls("sendMessage"))
        .anyMatch(e -> e.text().equals(reply) && e.json().path("chat_id").asLong() == 202);
  }

  public void unchanged() throws Exception {
    for (var entry : support().retained.entrySet())
      assertThat(Files.readAllBytes(entry.getKey())).isEqualTo(entry.getValue());
  }

  @Then("the unrelated deferred entry matches its snapshot")
  public void unchangedDeferred() throws Exception {
    assertThat(Files.readAllBytes(w.root.resolve("deferred-jobs.json")))
        .isEqualTo(support().deferredBefore);
  }

  @When("user 202 sends {string} in a private chat with successful small-source mocks")
  public void following(String url) {
    support().growing = false;
    w.send(url);
  }

  @Then("the following submission receives a successful summary")
  public void followingSummary() {
    success();
  }

  @Then(
      "after a deferred retry interval the yt-dlp mock records no further invocation for {string}")
  public void noRetry(String url) throws Exception {
    long count =
        w.commands.stream()
            .filter(c -> c.getFirst().equals("yt-dlp") && c.getLast().equals(url))
            .count();
    w.clock.now = w.clock.instant().plus(Duration.ofHours(2));
    support().schedule.pass("retryAll", Duration.ofHours(2));
    assertThat(count).isOne();
    assertThat(
            w.commands.stream()
                .filter(c -> c.getFirst().equals("yt-dlp") && c.getLast().equals(url))
                .count())
        .isEqualTo(count);
  }
}
