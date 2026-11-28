package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.cucumber.java.en.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** TD16 scenarios drive Telegram updates and inspect external requests and durable files. */
public class DeliveryConcurrencySteps {
  final TranscriptWorld w;

  public DeliveryConcurrencySteps(TranscriptWorld world) {
    w = world;
  }

  DeliveryConcurrencySupport c() {
    return w.concurrency;
  }

  @Given("both delivery slots are occupied by held uploads for other published jobs")
  public void occupied() throws Exception {
    if (w.retention == null) w.retention = new RetentionSupport(w);
    if (w.concurrency == null) w.concurrency = new DeliveryConcurrencySupport(w);
    c().occupy();
  }

  @Given("no video job is running or waiting")
  public void noVideos() {
    assertThat(
            c().submittedUpdates.stream()
                .filter(u -> u.getMessage() != null)
                .map(u -> u.getMessage().getText())
                .filter(t -> t != null && t.startsWith("http")))
        .isEmpty();
  }

  @Given("the Telegram mock holds every audio and document upload response independently")
  public void holdAll() {
    c().holdEveryUpload = true;
  }

  @Given("user {long} has tapped {string} on private message {int} in chat {long}")
  @When("user {long} taps {string} on private message {int} in chat {long}")
  public void tap(long user, String data, int message, long chat) throws Exception {
    w.tap(data, user, message, chat, "private");
  }

  @Given("the Telegram mock has received the audio upload for chat {long} and holds its response")
  public void heldAudio(long chat) {
    c().assertHeld("audio", chat);
  }

  @Given(
      "the Telegram mock has received the document upload for chat {long} and holds its response")
  public void heldDocument(long chat) {
    c().assertHeld("document", chat);
  }

  @Given("the Telegram mock has received both uploads and holds their responses")
  @Then("the Telegram mock receives both uploads before either response is released")
  public void heldBoth() {
    c().assertHeld("audio", 101);
    c().assertHeld("document", 101);
  }

  @Then("the Telegram mock receives both uploads")
  public void both() {
    heldBoth();
  }

  @When("the Telegram mock releases only the successful {word} upload response for chat {long}")
  public void release(String kind, long chat) {
    c().resolve(kind, chat, true);
  }

  @When(
      "^the Telegram mock resolves the (audio|document) upload for chat 101 with (success|HTTP 400)$")
  public void resolve(String kind, String outcome) {
    int before = c().appliedEdits.size();
    c().resolve(kind, 101, outcome.equals("success"));
    // Establish completion order by observing the corresponding externally visible final edit.
    PipelineWorld.until(() ->
        assertThat(c().appliedEdits.stream().skip(before).toList())
            .anySatisfy(edit ->
                assertThat(edit.json().toString())
                    .contains(
                        outcome.equals("success")
                            ? (kind.equals("audio") ? "Audio sent" : "Transcript sent")
                            : (kind.equals("audio") ? "Download audio" : "Download transcript"))));
  }

  @When("the Telegram mock releases both successful upload responses")
  public void releaseBoth() {
    c().releaseHeldUploads();
  }

  @When("the Telegram mock releases the successful uploads occupying both delivery slots")
  public void releaseOccupants() {
    for (long chat : c().occupyingChats)
      c().resolve(chat == 505 ? "audio" : "document", chat, true);
    w.audio.queued = false;
    // The update stream has already accepted all preceding taps; observe queued work resolving.
    PipelineWorld.until(() -> {
      try {
        assertThat(w.job().path("files").findValuesAsText("state")).doesNotContain("SENDING");
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }

  @Given(
      "published unexpired jobs {string}, {string} and {string} exist for allowed users 202, 303 and 404 with summary messages 702, 703 and 704 in their private chats")
  public void jobs(String second, String third, String fourth) throws Exception {
    c().cloneJob(second, 202, 702);
    c().cloneJob(third, 303, 703);
    c().cloneJob(fourth, 404, 704);
  }

  @Then(
      "both later taps are answered with their normal progress text while the first two responses remain held")
  public void laterAnswers() {
    c().assertHeld("audio", 101);
    c().assertHeld("document", 202);
    assertThat(
            w.calls("answerCallbackQuery").stream()
                .map(x -> x.json().path("text").asText())
                .toList())
        .containsExactly(
            "Preparing audio…", "Sending transcript…", "Preparing audio…", "Sending transcript…");
  }

  @Then("both waiting entries in their job.json files are SENDING with null sentAt")
  public void waitingStates() {
    c().state(DeliveryConcurrencySupport.THIRD, "AUDIO", "SENDING");
    c().state(DeliveryConcurrencySupport.FOURTH, "TRANSCRIPT", "SENDING");
  }

  @Then(
      "no audio preparation output or upload for chats 303 and 404 occurs while both slots remain held")
  public void noWaitingWork() {
    c().remainsAbsent(() -> {
      for (long chat : List.of(303L, 404L)) noUploadNow(chat);
      assertThat(
              w.root.resolve("work").resolve(DeliveryConcurrencySupport.THIRD).resolve("out.m4a"))
          .doesNotExist();
      assertThat(w.audio.encodes).isEmpty();
    });
  }

  @Then("the Telegram mock receives the audio upload for chat {long} and holds its response")
  public void nextAudio(long chat) {
    c().assertHeld("audio", chat);
  }

  @Then("the Telegram mock receives the document upload for chat {long}")
  public void nextDocument(long chat) {
    c().upload("document", chat);
  }

  @Then("the Telegram mock receives no upload for chat {long} while chats 202 and 303 remain held")
  public void noOvertake(long chat) {
    c().assertHeld("document", 202);
    c().assertHeld("audio", 303);
    c().remainsAbsent(() -> noUploadNow(chat));
  }

  @Then("the Telegram mock receives no upload for chat {long} while both slots remain occupied")
  public void noSaturatedUpload(long chat) {
    for (long id : c().occupyingChats) c().assertHeld(id == 505 ? "audio" : "document", id);
    c().remainsAbsent(() -> noUploadNow(chat));
  }

  @Then("the Telegram mock receives no upload for chat {long}")
  @Given("the Telegram mock has received no upload for chat {long}")
  public void noUpload(long chat) {
    c().remainsAbsent(() -> noUploadNow(chat));
  }

  void noUploadNow(long chat) {
    assertThat(c().callsFor("sendAudio", chat)).isEmpty();
    assertThat(c().callsFor("sendDocument", chat)).isEmpty();
  }

  @Then("the Telegram mock receives exactly one successful {word} for chat {long}")
  public void exactlyOne(String method, long chat) {
    successful(method, chat);
  }

  @Then("the Telegram mock receives one successful sendDocument for chat {long}")
  public void documentSuccess(long chat) {
    successful("sendDocument", chat);
  }

  void successful(String method, long chat) {
    PipelineWorld.until(() -> {
      assertThat(c().callsFor(method, chat)).hasSize(1);
      assertThat(
              w.telegram.getAllServeEvents().stream()
                  .filter(
                      e -> e.getRequest().getUrl().endsWith("/" + method.toLowerCase(Locale.ROOT)))
                  .filter(e -> DeliveryConcurrencySupport.chat(e.getRequest()) == chat)
                  .toList())
          .singleElement()
          .satisfies(e -> assertThat(e.getResponse().getStatus()).isEqualTo(200));
    });
  }

  @Then(
      "the second tap produces only answerCallbackQuery with {string} before the held upload response is released")
  public void duplicate(String answer) {
    c().assertAnyHeld();
    w.refusal(answer);
  }

  @Then("job.json records both AUDIO and TRANSCRIPT entries as {string} with null sentAt")
  public void bothState(String state) {
    for (String kind : List.of("AUDIO", "TRANSCRIPT")) c().state(TranscriptWorld.JOB, kind, state);
  }

  @Then("job.json records both AUDIO and TRANSCRIPT entries as {string} with nonnull sentAt")
  public void bothSent(String state) {
    bothState(state);
  }

  @Then("the AUDIO expiresAt in job.json remains {string}")
  public void originalExpiry(String expiry) throws Exception {
    assertThat(w.file("AUDIO").path("expiresAt").asText()).isEqualTo(expiry);
  }

  @Then("the uploaded bytes form a nonempty M4A with an AAC audio stream and no video stream")
  public void media() throws Exception {
    new AudioAssertionSteps(w).media(false);
  }

  @Then(
      "the Telegram mock receives one successful sendAudio before the Whisper response is released")
  public void duringWhisper() {
    new AudioAssertionSteps(w).held();
    if (c() == null) PipelineWorld.until(() -> new AudioAssertionSteps(w).success());
    else successful("sendAudio", 101);
  }

  @Then("the summary keyboard shows {string} and {string} before the document response is released")
  public void failedAudio(String audio, String transcript) {
    c().assertHeld("document", 101);
    c().labels(audio, transcript);
  }

  @Then(
      "after each sent label first appears no later edit for message 701 replaces it with a download or progress label")
  @Then(
      "after the sent label first appears no later edit for message 701 replaces it with a download or progress label")
  public void monotonic() {
    c().remainsAbsent(() -> {
      boolean audio = false, transcript = false;
      for (var edit : c().appliedEdits) {
        if (edit.json().path("message_id").asInt() != 701) continue;
        JsonNode row = w.keyboard(edit).path(0);
        String a = row.path(0).path("text").asText(), t = row.path(1).path("text").asText();
        if (audio) assertThat(a).isEqualTo("Audio sent");
        if (transcript) assertThat(t).isEqualTo("Transcript sent");
        audio |= a.equals("Audio sent");
        transcript |= t.equals("Transcript sent");
      }
    });
  }

  @Given("the Telegram mock will hold the next reply-markup edit response for message {int}")
  public void holdEdit(int message) {
    c().heldEditMessage = message;
    c().holdNextEdit = true;
  }

  @Then(
      "the Telegram mock receives the reply-markup edit with {string} and {string} and holds its response")
  public void heldEdit(String audio, String transcript) {
    DeliveryConcurrencySupport.awaitLatch(c().editArrived, "keyboard edit arrived");
    assertThat(c().editHeld()).isTrue();
    w.labels(w.calls("editMessageReplyMarkup").getLast(), audio, transcript);
  }

  @Then(
      "no second reply-markup request for message {int} arrives while the earlier edit response remains held")
  public void noLaterEdit(int message) {
    c().state(TranscriptWorld.JOB, "TRANSCRIPT", "SENT");
    c().remainsAbsent(() -> {
      assertThat(c().editHeld()).isTrue();
      assertThat(
              w.calls("editMessageReplyMarkup").stream()
                  .filter(e -> e.json().path("message_id").asInt() == message)
                  .count())
          .isEqualTo(c().heldEditIndex);
    });
  }

  @When("the Telegram mock releases the successful reply-markup edit response for message {int}")
  public void releaseEdit(int message) throws Exception {
    assertThat(message).isEqualTo(c().heldEditMessage);
    c().releaseEdit.countDown();
    if (c().scheduled != null) c().scheduled.get(15, TimeUnit.SECONDS);
  }

  @Given(
      "the Telegram mock rejects the next progress reply-markup edit for message {int} with HTTP {int} and a Bot API error response")
  public void rejectEdit(int message, int status) {
    assertThat(status).isEqualTo(400);
    c().rejectNextEditMessage = message;
  }

  @When(
      "the Telegram mock rejects one occupying upload with HTTP {int} and keeps the other upload held")
  public void failOccupant(int status) {
    assertThat(status).isEqualTo(400);
    c().resolve("audio", 505, false);
    c().assertHeld("document", 606);
  }

  @Then(
      "the Telegram mock receives one successful sendDocument for chat 101 before the other held response is released")
  public void advancesAfterFailure() {
    c().assertHeld("document", 606);
    successful("sendDocument", 101);
  }

  @Then("the rejected file is AVAILABLE with null sentAt in its job.json")
  public void released() {
    c().state(DeliveryConcurrencySupport.SECOND, "AUDIO", "AVAILABLE");
  }

  @Then("the Telegram mock receives the existing {word} failure notification exactly once")
  public void failureMessage(String kind) {
    String text =
        "Could not send the " + kind.toLowerCase(Locale.ROOT) + ". Tap the button to try again.";
    PipelineWorld.until(() ->
        assertThat(
                c().callsFor("sendMessage", 101).stream()
                    .filter(e -> e.json().path("text").asText().equals(text))
                    .toList())
            .hasSize(1));
  }

  @Given("job.json is preloaded with {word} state {string} and {word} state {string}")
  public void terminal(String terminal, String state, String sending, String sendingState)
      throws Exception {
    w.retention.state(terminal, state, state.equals("SENT") ? "2026-11-28T11:59:00Z" : null);
    w.retention.state(sending, sendingState, null);
  }

  @Then("the {word} entry and its timestamps are unchanged")
  public void kept(String kind) throws Exception {
    JsonNode before = PipelineWorld.JSON.readTree(w.retention.restartBefore.get("job.json"));
    assertThat(w.file(kind)).isEqualTo(before.path("files").path(kind));
  }

  @Given(
      "another published unexpired job {string} exists on disk for user {long} with summary message id {int} and both entries SENDING")
  public void anotherSending(String id, long user, int message) throws Exception {
    c().cloneJob(id, user, message);
    Path path = w.root.resolve("work").resolve(id).resolve("job.json");
    ObjectNode job = (ObjectNode) PipelineWorld.JSON.readTree(Files.readAllBytes(path));
    for (String kind : List.of("AUDIO", "TRANSCRIPT"))
      ((ObjectNode) job.path("files").path(kind)).put("state", "SENDING").remove("sentAt");
    Files.writeString(path, PipelineWorld.stringify(job));
  }

  @Given(
      "the Telegram mock rejects reply-markup edits for message {int} with HTTP {int} and a Bot API error response")
  public void rejectRecovery(int message, int status) {
    assertThat(status).isEqualTo(400);
    w.retention.rejectMessage = message;
  }

  @Then(
      "both job.json files record both file entries AVAILABLE with their original expiry deadlines")
  public void recoveredBoth() throws Exception {
    for (String id : List.of(TranscriptWorld.JOB, DeliveryConcurrencySupport.SECOND)) {
      for (String kind : List.of("AUDIO", "TRANSCRIPT")) c().state(id, kind, "AVAILABLE");
      JsonNode job =
          PipelineWorld.JSON.readTree(
              Files.readAllBytes(w.root.resolve("work").resolve(id).resolve("job.json")));
      assertThat(job.path("files").findValuesAsText("expiresAt"))
          .containsExactly("2026-11-28T13:00:00Z", "2026-11-28T13:00:00Z");
    }
  }

  @Then("the Telegram mock receives no sendMessage or editMessageText")
  public void noChatMessages() {
    none("sendMessage", "editMessageText");
  }

  @Then("the Telegram mock receives no sendAudio, sendDocument, sendMessage or editMessageText")
  public void noWork() {
    none("sendAudio", "sendDocument", "sendMessage", "editMessageText");
  }

  @Then(
      "the Telegram mock receives no editMessageReplyMarkup, sendAudio, sendDocument or sendMessage")
  public void noEditOrWork() {
    none("editMessageReplyMarkup", "sendAudio", "sendDocument", "sendMessage");
  }

  @Then("the Telegram mock receives no sendAudio, sendDocument or sendMessage")
  public void noUploadOrMessage() {
    none("sendAudio", "sendDocument", "sendMessage");
  }

  void none(String... methods) {
    c().remainsAbsent(() -> noneNow(methods));
  }

  void noneNow(String... methods) {
    for (String method : methods) assertThat(w.calls(method)).as(method).isEmpty();
  }

  @When("user {long} sends a private message with a valid video link")
  public void video(long user) {
    c().videoUser = user;
    c().update(Updates.privateMessage(user, "https://videos.example/new-video"));
  }

  @Then("user {long} receives a queued acknowledgement before the held upload response is released")
  @Then(
      "user {long} receives a queued acknowledgement before either held upload response is released")
  public void acknowledged(long user) {
    c().assertAnyHeld();
    assertThat(c().callsFor("sendMessage", user))
        .anySatisfy(
            e -> assertThat(e.json().path("text").asText()).startsWith("Queued: position "));
  }

  @Then(
      "user {long}'s queued acknowledgement shows position {int} while both upload responses remain held")
  public void position(long user, int position) {
    occupyingHeld();
    assertThat(c().callsFor("sendMessage", user))
        .anySatisfy(e ->
            assertThat(e.json().path("text").asText()).isEqualTo("Queued: position " + position));
  }

  @Then(
      "that video publishes its summary with both download buttons before the held upload response is released")
  @Then(
      "that video publishes its summary with both download buttons before either held upload response is released")
  public void summary() {
    PipelineWorld.until(() ->
        assertThat(c().callsFor("sendMessage", c().videoUser))
            .anySatisfy(e -> {
              JsonNode rows = e.json().path("reply_markup").path("inline_keyboard");
              assertThat(rows.path(0).path(0).path("text").asText()).isEqualTo("Download audio");
              assertThat(rows.path(0).path(1).path("text").asText())
                  .isEqualTo("Download transcript");
            }));
    c().assertAnyHeld();
  }

  @Then("both original upload responses remain held after the summary is published")
  public void occupyingHeld() {
    assertThat(c().occupyingChats).hasSize(2);
    c().assertHeld("audio", 505);
    c().assertHeld("document", 606);
  }

  @Given("user {long} is the bot administrator")
  public void admin(long user) {
    assertThat(w.admin).isEqualTo(user);
  }

  @Given("user {long} has a pending access request with owner notification message {int}")
  public void pending(long user, int message) {
    c().update(Updates.privateMessage(user, "/start"));
    assertThat(message).isEqualTo(803);
    JsonNode access = access();
    assertThat(access.path("pending").findValuesAsText("id")).contains(Long.toString(user));
    assertThat(access.path("pending").path(0).path("requestMessageId").asInt()).isEqualTo(message);
  }

  @Then(
      "^the access callback is answered and user 303 receives the existing (approval|denial) notification before the held upload response is released$")
  public void accessNotice(String decision) {
    c().assertHeld("document", 101);
    assertThat(w.calls("answerCallbackQuery"))
        .anySatisfy(
            e -> assertThat(e.json().path("callback_query_id").asText()).isEqualTo(w.lastCallback));
    assertThat(c().callsFor("sendMessage", 303))
        .anySatisfy(e ->
            assertThat(e.json().path("text").asText())
                .isEqualTo(
                    decision.equals("approval")
                        ? "Access granted. Send me a video link to get started."
                        : "Your access request was declined."));
  }

  @Then(
      "^the access store records user 303 as (allowed with no pending request|denied with no pending request)$")
  public void accessOutcome(String outcome) {
    JsonNode access = access();
    assertThat(access.path("pending").findValuesAsText("id")).doesNotContain("303");
    assertThat(access.path("users").findValuesAsText("id").contains("303"))
        .isEqualTo(outcome.startsWith("allowed"));
    if (outcome.startsWith("denied"))
      assertThat(access.path("denials").findValuesAsText("userId")).contains("303");
  }

  JsonNode access() {
    try {
      return PipelineWorld.JSON.readTree(Files.readAllBytes(w.root.resolve("allowed-users.json")));
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @When(
      "the application process is stopped without releasing any held upload and a fresh application starts using the same work directory and access store")
  public void crash() throws Exception {
    occupyingHeld();
    byte[] queued = Files.readAllBytes(w.dir.resolve("job.json"));
    byte[] access = Files.readAllBytes(w.root.resolve("allowed-users.json"));
    c().killChild();
    assertThat(Files.readAllBytes(w.dir.resolve("job.json"))).containsExactly(queued);
    assertThat(Files.readAllBytes(w.root.resolve("allowed-users.json"))).containsExactly(access);
    c().childMode = false;
    c().holdEveryUpload = false;
    c().uploads.values().forEach(u -> u.release.countDown());
    for (var upload : c().uploads.values())
      DeliveryConcurrencySupport.awaitLatch(upload.finished, "dead-process response released");
    c().uploads.clear();
    w.events.clear();
    w.telegram.resetRequests();
    c().appliedEdits.clear();
    w.retention.restarting = true;
    w.start();
  }

  @Then("no automatic upload or media process occurs in the new application")
  public void noReplay() {
    c().remainsAbsent(() -> {
      noneNow("sendAudio", "sendDocument");
      assertThat(w.retention.commands).isEmpty();
    });
  }

  @Then("no extra sendMessage is received during recovery")
  public void noRecoveryMessage() {
    none("sendMessage");
  }

  @Then("the new application sends exactly one successful sendAudio for chat {long}")
  public void freshTap(long chat) {
    successful("sendAudio", chat);
  }
}
