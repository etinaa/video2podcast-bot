package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.video2podcast.access.*;
import com.video2podcast.bot.TelegramBot;
import io.cucumber.java.en.*;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;

/** Acceptance checks use persisted state and Telegram HTTP attempts, never service outcomes. */
public class PendingAccessSteps {
  private final PendingAccessWorld w;
  @org.springframework.beans.factory.annotation.Autowired DeliveryConcurrencySteps legacyDelivery;
  @org.springframework.beans.factory.annotation.Autowired FailureModeSteps legacyAccess;
  @org.springframework.beans.factory.annotation.Autowired BoundedDownloadSteps legacyDownload;
  @org.springframework.beans.factory.annotation.Autowired DeferredSteps legacyDeferred;

  public PendingAccessSteps(PendingAccessWorld w) {
    this.w = w;
  }

  @Given("MAX_PENDING_REQUESTS is not overridden")
  public void defaultLimit() {
    w.app.environment.remove("MAX_PENDING_REQUESTS");
  }

  @Given("MAX_PENDING_REQUESTS is {string}")
  @Given("MAX_PENDING_REQUESTS is explicitly set to {string}")
  public void limit(String value) {
    w.app.environment.put("MAX_PENDING_REQUESTS", value);
  }

  @Given("MAX_PENDING_REQUESTS is explicitly set to three space characters")
  public void blank() {
    limit("   ");
  }

  @Given("a running bot with MAX_PENDING_REQUESTS {string}")
  public void running(String value) {
    limit(value);
  }

  @Given("a running bot with MAX_PENDING_REQUESTS {string} and no pending requests")
  public void empty(String value) {
    limit(value);
    w.pending.clear();
  }

  @Given("the access file contains {int} pending requests with successful owner notification ids")
  @Given("the access file contains {int} pending request with a successful owner notification id")
  public void seed(int count) {
    w.pending.clear();
    for (int i = 0; i < count; i++) w.pending.add(request(1000 + i, 800 + i));
  }

  private PendingRequest request(long user, Integer message) {
    return new PendingRequest(user, "user" + user, "Test", PendingAccessWorld.TIME, message);
  }

  @Given("the access file allows user {long} and records user {long} as denied one hour ago")
  public void memberships(long allowed, long denied) {
    allowed(allowed);
    w.denials.add(new Denial(denied, PendingAccessWorld.TIME.minusSeconds(3600)));
  }

  @Given("the access file allows user {long}")
  public void allowed(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      legacyAccess.allowed();
      return;
    }
    w.users.add(new AllowedUser(user, "allowed", PendingAccessWorld.TIME, 101));
  }

  @Given("user {long} has a pending access request with owner notification message {int}")
  public void pending(long user, int message) {
    if (!w.app.active) {
      legacyDelivery.pending(user, message);
      return;
    }
    w.pending.add(request(user, message));
  }

  @Given(
      "the access file contains only user {long}'s pending request without a notification message id")
  public void unnotified(long user) {
    w.pending.clear();
    w.pending.add(request(user, null));
  }

  @Given("user {long} has display name {string} and username {string}")
  public void names(long user, String display, String username) {
    assertThat(user).isEqualTo(303);
    w.displayName = display;
    w.username = username;
  }

  @Given(
      "the access file records user {long} as denied at {string} with ACCESS_REQUEST_COOLDOWN {string}")
  public void denied(long user, String at, String cooldown) {
    w.denials.add(new Denial(user, Instant.parse(at)));
    w.app.environment.put("ACCESS_REQUEST_COOLDOWN", cooldown);
  }

  @When("a fresh bot application starts with that access file")
  public void start() {
    if (!w.app.active) {
      legacyAccess.start();
      return;
    }
    w.start();
  }

  @When("a fresh bot application is started against the local HTTP mocks")
  public void invalidStart() {
    w.startupFailure = catchThrowable(w::start);
  }

  @Then("application startup fails because the pending-request capacity is invalid")
  public void startupFails() {
    assertThat(w.startupFailure).isNotNull();
    StringBuilder causes = new StringBuilder();
    for (Throwable t = w.startupFailure; t != null; t = t.getCause()) causes.append(t).append('\n');
    assertThat(causes.toString())
        .containsAnyOf("maxPendingRequests", "max-pending-requests", "MAX_PENDING_REQUESTS");
    assertThat(w.app.context).isNull();
  }

  @Then("the Telegram mock receives no getUpdates request")
  public void noPolling() {
    assertThat(w.app.calls("getUpdates")).isEmpty();
  }

  public void send(long user, String text) throws Exception {
    w.submit(user, text, false);
  }

  @When("user {long} sends {string} in a private chat twice")
  public void twice(long user, String text) throws Exception {
    send(user, text);
    send(user, text);
  }

  @When("user {long} sends {string} in a private chat at test time")
  public void atStart(long user, String text) throws Exception {
    at(user, text, 0);
  }

  @When("user {long} sends {string} in a private chat {int} seconds after test time")
  @When("user {long} sends {string} in a private chat {int} second after test time")
  public void at(long user, String text, int seconds) throws Exception {
    w.app.clock.now = PendingAccessWorld.TIME.plusSeconds(seconds);
    send(user, text);
  }

  @When("user {long} sends {string} in a private chat again without advancing time")
  public void again(long user, String text) throws Exception {
    send(user, text);
  }

  @When("user {long} sends {string} in group chat {long}")
  public void group(long user, String text, long chat) throws Exception {
    assertThat(chat).isEqualTo(-500);
    w.submit(user, text, true);
  }

  @When("users 303 and 304 concurrently send {string} in private chats")
  public void concurrent(String text) throws Exception {
    assertThat(text).isEqualTo("/start");
    w.concurrent();
  }

  public void callback(String data, int message) {
    w.start();
    w.submissionOffset = w.app.events.size();
    w.app
        .context
        .getBean(TelegramBot.class)
        .consume(Updates.callback(101, "capacity-callback", data, message));
  }

  @Given("the Telegram mock rejects the next sendMessage to user {long} with HTTP 500")
  public void rejectUser(long user) {
    var remaining = new java.util.concurrent.atomic.AtomicBoolean(true);
    w.app.reject = n -> n.path("chat_id").asLong() == user && remaining.getAndSet(false);
  }

  @Given("the Telegram mock rejects the next owner notification with HTTP 500")
  public void rejectOwner() {
    if (!w.app.active) {
      legacyAccess.rejectOwner();
      return;
    }
    rejectUser(101);
  }

  @When("the Telegram mock begins accepting owner notifications")
  public void acceptOwner() {
    if (!w.app.active) {
      legacyAccess.acceptOwner();
      return;
    }
    w.app.reject = n -> false;
  }

  @Then("user {long} receives {string}")
  public void reply(long user, String text) {
    if (!w.app.active) {
      if (user == 303) legacyAccess.applicantMessage(text);
      else if (user == 202) legacyDownload.secondReply(text);
      else if (user == 101) legacyDeferred.error(user, text);
      else throw new AssertionError("No fixture for user " + user);
      return;
    }
    assertThat(w.replies(user)).isNotEmpty();
    assertThat(w.replies(user).getLast().text()).isEqualTo(text);
  }

  @Then("that reply has no inline buttons")
  public void noButtons() {
    var reply = w.replies(303).getLast().json();
    assertThat(reply.path("reply_markup").path("inline_keyboard").size()).isZero();
  }

  @Then("the access file is unchanged by user {long}'s submission")
  public void unchanged(long user) throws Exception {
    assertThat(Files.readAllBytes(w.file())).isEqualTo(w.beforeSubmission);
    assertThat(w.app.context.getBean(AccessService.class).isAllowed(user)).isFalse();
  }

  @Then("no new access request notification is sent to the owner for user {long}")
  public void noNotification(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      legacyAccess.noNotification();
      return;
    }
    assertThat(w.notifications(user)).isEmpty();
  }

  @Then(
      "the Telegram mock receives one owner notification for user {long} with Approve and Deny buttons")
  @Then(
      "the Telegram mock receives one retried owner notification for user {long} with Approve and Deny buttons")
  public void notification(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      try {
        legacyAccess.notified();
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      return;
    }
    assertThat(w.notifications(user)).hasSize(1);
    w.buttons(w.notifications(user).getFirst(), user);
    assertThat(w.app.responseIds).containsKey(w.notifications(user).getFirst());
  }

  @Then("the Telegram mock receives exactly one owner notification for user {long}")
  public void oneNotification(long user) {
    notification(user);
  }

  @Then("the access file contains exactly {int} pending requests including user {long} once")
  public void countIncluding(int count, long user) {
    count(count);
    assertThat(w.requests(user)).hasSize(1);
  }

  @Then("the access file contains exactly {int} pending requests")
  public void count(int count) {
    assertThat(w.state().pending()).hasSize(count);
  }

  @Then("the access file contains exactly {int} pending request for user {long}")
  public void only(int count, long user) {
    countIncluding(count, user);
  }

  @Then("the access file preserves user {long}'s allowed membership and user {long}'s denial")
  public void preserved(long allowed, long denied) {
    assertThat(w.state().users()).isEqualTo(w.original.users());
    assertThat(w.state().denials()).isEqualTo(w.original.denials());
    assertThat(w.state().users()).anyMatch(u -> u.id() == allowed);
    assertThat(w.state().denials()).anyMatch(d -> d.userId() == denied);
  }

  @Then("the access file has no pending request for user {long}")
  public void absent(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      legacyAccess.noPending();
      return;
    }
    assertThat(w.requests(user)).isEmpty();
  }

  @Then("the access file still records user {long}'s pending request with message id {int}")
  public void storedMessage(long user, int message) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      legacyAccess.pendingId(message);
      return;
    }
    assertThat(w.requests(user))
        .singleElement()
        .satisfies(p -> assertThat(p.requestMessageId()).isEqualTo(message));
  }

  @Then(
      "the access file still records user {long}'s pending request without a notification message id")
  public void missingMessage(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      legacyAccess.stillMissing();
      return;
    }
    assertThat(w.requests(user))
        .singleElement()
        .satisfies(p -> assertThat(p.requestMessageId()).isNull());
  }

  @Then("user {long} receives in order {string} and {string}")
  public void ordered(long user, String first, String second) {
    assertThat(w.replies(user))
        .extracting(PipelineWorld.Event::text)
        .containsExactly(first, second);
  }

  @Then("the Telegram mock has received exactly one capacity reply to user {long}")
  public void oneCapacity(long user) {
    capacityCount(user, 1);
  }

  @Then("the Telegram mock has received exactly two capacity replies to user {long}")
  public void twoCapacity(long user) {
    capacityCount(user, 2);
  }

  private void capacityCount(long user, int count) {
    assertThat(w.replies(user))
        .extracting(PipelineWorld.Event::text)
        .containsExactlyElementsOf(java.util.Collections.nCopies(count, PendingAccessWorld.FULL));
  }

  @Then("the Telegram mock has received exactly one reply to user {long} since test time")
  @Then("the Telegram mock has received exactly one reply to user {long} for these submissions")
  public void oneReply(long user) {
    assertThat(w.replies(user)).hasSize(1);
  }

  @Then("that reply's text is {string}")
  public void replyText(String text) {
    reply(303, text);
  }

  @Then("the Telegram mock receives a sendMessage attempt to user {long} with {string}")
  public void attempt(long user, String text) {
    reply(user, text);
  }

  @Then("that last submission sends no reply to user {long}")
  public void noLastReply(long user) {
    assertThat(w.replies(user)).noneMatch(e -> w.app.events.indexOf(e) >= w.submissionOffset);
  }

  @Then(
      "the Telegram mock receives a successful owner notification for user {long} with Approve and Deny buttons")
  public void successful(long user) {
    if (!w.app.active) {
      assertThat(user).isEqualTo(303);
      try {
        legacyAccess.notified();
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      return;
    }
    var successes = w.notifications(user).stream().filter(w.app.responseIds::containsKey).toList();
    assertThat(successes).hasSize(1);
    w.buttons(successes.getFirst(), user);
    assertThat(w.app.events.indexOf(successes.getFirst()))
        .isGreaterThanOrEqualTo(w.submissionOffset);
  }

  @Then("its successful message id is persisted in the access file")
  public void successfulId() {
    if (!w.app.active) {
      legacyAccess.notificationId();
      return;
    }
    var successes = w.notifications(303).stream().filter(w.app.responseIds::containsKey).toList();
    assertThat(successes).hasSize(1);
    storedMessage(303, w.app.responseIds.get(successes.getFirst()));
  }

  @Then("the Telegram mock receives two help replies to user {long} containing {string}")
  public void help(long user, String text) {
    assertThat(w.replies(user)).hasSize(2).allSatisfy(e -> assertThat(e.text()).contains(text));
  }

  @Then("these submissions do not change the access file or send a capacity reply")
  public void unchangedHelp() throws Exception {
    assertThat(Files.readAllBytes(w.file())).isEqualTo(w.beforeSubmission);
    assertThat(w.app.calls("sendMessage")).noneMatch(e -> e.text().equals(PendingAccessWorld.FULL));
  }

  @Then("that submission produces no Telegram reply or owner notification")
  public void silent() {
    assertThat(
            w.app.events.subList(w.submissionOffset, w.app.events.size()).stream()
                .filter(e -> e.service().equals("telegram"))
                .toList())
        .isEmpty();
  }

  @Then("that callback produces only answerCallbackQuery with {string}")
  public void stale(String text) {
    if (!w.app.active) {
      legacyAccess.callbackOnly(text);
      return;
    }
    var events =
        w.app.events.subList(w.submissionOffset, w.app.events.size()).stream()
            .filter(e -> e.service().equals("telegram"))
            .toList();
    assertThat(events).hasSize(1);
    assertThat(events.getFirst().url()).endsWith("answercallbackquery");
    assertThat(events.getFirst().text()).isEqualTo(text);
  }

  @Then(
      "the access file still contains all {int} original pending requests and their notification ids")
  public void originals(int count) {
    count(count);
    assertThat(w.state().pending()).containsExactlyElementsOf(w.original.pending());
  }

  @Then("exactly one of users 303 and 304 has a persisted pending request and receives {string}")
  public void winner(String text) {
    var admitted = List.of(303L, 304L).stream().filter(u -> !w.requests(u).isEmpty()).toList();
    assertThat(admitted).hasSize(1);
    reply(admitted.getFirst(), text);
  }

  @Then("the other user receives {string} without a persisted request")
  public void loser(String text) {
    var refused = List.of(303L, 304L).stream().filter(u -> w.requests(u).isEmpty()).toList();
    assertThat(refused).hasSize(1);
    reply(refused.getFirst(), text);
  }

  @Then("the Telegram mock receives exactly one new owner notification for the admitted user")
  public void winnerNotification() {
    long user =
        List.of(303L, 304L).stream()
            .filter(u -> !w.requests(u).isEmpty())
            .findFirst()
            .orElseThrow();
    notification(user);
    noNotification(user == 303 ? 304 : 303);
  }

  @Then("the captured audit output contains a capacity-rejection entry identifying user {long}")
  public void audit(long user) {
    assertThat(w.logs.list)
        .anySatisfy(e -> {
          assertThat(e.getFormattedMessage()).contains("user " + user, "too many pending requests");
        });
  }

  @Then("that entry contains neither {string} nor {string}")
  public void privateAudit(String display, String username) {
    assertThat(
            w.logs.list.stream()
                .map(e -> e.getFormattedMessage())
                .filter(s -> s.contains("too many pending requests"))
                .toList())
        .isNotEmpty()
        .allSatisfy(s -> assertThat(s).doesNotContain(display, username));
  }
}
