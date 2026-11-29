package com.video2podcast.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.video2podcast.access.AccessService;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.unit.DataSize;

@SpringBootTest(properties = {"app.telegram.bot-token=test-token", "app.telegram.admin-user-id=42"})
class AppPropertiesTest {

  @Autowired AppProperties props;
  @Autowired AccessService accessService;

  @Test
  void bindsValuesFromConfiguration() {
    assertThat(props.telegram().botToken()).isEqualTo("test-token");
    assertThat(props.telegram().adminUserId()).isEqualTo(42L);
  }

  @Test
  void usesSpecDefaults() {
    assertThat(props.ollama().model()).isEqualTo("qwen3:32b");
    assertThat(props.ollama().baseUrl()).isEqualTo("http://host.containers.internal:11434");
    assertThat(props.ollama().numCtx()).isEqualTo(8192);
    assertThat(props.ollama().timeout()).isEqualTo(Duration.ofMinutes(10));
    assertThat(props.whisper().baseUrl()).isEqualTo("http://host.containers.internal:8081");
    assertThat(props.whisper().timeout()).isEqualTo(Duration.ofMinutes(10));
    assertThat(props.access().file()).isEqualTo(Path.of("/data/allowed-users.json"));
    assertThat(props.access().requestCooldown()).isEqualTo(Duration.ofHours(24));
    assertThat(props.health().timeout()).isEqualTo(Duration.ofSeconds(3));
    assertThat(props.jobs().workDir()).isEqualTo(Path.of("/work"));
    assertThat(props.jobs().maxVideoDuration()).isEqualTo(Duration.ofHours(3));
    assertThat(props.jobs().retention()).isEqualTo(Duration.ofHours(1));
    assertThat(props.jobs().maxDownloadSize()).isEqualTo(DataSize.ofGigabytes(2));
    assertThat(props.jobs().downloadTimeout()).isEqualTo(Duration.ofMinutes(30));
    assertThat(props.jobs().ffmpegTimeout()).isEqualTo(Duration.ofMinutes(30));
  }

  @Test
  void deferredSettingsDefaultToTwoHoursAndTwelveAttempts() {
    assertThat(props.deferred().retryInterval()).isEqualTo(Duration.ofHours(2));
    assertThat(props.deferred().maxAttempts()).isEqualTo(12);
  }

  @Test
  void deferredSettingsAreValidated() {
    assertThat(new AppProperties.Deferred(Duration.ofSeconds(1), 1).maxAttempts()).isEqualTo(1);
    for (Duration bad : new Duration[] {null, Duration.ZERO, Duration.ofSeconds(-1)}) {
      assertThatThrownBy(() -> new AppProperties.Deferred(bad, 12))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("DEFERRED_RETRY_INTERVAL");
    }
    assertThatThrownBy(() -> new AppProperties.Deferred(Duration.ofHours(2), 0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("DEFERRED_MAX_ATTEMPTS");
  }

  @Test
  void pendingRequestLimitDefaultsToTwenty() {
    assertThat(props.access().maxPendingRequests()).isEqualTo(20);
  }

  @Test
  void pendingRequestLimitMustBePositive() {
    assertThat(new AppProperties.Access(Path.of("a"), Duration.ofHours(1), 1).maxPendingRequests())
        .isEqualTo(1);
    for (int bad : new int[] {0, -1}) {
      assertThatThrownBy(() -> new AppProperties.Access(Path.of("a"), Duration.ofHours(1), bad))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("MAX_PENDING_REQUESTS");
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"0", "-3", "1.5", "abc", "", "  ", "99999999999"})
  void badPendingRequestLimitValuesFailTheBinding(String value) {
    var binder =
        new org.springframework.boot.context.properties.bind.Binder(
            new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
                java.util.Map.of(
                    "app.access.file", "a.json",
                    "app.access.request-cooldown", "PT24H",
                    "app.access.max-pending-requests", value)));

    assertThatThrownBy(() -> binder.bindOrCreate("app.access", AppProperties.Access.class))
        .isInstanceOf(org.springframework.boot.context.properties.bind.BindException.class);
  }

  @Test
  void accessServiceKnowsTheConfiguredOwner() {
    assertThat(accessService.isOwner(42L)).isTrue();
    assertThat(accessService.isAllowed(43L)).isFalse();
  }

  @Test
  void aNonPositiveDownloadSizeIsRefused() {
    for (DataSize size : new DataSize[] {null, DataSize.ofBytes(0), DataSize.ofBytes(-1)}) {
      assertThatThrownBy(() ->
              new AppProperties.Jobs(
                  Path.of("w"),
                  Duration.ofHours(3),
                  size,
                  Duration.ofHours(1),
                  Duration.ofMinutes(30),
                  Duration.ofMinutes(30),
                  Duration.ofMinutes(1),
                  List.of()))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage("MAX_DOWNLOAD_SIZE must be a positive size");
    }
  }

  @Test
  void botCheckRetryPausesDefaultToThirtySecondsOneAndTwoMinutes() {
    assertThat(props.jobs().botCheckRetryPauses())
        .containsExactly(Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(2));
  }

  @Test
  void botCheckRetryPausesAreCopiedAndNullMeansNone() {
    List<Duration> source = new java.util.ArrayList<>(List.of(Duration.ZERO));
    AppProperties.Jobs jobs = jobsWith(source);
    source.add(Duration.ofSeconds(1));

    assertThat(jobs.botCheckRetryPauses()).containsExactly(Duration.ZERO);
    assertThat(jobsWith(null).botCheckRetryPauses()).isEmpty();
    assertThat(jobsWith(List.of()).botCheckRetryPauses()).isEmpty();
  }

  @Test
  void aNegativeBotCheckRetryPauseIsRefused() {
    assertThatThrownBy(() -> jobsWith(List.of(Duration.ofSeconds(1), Duration.ofSeconds(-1))))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("BOT_CHECK_RETRY_PAUSES must not contain a negative duration");
  }

  private static AppProperties.Jobs jobsWith(List<Duration> pauses) {
    return new AppProperties.Jobs(
        Path.of("w"),
        Duration.ofHours(3),
        DataSize.ofGigabytes(2),
        Duration.ofHours(1),
        Duration.ofMinutes(30),
        Duration.ofMinutes(30),
        Duration.ofMinutes(1),
        pauses);
  }
}
