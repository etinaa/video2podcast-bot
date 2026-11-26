package com.video2podcast.functional;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

import com.video2podcast.media.EgressProxy;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Protocol and lease boundaries against the application-owned real proxy and local upstream. */
class EgressProtocolIT {
  @Test
  void httpBodyIsForwardedUnchangedWithoutLeakingProxyCredentials() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      byte[] body = {0, 1, 2, 13, 10, (byte) 255};
      byte[] reply = "upstream reply".getBytes(StandardCharsets.UTF_8);
      world.pipeline.proxy.stubFor(
          post(urlEqualTo("/upload?part=1")).willReturn(aResponse().withBody(reply)));
      world.pipeline.start();
      try (var lease = world.pipeline.context.getBean(EgressProxy.class).open()) {
        var response =
            EgressHttp.request(
                lease.proxyUrl(),
                "POST",
                "http://public.test/upload?part=1",
                body,
                EgressHttp.authorization(lease.proxyUrl()));

        assertThat(response.status()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(reply);
        assertThat(lease.blocked()).isFalse();
        var requests = world.pipeline.proxy.getAllServeEvents();
        assertThat(requests).hasSize(1);
        var received = requests.getFirst().getRequest();
        assertThat(received.getUrl()).isEqualTo("/upload?part=1");
        assertThat(received.getBody()).isEqualTo(body);
        assertThat(received.getHeader("Host")).isEqualTo("public.test");
        assertThat(received.getHeader("Connection")).isEqualTo("close");
        assertThat(received.containsHeader("Proxy-Authorization")).isFalse();
        assertThat(received.containsHeader("Proxy-Connection")).isFalse();
        assertThat(world.connections).containsExactly(EgressWorld.PUBLIC);
        assertThat(world.lookups("public.test")).isEqualTo(1);
      }
    }
  }

  @Test
  void connectTunnelCarriesBytesToTheCheckedAddress() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.pipeline.proxy.stubFor(get(urlEqualTo("/tunnel")).willReturn(ok("tunnel bytes")));
      world.pipeline.start();
      try (var lease = world.pipeline.context.getBean(EgressProxy.class).open();
          Socket socket = EgressHttp.connect(lease.proxyUrl())) {
        String connect =
            "CONNECT public.test:443 HTTP/1.1\r\nHost: public.test:443\r\n"
                + "Proxy-Authorization: "
                + EgressHttp.authorization(lease.proxyUrl())
                + "\r\n\r\n";
        socket.getOutputStream().write(connect.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
        assertThat(EgressHttp.readHead(socket.getInputStream())).startsWith("HTTP/1.1 200 ");
        socket
            .getOutputStream()
            .write(
                "GET /tunnel HTTP/1.1\r\nHost: public.test\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();

        var response = EgressHttp.read(socket.getInputStream());

        assertThat(response.status()).isEqualTo(200);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("tunnel bytes");
        assertThat(world.connections).containsExactly(EgressWorld.PUBLIC);
        assertThat(world.lookups("public.test")).isEqualTo(1);
        assertThat(lease.blocked()).isFalse();
      }
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing", "wrong", "closed"})
  void invalidCredentialsAreRejectedBeforeDnsOrConnection(String mode) throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.pipeline.start();
      try (var lease = world.pipeline.context.getBean(EgressProxy.class).open()) {
        String proxyUrl = lease.proxyUrl();
        if (mode.equals("closed")) lease.close();
        String auth =
            mode.equals("missing")
                ? null
                : mode.equals("wrong")
                    ? "Basic ZWdyZXNzOndyb25n"
                    : EgressHttp.authorization(proxyUrl);

        var response =
            EgressHttp.request(proxyUrl, "GET", "http://internal.test/secret", new byte[0], auth);

        assertThat(response.status()).isEqualTo(407);
        assertThat(response.header("Proxy-Authenticate")).isEqualTo("Basic realm=\"egress\"");
        assertThat(world.lookups).isEmpty();
        assertThat(world.connections).isEmpty();
        assertThat(lease.blocked()).isFalse();
      }
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"93.184.216.34,127.0.0.1", "127.0.0.1,93.184.216.34", "93.184.216.34,::1"})
  void mixedAnswersAreCheckedBeforeAnyConnection(String text) throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      InetAddress[] answer =
          java.util.Arrays.stream(text.split(","))
              .map(EgressGuardIT::literal)
              .toArray(InetAddress[]::new);
      world.answer("mixed.test", answer);
      world.pipeline.start();
      try (var lease = world.pipeline.context.getBean(EgressProxy.class).open()) {
        var response = EgressHttp.get(lease.proxyUrl(), "http://mixed.test/secret");

        assertThat(response.status()).isEqualTo(403);
        assertThat(lease.blocked()).isTrue();
        assertThat(world.connections).isEmpty();
        assertThat(world.lookups("mixed.test")).isEqualTo(1);
      }
    }
  }

  @Test
  void closingLeaseClosesItsEstablishedTunnel() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.pipeline.start();
      try (var lease = world.pipeline.context.getBean(EgressProxy.class).open();
          Socket socket = EgressHttp.connect(lease.proxyUrl())) {
        String request =
            "CONNECT public.test:443 HTTP/1.1\r\nHost: public.test\r\n"
                + "Proxy-Authorization: "
                + EgressHttp.authorization(lease.proxyUrl())
                + "\r\n\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
        socket.getOutputStream().flush();
        assertThat(EgressHttp.readHead(socket.getInputStream())).startsWith("HTTP/1.1 200 ");

        lease.close();

        assertThat(socket.getInputStream().read()).isEqualTo(-1);
        assertThat(world.connections).containsExactly(EgressWorld.PUBLIC);
      }
    }
  }

  @Test
  void unavailableProxyFailsWithoutStartingYtDlp() throws Exception {
    try (var world = new EgressWorld()) {
      world.pipeline.begin();
      world.answer("public.test", new InetAddress[] {EgressWorld.PUBLIC});
      world.pipeline.start();
      world.pipeline.context.getBean(EgressProxy.class).close();

      world.pipeline.send("http://public.test/video");

      assertThat(world.pipeline.finishOne().text()).isEqualTo("Failed.");
      world.pipeline.reply("Could not process this video. Please try again later.");
      assertThat(world.pipeline.commands).isEmpty();
      assertThat(world.connections).isEmpty();
      assertThat(world.pipeline.dirs()).isEmpty();
      world.pipeline.noUploads();
    }
  }
}
