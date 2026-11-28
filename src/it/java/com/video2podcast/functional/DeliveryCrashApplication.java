package com.video2podcast.functional;

import com.video2podcast.Video2PodcastApplication;
import com.video2podcast.bot.TelegramBot;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.telegram.telegrambots.meta.api.objects.Update;

/** Disposable real application for the queued-delivery crash scenario; killed without shutdown. */
public final class DeliveryCrashApplication {
  private DeliveryCrashApplication() {}

  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]);
    var settings =
        new LinkedHashMap<>(FunctionalTest.applicationSettings(root, args[1], args[2], args[3]));
    settings.put("app.telegram.admin-user-id", "999");
    settings.put("spring.main.banner-mode", "off");
    settings.put("logging.level.root", "WARN");
    try (var context =
            new SpringApplicationBuilder(Video2PodcastApplication.class, Fixtures.class)
                .initializers(c ->
                    c.getBeanFactory()
                        .registerSingleton(
                            "crashClock", Clock.fixed(Instant.parse(args[4]), ZoneOffset.UTC)))
                .run(
                    settings.entrySet().stream()
                        .map(e -> "--" + e.getKey() + "=" + e.getValue())
                        .toArray(String[]::new));
        var watch = FileSystems.getDefault().newWatchService()) {
      root.register(watch, StandardWatchEventKinds.ENTRY_CREATE);
      Files.writeString(root.resolve("child-ready"), "ready");
      int next = 1;
      while (true) {
        Path file = root.resolve("update-" + next + ".json");
        if (!Files.exists(file)) {
          WatchKey key = watch.take();
          key.reset();
          continue;
        }
        var update = PipelineWorld.JSON.readValue(Files.readAllBytes(file), Update.class);
        context
            .getBean(TelegramBot.class)
            .consume(List.of(update, Updates.privateMessage(8_000_000L + next, "/whoami")));
        Files.writeString(root.resolve("done-" + next), "submitted");
        next++;
      }
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {
    @Bean
    @Primary
    Clock deliveryCrashClock(
        @org.springframework.beans.factory.annotation.Qualifier("crashClock") Clock clock) {
      return clock;
    }
  }
}
