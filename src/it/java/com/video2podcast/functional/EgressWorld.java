package com.video2podcast.functional;

import static org.assertj.core.api.Assertions.assertThat;

import com.video2podcast.job.JobFailure;
import com.video2podcast.media.ProcessResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Scenario-owned DNS answers, observed connect destinations and a proxy-aware fake yt-dlp. */
final class EgressWorld implements AutoCloseable {
  final PipelineWorld pipeline = new PipelineWorld();
  static final InetAddress PUBLIC = EgressGuardIT.literal("93.184.216.34");
  static final InetAddress INTERNAL = EgressGuardIT.literal("127.0.0.1");
  final List<InetAddress> connections = new CopyOnWriteArrayList<>();
  final List<EgressHttp.Response> responses = new CopyOnWriteArrayList<>();
  final Map<String, AtomicInteger> lookups = new ConcurrentHashMap<>();
  final Map<String, List<InetAddress[]>> answers = new ConcurrentHashMap<>();
  String networkStage = "metadata";
  String mediaUrl;
  String outcome = "exit1";
  boolean followRedirect;
  Path partial;

  EgressWorld() {
    pipeline.fake = true;
    pipeline.processOverride = this::run;
    pipeline.resolver =
        host -> {
          if (host.contains(":") || host.matches("[0-9.]+"))
            return PipelineWorld.fixtureAddresses(host);
          int call =
              lookups.computeIfAbsent(host, ignored -> new AtomicInteger()).getAndIncrement();
          List<InetAddress[]> sequence = answers.get(host);
          if (sequence == null) throw new UnknownHostException("Unconfigured fixture host");
          return sequence.get(Math.min(call, sequence.size() - 1)).clone();
        };
    pipeline.connector =
        (address, port, timeout) -> {
          connections.add(address);
          // A policy regression must fail the test and cannot reach a real external address.
          if (!address.equals(PUBLIC)) throw new IOException("Unchecked fixture destination");
          Socket socket = new Socket();
          socket.connect(
              new InetSocketAddress("127.0.0.1", pipeline.proxy.port()), (int) timeout.toMillis());
          return socket;
        };
  }

  void answer(String host, InetAddress[]... sequence) {
    answers.put(host, List.of(sequence));
  }

  int lookups(String host) {
    return lookups.getOrDefault(host, new AtomicInteger()).get();
  }

  ProcessResult run(
      List<String> args, Duration timeout, java.util.function.Supplier<JobFailure> watchdog) {
    if (!args.getFirst().equals("yt-dlp")) {
      return pipeline.run(args, timeout, watchdog);
    }
    pipeline.commands.add(List.copyOf(args));
    try {
      if (networkStage.equals("download")) {
        partial = PipelineWorld.output(args).getParent().resolve("source.m4a.part");
        Files.writeString(partial, "partial download");
      }
      int at = args.indexOf("--proxy");
      if (at < 1) throw new IllegalStateException("yt-dlp command has no egress lease");
      String proxyUrl = args.get(at + 1);
      String target = mediaUrl == null ? args.getLast() : mediaUrl;
      EgressHttp.Response response = EgressHttp.get(proxyUrl, target);
      responses.add(response);
      if (followRedirect && response.status() == 302) {
        response = EgressHttp.get(proxyUrl, response.header("Location"));
        responses.add(response);
      }
      if (outcome.equals("timeout")) throw JobFailure.of(JobFailure.Kind.TIMEOUT);
      if (outcome.equals("failed")) throw JobFailure.of(JobFailure.Kind.FAILED);
      if (outcome.equals("exit0")) {
        if (networkStage.equals("download")) {
          Files.copy(MediaFixtures.recording(1, "m4a"), partial.resolveSibling("source.m4a"));
        }
        if (networkStage.equals("metadata")) {
          Path source = PipelineWorld.output(args).getParent().resolve("source.m4a");
          Files.copy(MediaFixtures.recording(1, "m4a"), source);
        }
        return new ProcessResult(0, "v2p-meta {\"title\":\"Example talk\",\"duration\":300}", "");
      }
      return new ProcessResult(1, "", "download failed");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  void unsupported() {
    assertThat(pipeline.finishOne().text()).isEqualTo("Failed.");
    pipeline.reply("This link is not a supported video.");
    assertThat(pipeline.dirs()).isEmpty();
    assertThat(pipeline.summaries()).isEmpty();
    assertThat(pipeline.service("whisper")).isEmpty();
    assertThat(pipeline.service("ollama")).isEmpty();
    pipeline.noUploads();
    Path deferred = pipeline.root.resolve("deferred-jobs.json");
    if (Files.exists(deferred))
      assertThat(PipelineWorld.json(PipelineWorld.read(deferred)).path("jobs")).isEmpty();
    assertThat(pipeline.calls("sendMessage").stream().map(PipelineWorld.Event::text))
        .noneMatch(text -> text.contains("unreachable") || text.contains("retry automatically"));
  }

  @Override
  public void close() {
    pipeline.close();
  }
}
