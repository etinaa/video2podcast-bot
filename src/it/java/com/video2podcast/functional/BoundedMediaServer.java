package com.video2podcast.functional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Local streaming upstream: flushes real media bytes, then holds the HTTP response unfinished. */
final class BoundedMediaServer implements AutoCloseable {
  static final String HOST = "http://media.example";
  static final byte[] MEDIA_ADDRESS = {93, (byte) 184, (byte) 216, 35};
  final PipelineWorld w;
  final ServerSocket listener;
  final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
  final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
  final Map<String, Asset> assets = new ConcurrentHashMap<>();
  final List<String> requests = new CopyOnWriteArrayList<>();
  final CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
  final AtomicLong payloadBytes = new AtomicLong();
  final AtomicReference<Throwable> failure = new AtomicReference<>();
  volatile boolean closed, holdPayload, exactLength;
  String payload = "/source.m4a";

  record Asset(byte[] bytes, String type, boolean media) {}

  BoundedMediaServer(PipelineWorld w) throws IOException {
    this.w = w;
    listener = new ServerSocket(0, 20, InetAddress.getLoopbackAddress());
    w.resolver =
        host ->
            host.equals("media.example")
                ? new InetAddress[] {InetAddress.getByAddress(MEDIA_ADDRESS)}
                : PipelineWorld.fixtureAddresses(host);
    w.connector =
        (address, port, timeout) -> {
          Socket socket = new Socket();
          socket.connect(
              new InetSocketAddress(
                  "127.0.0.1",
                  Arrays.equals(address.getAddress(), MEDIA_ADDRESS)
                      ? listener.getLocalPort()
                      : w.proxy.port()),
              (int) timeout.toMillis());
          return socket;
        };
    workers.submit(() -> {
      while (!closed) {
        try {
          Socket socket = listener.accept();
          sockets.add(socket);
          workers.submit(() -> serve(socket));
        } catch (IOException e) {
          if (!closed) failure.compareAndSet(null, e);
        }
      }
    });
  }

  void page(String duration, String url) {
    var data = new LinkedHashMap<String, Object>();
    data.put("@context", "https://schema.org");
    data.put("@type", "VideoObject");
    data.put("name", "Local bounded talk");
    data.put("contentUrl", HOST + url);
    data.put("encodingFormat", assets.get(url).type());
    if (duration != null) data.put("duration", duration);
    String html =
        "<html><head><title>Local bounded talk</title><script type=\"application/ld+json\">"
            + PipelineWorld.stringify(data)
            + "</script></head><body></body></html>";
    w.proxy.stubFor(
        get(urlPathEqualTo("/video"))
            .willReturn(aResponse().withHeader("Content-Type", "text/html").withBody(html)));
  }

  void ineligible(String metadata) throws Exception {
    assets.put(
        payload,
        new Asset(Files.readAllBytes(MediaFixtures.recording(1, "m4a")), "audio/mp4", true));
    switch (metadata) {
      case "a playlist-only collection" -> {
        w.proxy.stubFor(
            get(urlPathEqualTo("/video"))
                .willReturn(
                    aResponse()
                        .withHeader("Content-Type", "application/xspf+xml")
                        .withBody(
                            """
                            <?xml version="1.0" encoding="UTF-8"?>
                            <playlist version="1" xmlns="http://xspf.org/ns/0/"><trackList>
                            <track><title>First talk</title><duration>300000</duration>
                            <location>http://media.example/source.m4a</location></track>
                            </trackList></playlist>
                            """)));
      }
      case "a live stream" -> {
        payload = "/live.ts";
        assets.put(payload, new Asset(new byte[188], "video/mp2t", true));
        assets.put(
            "/live.m3u8",
            new Asset(
                ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:300\n#EXT-X-MEDIA-SEQUENCE:0\n#EXTINF:300,\n"
                        + HOST
                        + payload
                        + "\n")
                    .getBytes(StandardCharsets.UTF_8),
                "application/vnd.apple.mpegurl",
                false));
        page("PT300S", "/live.m3u8");
      }
      default -> {
        String duration =
            metadata.equals("no duration") ? null : "PT" + metadata.split(" ")[1] + "S";
        page(duration, payload);
      }
    }
  }

  void known(long bytes) throws Exception {
    exactLength = true;
    payload = "/source.mp4";
    byte[] body =
        Arrays.copyOf(
            Files.readAllBytes(MediaFixtures.recording(1, "mp4")), Math.toIntExact(bytes));
    assets.put(payload, new Asset(body, "video/mp4", true));
    page("PT300S", payload);
  }

  void unknown(String source, int duration, long bytes) throws Exception {
    exactLength = false;
    String ext = source.contains("combined") ? "mp4" : "m4a";
    byte[] body =
        Arrays.copyOf(
            Files.readAllBytes(MediaFixtures.recording(duration, ext)), Math.toIntExact(bytes));
    if (source.contains("HLS")) {
      payload = "/segment.ts";
      Path ts = w.root.resolve("segment.ts");
      MediaFixtures.run(
          List.of(
              "ffmpeg",
              "-y",
              "-v",
              "error",
              "-i",
              MediaFixtures.recording(duration, "m4a").toString(),
              "-c",
              "copy",
              "-f",
              "mpegts",
              ts.toString()));
      assets.put(
          payload,
          new Asset(
              Arrays.copyOf(Files.readAllBytes(ts), Math.toIntExact(bytes)), "video/mp2t", true));
      assets.put(
          "/finite.m3u8",
          new Asset(
              ("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:"
                      + duration
                      + "\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:"
                      + duration
                      + ",\n"
                      + HOST
                      + payload
                      + "\n#EXT-X-ENDLIST\n")
                  .getBytes(StandardCharsets.UTF_8),
              "application/vnd.apple.mpegurl",
              false));
      page("PT" + duration + "S", "/finite.m3u8");
    } else if (source.contains("DASH")) {
      Path dash = Files.createDirectories(w.root.resolve("dash"));
      MediaFixtures.run(
          List.of(
              "ffmpeg",
              "-y",
              "-v",
              "error",
              "-i",
              MediaFixtures.recording(duration, "m4a").toString(),
              "-c",
              "copy",
              "-seg_duration",
              "300",
              "-f",
              "dash",
              dash.resolve("finite.mpd").toString()));
      try (var paths = Files.list(dash)) {
        for (Path file : paths.toList()) {
          String name = file.getFileName().toString();
          byte[] data = Files.readAllBytes(file);
          boolean segment = name.endsWith(".m4s") && !name.startsWith("init");
          if (segment) data = Arrays.copyOf(data, Math.toIntExact(bytes));
          assets.put(
              "/" + name,
              new Asset(
                  data, name.endsWith(".mpd") ? "application/dash+xml" : "audio/mp4", segment));
        }
      }
      payload = "/chunk-stream0-00001.m4s";
      page("PT" + duration + "S", "/finite.mpd");
    } else {
      payload = "/source." + ext;
      assets.put(payload, new Asset(body, ext.equals("mp4") ? "video/mp4" : "audio/mp4", true));
      page("PT" + duration + "S", payload);
    }
  }

  void serve(Socket socket) {
    try (socket) {
      socket.setSoTimeout(3000);
      String head = EgressHttp.readHead(socket.getInputStream());
      if (head.isEmpty()) return;
      String[] first = head.split("\r\n")[0].split(" ");
      String path = first[1].startsWith("http") ? URI.create(first[1]).getPath() : first[1];
      requests.add(first[0] + " " + path);
      Asset asset = assets.get(path);
      OutputStream out = socket.getOutputStream();
      if (asset == null) {
        out.write(
            "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                .getBytes(StandardCharsets.US_ASCII));
        return;
      }
      boolean chunked = asset.media && !exactLength;
      String headers =
          "HTTP/1.1 200 OK\r\nContent-Type: "
              + asset.type
              + "\r\nConnection: close\r\n"
              + (chunked ? "Transfer-Encoding: chunked" : "Content-Length: " + asset.bytes.length)
              + "\r\n\r\n";
      out.write(headers.getBytes(StandardCharsets.US_ASCII));
      out.flush();
      if (first[0].equals("HEAD")) return;
      if (asset.media && exactLength) {
        // Give a header-only refusal time to close its connection. A downloader that continues
        // reading receives actual bytes; the assertion never relies on an always-empty fixture.
        socket.setSoTimeout(750);
        try {
          if (socket.getInputStream().read() == -1) return;
        } catch (SocketTimeoutException expected) {
        }
      }
      if (chunked) {
        for (int at = 0; at < asset.bytes.length; at += 32768) {
          int n = Math.min(32768, asset.bytes.length - at);
          out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII));
          out.write(asset.bytes, at, n);
          out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
          out.flush();
          payloadBytes.addAndGet(n);
        }
        if (holdPayload) {
          held.countDown();
          if (!release.await(45, TimeUnit.SECONDS))
            throw new AssertionError("Held media response not released");
        }
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
      } else {
        out.write(asset.bytes);
        out.flush();
        if (asset.media) payloadBytes.addAndGet(asset.bytes.length);
      }
    } catch (IOException expectedDisconnect) {
      // Cancellation closes the connection while the response remains deliberately unfinished.
    } catch (Throwable error) {
      failure.compareAndSet(null, error);
    } finally {
      sockets.remove(socket);
    }
  }

  void assertHeld() {
    assertThat(held.getCount()).as("upstream sent the oversized prefix").isZero();
    assertThat(release.getCount()).as("remaining response has not been released").isOne();
    assertThat(payloadBytes.get()).isGreaterThan(1048576);
    assertThat(failure.get()).isNull();
  }

  @Override
  public void close() {
    if (closed) return;
    try {
      Files.writeString(
          w.root.resolve("bounded-upstream.log"),
          PipelineWorld.stringify(
              Map.of(
                  "requests",
                  requests,
                  "payloadBytes",
                  payloadBytes.get(),
                  "held",
                  held.getCount() == 0,
                  "released",
                  release.getCount() == 0,
                  "failure",
                  String.valueOf(failure.get()))));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    closed = true;
    release.countDown();
    try {
      listener.close();
    } catch (IOException ignored) {
    }
    for (Socket socket : sockets)
      try {
        socket.close();
      } catch (IOException ignored) {
      }
    workers.shutdownNow();
  }
}
