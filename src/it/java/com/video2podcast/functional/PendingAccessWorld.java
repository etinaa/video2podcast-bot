package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.video2podcast.access.*;
import com.video2podcast.bot.TelegramBot;
import io.cucumber.java.After;
import io.cucumber.java.Before;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.slf4j.LoggerFactory;

/** Isolated TD19 context; Given steps stage state before the first update starts the bot. */
public class PendingAccessWorld {
  static final Instant TIME = Instant.parse("2026-11-29T10:00:00Z");
  static final String FULL = "Too many access requests right now, please try again later.";
  final PipelineWorld app = new PipelineWorld();
  final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  final Logger logger = (Logger) LoggerFactory.getLogger(AccessService.class);
  Level oldLevel;
  List<AllowedUser> users = new ArrayList<>();
  List<PendingRequest> pending = new ArrayList<>();
  List<Denial> denials = new ArrayList<>();
  AccessState original;
  byte[] beforeSubmission;
  int submissionOffset;
  Throwable startupFailure;
  String displayName = "Test", username = "user303";

  @Before("@TD19")
  public void begin() throws Exception {
    app.begin();
    app.allowed = false;
    app.fake = true;
    app.clock.now = TIME;
    app.properties.put("app.telegram.admin-user-id", "101");
    oldLevel = logger.getLevel();
  }

  Path file() {
    return app.root.resolve("allowed-users.json");
  }

  AccessState state() {
    return new AccessStore(file()).load();
  }

  void start() {
    if (app.context != null) return;
    original = new AccessState(users, pending, denials);
    new AccessStore(file()).save(original);
    app.start();
    logger.setLevel(Level.INFO);
    logs.setContext(logger.getLoggerContext());
    logs.start();
    logger.addAppender(logs);
  }

  void submit(long user, String text, boolean group) throws Exception {
    start();
    beforeSubmission = Files.readAllBytes(file());
    submissionOffset = app.events.size();
    var update =
        group ? Updates.groupMessage(-500, user, text) : Updates.privateMessage(user, text);
    if (user == 303) {
      update.getMessage().getFrom().setFirstName(displayName);
      update.getMessage().getFrom().setUserName(username);
    }
    app.context.getBean(TelegramBot.class).consume(update);
  }

  List<PipelineWorld.Event> replies(long user) {
    return app.calls("sendMessage").stream()
        .filter(e -> e.json().path("chat_id").asLong() == user)
        .toList();
  }

  List<PipelineWorld.Event> notifications(long user) {
    return replies(101).stream()
        .filter(e -> e.text().startsWith("Access request from "))
        .filter(e -> e.text().contains("id <code>" + user + "</code>"))
        .toList();
  }

  List<PendingRequest> requests(long user) {
    return state().pending().stream().filter(p -> p.id() == user).toList();
  }

  void buttons(PipelineWorld.Event e, long user) {
    var buttons = e.json().path("reply_markup").path("inline_keyboard").get(0);
    assertThat(buttons).isNotNull();
    assertThat(buttons.size()).isEqualTo(2);
    assertThat(buttons.get(0).path("text").asText()).isEqualTo("Approve");
    assertThat(buttons.get(0).path("callback_data").asText()).isEqualTo("access:approve:" + user);
    assertThat(buttons.get(1).path("text").asText()).isEqualTo("Deny");
    assertThat(buttons.get(1).path("callback_data").asText()).isEqualTo("access:deny:" + user);
  }

  void concurrent() throws Exception {
    start();
    var ready = new CountDownLatch(2);
    var go = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Future<?>> tasks = new ArrayList<>();
      for (long user : List.of(303L, 304L))
        tasks.add(
            executor.submit(() -> {
              ready.countDown();
              if (!go.await(10, TimeUnit.SECONDS))
                throw new AssertionError("concurrent start gate");
              app.context
                  .getBean(TelegramBot.class)
                  .consume(Updates.privateMessage(user, "/start"));
              return null;
            }));
      try {
        assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      } finally {
        go.countDown();
      }
      for (var task : tasks) task.get(30, TimeUnit.SECONDS);
    }
  }

  @After("@TD19")
  public void close() {
    try {
      app.close();
    } finally {
      logger.detachAppender(logs);
      logs.stop();
      logger.setLevel(oldLevel);
    }
  }
}
