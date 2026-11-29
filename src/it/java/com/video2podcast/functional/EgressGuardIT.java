package com.video2podcast.functional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.video2podcast.job.JobFailure;
import com.video2podcast.media.YtDlpClient;
import java.net.InetAddress;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** TD14 acceptance through Telegram, real Spring wiring and the real connect-time guard. */
class EgressGuardIT {
  @ParameterizedTest
  @ValueSource(
      strings = {
        "127.0.0.1",
        "10.1.2.3",
        "::1",
        "93.184.216.34,127.0.0.1",
        "127.0.0.1,93.184.216.34"
      })
  void internalDnsAnswerIsRejectedBeforeAnyProcessRuns(String answer) throws Exception {
    try (var world = new PipelineWorld()) {
      world.begin();
      InetAddress[] addresses =
          java.util.Arrays.stream(answer.split(","))
              .map(EgressGuardIT::literal)
              .toArray(InetAddress[]::new);
      world.resolver = host -> addresses;
      world.fake = true;

      world.send("http://internal.test/video");

      assertThat(world.finishOne().text()).isEqualTo("Failed.");
      world.reply("This link is not a supported video.");
      assertThat(world.commands).isEmpty();
      assertThat(world.dirs()).isEmpty();
      assertThat(world.service("whisper")).isEmpty();
      assertThat(world.service("ollama")).isEmpty();
      world.noUploads();
    }
  }

  @ParameterizedTest
  @CsvSource({"metadata,true", "metadata,false", "download,true", "download,false"})
  void publicRedirectCannotReachInternalServer(String stage, boolean literalAddress)
      throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      var internal = WireMocks.scenarioServer();
      try {
        internal.stubFor(any(anyUrl()).willReturn(ok("must never arrive")));
        world.networkStage = stage;
        world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
        world.answer("internal.test", new InetAddress[] {EgressWorld.INTERNAL});
        world.followRedirect = true;
        world.pipeline.proxy.stubFor(
            get(urlEqualTo("/video"))
                .willReturn(
                    aResponse()
                        .withStatus(302)
                        .withHeader(
                            "Location",
                            "http://"
                                + (literalAddress ? "127.0.0.1" : "internal.test")
                                + ":"
                                + internal.port()
                                + "/secret")));

        world.pipeline.send("http://public.test/video");

        world.unsupported();
        assertThat(world.responses)
            .extracting(EgressHttp.Response::status)
            .containsExactly(302, 403);
        assertThat(world.responses.getLast().header("X-Egress-Blocked")).isEqualTo("loopback");
        assertThat(world.connections).containsExactly(EgressWorld.PUBLIC);
        assertThat(world.lookups("internal.test")).isEqualTo(literalAddress ? 0 : 1);
        assertThat(internal.getAllServeEvents()).isEmpty();
        if (world.partial != null) assertThat(world.partial).doesNotExist();
      } finally {
        internal.stop();
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"metadata", "download"})
  void reboundNameIsBlockedAtConnectTime(String stage) throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.networkStage = stage;
      InetAddress[] publicAnswer = {EgressWorld.PUBLIC};
      InetAddress[] internalAnswer = {EgressWorld.INTERNAL};
      if (stage.equals("metadata")) world.answer("rebind.test", publicAnswer, internalAnswer);
      else world.answer("rebind.test", publicAnswer, internalAnswer);

      world.pipeline.send("http://rebind.test/video");

      world.unsupported();
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(403);
      assertThat(world.connections).isEmpty();
      assertThat(world.lookups("rebind.test")).isEqualTo(2);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "metadata,exit0",
    "metadata,exit1",
    "metadata,timeout",
    "metadata,failed",
    "download,exit0",
    "download,exit1",
    "download,timeout",
    "download,failed"
  })
  void blockedCdnOverridesEveryRunnerOutcomeAndDeletesFiles(String stage, String outcome)
      throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.networkStage = stage;
      world.mediaUrl = "http://cdn.test/media";
      world.outcome = outcome;
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.answer("cdn.test", new InetAddress[] {EgressWorld.INTERNAL});

      world.pipeline.send("http://public.test/video");

      world.unsupported();
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(403);
      assertThat(world.connections).isEmpty();
      if (stage.equals("download")) assertThat(world.partial).isNotNull().doesNotExist();
    }
  }

  @Test
  void initialInternalAnswerIsRejectedWithoutTryingTheLaterPublicAnswer() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer(
          "rebind.test",
          new InetAddress[] {EgressWorld.INTERNAL},
          new InetAddress[] {EgressWorld.PUBLIC});

      world.pipeline.send("http://rebind.test/video");

      world.unsupported();
      assertThat(world.lookups("rebind.test")).isEqualTo(1);
      assertThat(world.pipeline.commands).isEmpty();
      assertThat(world.connections).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"exit0", "exit1", "timeout", "failed"})
  void blockedDownloadRemovesPartialFilesBeforeReturningToItsCaller(String outcome)
      throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.networkStage = "download";
      world.outcome = outcome;
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.answer("cdn.test", new InetAddress[] {EgressWorld.INTERNAL});
      world.mediaUrl = "http://cdn.test/media";
      var directory = Files.createDirectory(world.pipeline.root.resolve("direct-download"));
      world.pipeline.start();

      assertThatThrownBy(() ->
              world
                  .pipeline
                  .context
                  .getBean(YtDlpClient.class)
                  .download("http://public.test/video", directory))
          .isInstanceOfSatisfying(
              JobFailure.class,
              failure -> assertThat(failure.kind()).isEqualTo(JobFailure.Kind.UNSUPPORTED));

      assertThat(world.partial).isNotNull().doesNotExist();
      try (var files = Files.list(directory)) {
        assertThat(files.toList()).isEmpty();
      }
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(403);
      assertThat(world.connections).isEmpty();
    }
  }

  @Test
  void answerChangingAfterProxyLookupCannotChangeTheConnectedAddress() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer(
          "public.test",
          new InetAddress[] {EgressWorld.PUBLIC},
          new InetAddress[] {EgressWorld.PUBLIC},
          new InetAddress[] {EgressWorld.INTERNAL});
      world.outcome = "exit0";
      world.pipeline.proxy.stubFor(get(urlEqualTo("/video")).willReturn(ok("checked destination")));
      world.pipeline.start();

      var metadata =
          world
              .pipeline
              .context
              .getBean(YtDlpClient.class)
              .download(
                  "http://public.test/video",
                  Files.createDirectory(world.pipeline.root.resolve("direct-media")))
              .metadata();

      assertThat(metadata.title()).isEqualTo("Example talk");
      assertThat(world.lookups("public.test")).isEqualTo(2);
      assertThat(world.connections).containsExactly(EgressWorld.PUBLIC);
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(200);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"timeout", "failed"})
  void runnerFailureWithoutABlockKeepsItsExistingMessage(String outcome) throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.pipeline.proxy.stubFor(get(urlEqualTo("/video")).willReturn(ok("public")));
      world.outcome = outcome;

      world.pipeline.send("http://public.test/video");

      assertThat(world.pipeline.finishOne().text()).isEqualTo("Failed.");
      world.pipeline.reply(
          outcome.equals("timeout")
              ? "Processing took too long and was stopped."
              : "Could not process this video. Please try again later.");
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(200);
      assertThat(world.pipeline.dirs()).isEmpty();
      world.pipeline.noUploads();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void dnsFailureOrEmptyAnswerIsAnOrdinaryFailure(boolean empty) throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      if (empty) world.answer("missing.test", new InetAddress[0]);

      world.pipeline.send("http://missing.test/video");

      assertThat(world.pipeline.finishOne().text()).isEqualTo("Failed.");
      world.pipeline.reply("Could not process this video. Please try again later.");
      assertThat(world.responses).extracting(EgressHttp.Response::status).containsExactly(502);
      assertThat(world.connections).isEmpty();
      assertThat(world.pipeline.dirs()).isEmpty();
      world.pipeline.noUploads();
    }
  }

  @Test
  void publicLinkStillProducesSummaryWithOneGuardedAcquisition() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.pipeline.proxy.stubFor(get(urlEqualTo("/video")).willReturn(ok("public")));
      world.outcome = "exit0";

      world.pipeline.send("http://public.test/video");

      assertThat(world.pipeline.finishOne().text()).isEqualTo("Done.");
      assertThat(world.pipeline.summaryText()).contains("Example talk");
      var commands =
          world.pipeline.commands.stream().filter(c -> c.getFirst().equals("yt-dlp")).toList();
      assertThat(commands)
          .hasSize(1)
          .allSatisfy(args -> {
            assertThat(args).containsSubsequence("--downloader", "native", "--hls-prefer-native");
            assertThat(args.get(args.indexOf("--proxy") + 1)).startsWith("http://egress:");
          });
      var download = commands.getLast();
      assertThat(download)
          .containsSubsequence(
              "--match-filters", "!is_live & duration>0 & duration<=10800 & !playlist_index");
      String filter = "[protocol~='^(https?|m3u8|m3u8_native|http_dash_segments)$']";
      assertThat(download.get(download.indexOf("-f") + 1))
          .isEqualTo("bestaudio[ext=m4a]" + filter + "/bestaudio" + filter + "/best" + filter);
      world.pipeline.noUploads();
    }
  }

  static InetAddress literal(String text) {
    try {
      return InetAddress.getByName(text);
    } catch (java.net.UnknownHostException e) {
      throw new AssertionError(e);
    }
  }
}
