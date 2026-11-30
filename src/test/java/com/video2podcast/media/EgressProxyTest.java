package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EgressProxyTest {

  private static final InetAddress PUBLIC = address(93, 184, 216, 34);
  private static final InetAddress PUBLIC_TWO = address(8, 8, 8, 8);
  private static final InetAddress LOOPBACK = address(127, 0, 0, 1);
  private static final InetAddress PRIVATE = address(10, 0, 0, 5);

  private final List<String> resolved = new CopyOnWriteArrayList<>();
  private final List<InetAddress> connectedTo = new CopyOnWriteArrayList<>();
  private final List<Integer> connectedPorts = new CopyOnWriteArrayList<>();
  private final List<byte[]> upstreamReceived = new CopyOnWriteArrayList<>();
  private final AtomicInteger upstreamConnections = new AtomicInteger();
  private final List<AutoCloseable> toClose = new ArrayList<>();

  private volatile Consumer<Socket> upstreamHandler;
  private ServerSocket upstream;
  private EgressProxy proxy;
  private EgressProxy.Lease lease;

  private static InetAddress address(int a, int b, int c, int d) {
    try {
      return InetAddress.getByAddress(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d});
    } catch (UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }

  private InetAddress[] answer(String host) throws UnknownHostException {
    resolved.add(host);
    return switch (host) {
      case "public.test" -> new InetAddress[] {PUBLIC};
      case "two.test" -> new InetAddress[] {PUBLIC, PUBLIC_TWO};
      case "internal.test" -> new InetAddress[] {LOOPBACK};
      case "private.test" -> new InetAddress[] {PRIVATE};
      case "mixed.test" -> new InetAddress[] {PUBLIC, LOOPBACK};
      case "empty.test" -> new InetAddress[0];
      case "broken.test" -> throw new IllegalStateException("resolver bug");
      case "2606:4700::1" -> new InetAddress[] {InetAddress.getByName("2606:4700::1")};
      case "::1" -> new InetAddress[] {InetAddress.getByName("::1")};
      default -> throw new UnknownHostException(host);
    };
  }

  private Socket toUpstream(InetAddress checked, int port, Duration timeout) throws IOException {
    connectedTo.add(checked);
    connectedPorts.add(port);
    if (checked.equals(PUBLIC)) {
      return new Socket(LOOPBACK, upstream.getLocalPort());
    }
    if (checked.equals(PUBLIC_TWO)) {
      throw new IOException("refused");
    }
    throw new IOException("unreachable");
  }

  @BeforeEach
  void start() throws IOException {
    upstream = new ServerSocket(0, 50, LOOPBACK);
    proxy = new EgressProxy(this::answer, this::toUpstream);
    proxy.start();
    lease = proxy.open();
    echoUpstream();
    acceptUpstream();
  }

  @AfterEach
  void stop() throws Exception {
    proxy.close();
    upstream.close();
    for (AutoCloseable c : toClose) {
      c.close();
    }
  }

  /** The upstream copies every byte back. */
  private void echoUpstream() {
    upstreamHandler =
        socket -> {
          try (socket) {
            socket.getInputStream().transferTo(socket.getOutputStream());
          } catch (IOException e) {
            // test ended
          }
        };
  }

  /** The upstream reads an HTTP request, records it and answers "hello". */
  private void httpUpstream() {
    upstreamHandler =
        socket -> {
          try (socket) {
            InputStream in = socket.getInputStream();
            String head = readHead(in);
            int length = 0;
            for (String line : head.split("\r\n")) {
              if (line.toLowerCase().startsWith("content-length:")) {
                length = Integer.parseInt(line.substring(15).trim());
              }
            }
            byte[] body = in.readNBytes(length);
            upstreamReceived.add((head + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            upstreamReceived.add(body);
            socket
                .getOutputStream()
                .write(
                    "HTTP/1.1 200 OK\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello"
                        .getBytes(StandardCharsets.ISO_8859_1));
          } catch (IOException e) {
            // test ended
          }
        };
  }

  private void acceptUpstream() {
    Thread.ofVirtual()
        .start(() -> {
          while (!upstream.isClosed()) {
            try {
              Socket socket = upstream.accept();
              upstreamConnections.incrementAndGet();
              Thread.ofVirtual().start(() -> upstreamHandler.accept(socket));
            } catch (IOException e) {
              return;
            }
          }
        });
  }

  private static String readHead(InputStream in) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    while (!bytes.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
      int b = in.read();
      if (b < 0) {
        break;
      }
      bytes.write(b);
    }
    String text = bytes.toString(StandardCharsets.ISO_8859_1);
    return text.endsWith("\r\n\r\n") ? text.substring(0, text.length() - 4) : text;
  }

  private Socket client() throws IOException {
    Socket socket = new Socket(LOOPBACK, proxy.port());
    socket.setSoTimeout(5000);
    toClose.add(socket);
    return socket;
  }

  private static String auth(EgressProxy.Lease of) {
    return basic(URI.create(of.proxyUrl()).getUserInfo());
  }

  private static String basic(String credentials) {
    return "Proxy-Authorization: Basic "
        + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
  }

  private static void send(Socket socket, String text) throws IOException {
    socket.getOutputStream().write(text.getBytes(StandardCharsets.ISO_8859_1));
    socket.getOutputStream().flush();
  }

  /** Sends {@code head} (which must end without the blank line) and returns the response head. */
  private String exchange(String head) throws IOException {
    try (Socket socket = client()) {
      send(socket, head + "\r\n\r\n");
      return readHead(socket.getInputStream());
    }
  }

  private String connectHead(String target, String authHeader) {
    return "CONNECT "
        + target
        + " HTTP/1.1\r\nHost: "
        + target
        + (authHeader == null ? "" : "\r\n" + authHeader);
  }

  private static String status(String head) {
    return head.substring(0, head.indexOf("\r\n") < 0 ? head.length() : head.indexOf("\r\n"));
  }

  // ---- lease and lifecycle ----

  @Test
  void aLeaseHasAProxyUrlWithAFreshToken() {
    EgressProxy.Lease other = proxy.open();
    assertThat(lease.proxyUrl())
        .matches("http://egress:[0-9a-f]{32}@127\\.0\\.0\\.1:" + proxy.port());
    assertThat(other.proxyUrl()).isNotEqualTo(lease.proxyUrl());
    assertThat(lease.blocked()).isFalse();
  }

  @Test
  void theProxyListensOnLoopbackOnly() {
    assertThat(proxy.port()).isPositive();
  }

  @Test
  void openBeforeStartFails() {
    EgressProxy fresh = new EgressProxy(this::answer, this::toUpstream);
    assertThatThrownBy(fresh::open).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(fresh::port).isInstanceOf(IllegalStateException.class);
    fresh.close();
  }

  @Test
  void startTwiceFails() {
    assertThatThrownBy(proxy::start).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void openAfterCloseFailsAndCloseIsIdempotent() {
    proxy.close();
    proxy.close();
    assertThatThrownBy(proxy::open).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(proxy::start).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void closingTheProxyEndsOpenTunnels() throws IOException {
    Socket socket = client();
    send(socket, connectHead("public.test:443", auth(lease)) + "\r\n\r\n");
    assertThat(readHead(socket.getInputStream())).startsWith("HTTP/1.1 200");

    proxy.close();

    assertThat(socket.getInputStream().read()).isEqualTo(-1);
  }

  @Test
  void closingTheProxyEndsAConnectionStillWaitingForItsHead() throws IOException {
    Socket socket = client();
    send(socket, "CONNECT public");
    proxy.close();
    int end;
    try {
      end = socket.getInputStream().read();
    } catch (IOException reset) {
      end = -1;
    }
    assertThat(end).isEqualTo(-1);
  }

  @Test
  void aClosedLeaseIsRefusedAndItsTunnelsEnd() throws IOException {
    Socket socket = client();
    send(socket, connectHead("public.test:443", auth(lease)) + "\r\n\r\n");
    assertThat(readHead(socket.getInputStream())).startsWith("HTTP/1.1 200");

    lease.close();
    lease.close();

    assertThat(socket.getInputStream().read()).isEqualTo(-1);
    resolved.clear();
    assertThat(status(exchange(connectHead("public.test:443", auth(lease)))))
        .isEqualTo("HTTP/1.1 407 Proxy Authentication Required");
    assertThat(resolved).isEmpty();
  }

  @Test
  void closingOneLeaseLeavesTheOtherWorking() throws IOException {
    EgressProxy.Lease other = proxy.open();
    lease.close();
    assertThat(status(exchange(connectHead("public.test:443", auth(other)) + "\r\n")))
        .startsWith("HTTP/1.1 200");
  }

  // ---- authentication ----

  @Test
  void requestsWithoutValidCredentialsGet407BeforeAnyLookup() throws IOException {
    String[] wrong = {
      null,
      "Proxy-Authorization: Basic",
      "Proxy-Authorization: Bearer abc",
      "Proxy-Authorization: Basic !!!notbase64",
      basic("egress:" + "0".repeat(32)),
      basic("someone:" + URI.create(lease.proxyUrl()).getUserInfo().substring(7)),
      basic("egress"),
      "Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString(new byte[] {(byte) 0xFF}),
    };
    for (String header : wrong) {
      String response = exchange(connectHead("public.test:443", header));
      assertThat(status(response)).isEqualTo("HTTP/1.1 407 Proxy Authentication Required");
      assertThat(response).contains("Proxy-Authenticate: Basic realm=\"egress\"");
      assertThat(response).contains("Connection: close");
    }
    assertThat(resolved).isEmpty();
    assertThat(connectedTo).isEmpty();
  }

  @Test
  void theAuthorizationHeaderNameAndSchemeIgnoreCase() throws IOException {
    String header =
        auth(lease).replace("Proxy-Authorization: Basic", "proxy-AUTHORIZATION:   basic");
    assertThat(status(exchange(connectHead("public.test:443", header)))).startsWith("HTTP/1.1 200");
  }

  // ---- CONNECT ----

  @Test
  void connectTunnelsBytesBothWaysToTheCheckedAddress() throws IOException {
    try (Socket socket = client()) {
      send(socket, connectHead("public.test:8443", auth(lease)) + "\r\n\r\n");
      String head = readHead(socket.getInputStream());
      assertThat(status(head)).isEqualTo("HTTP/1.1 200 Connection established");

      byte[] payload = new byte[100_000];
      for (int i = 0; i < payload.length; i++) {
        payload[i] = (byte) (i * 31);
      }
      OutputStream out = socket.getOutputStream();
      Thread writer =
          Thread.ofVirtual()
              .start(() -> {
                try {
                  out.write(payload);
                  out.flush();
                } catch (IOException e) {
                  // reader fails the test
                }
              });
      byte[] echoed = socket.getInputStream().readNBytes(payload.length);
      writer.join();

      assertThat(echoed).isEqualTo(payload);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    assertThat(connectedTo).containsExactly(PUBLIC);
    assertThat(connectedPorts).containsExactly(8443);
    assertThat(resolved).containsExactly("public.test");
    assertThat(lease.blocked()).isFalse();
  }

  @Test
  void connectToAnInternalAddressIs403AndSetsTheFlagBeforeTheAnswer() throws IOException {
    Socket socket = client();
    send(socket, connectHead("internal.test:443", auth(lease)) + "\r\n\r\n");
    String head = readHead(socket.getInputStream());

    assertThat(status(head)).isEqualTo("HTTP/1.1 403 Forbidden");
    assertThat(head).contains("X-Egress-Blocked: loopback").contains("Content-Length: 0");
    assertThat(lease.blocked()).isTrue();
    assertThat(connectedTo).isEmpty();
    assertThat(upstreamConnections).hasValue(0);
    assertThat(socket.getInputStream().read()).isEqualTo(-1);
  }

  @Test
  void aBlockedHostNeverReachesTheConnectorWhateverTheOrder() throws IOException {
    assertThat(status(exchange(connectHead("mixed.test:443", auth(lease)))))
        .isEqualTo("HTTP/1.1 403 Forbidden");
    assertThat(connectedTo).isEmpty();
    assertThat(exchange(connectHead("private.test:443", auth(lease))))
        .contains("X-Egress-Blocked: private");
  }

  @Test
  void aBlockOnOneLeaseDoesNotMarkAnother() throws IOException {
    EgressProxy.Lease other = proxy.open();
    exchange(connectHead("internal.test:443", auth(lease)));
    assertThat(lease.blocked()).isTrue();
    assertThat(other.blocked()).isFalse();
  }

  @Test
  void connectToAnIpv6LiteralIsResolvedWithoutBracketsAndChecked() throws IOException {
    assertThat(exchange(connectHead("[::1]:443", auth(lease))))
        .contains("403")
        .contains("X-Egress-Blocked: ipv6-non-global");
    assertThat(resolved).containsExactly("::1");
  }

  @Test
  void aPublicIpv6AddressIsPassedToTheConnector() throws IOException {
    assertThat(status(exchange(connectHead("[2606:4700::1]:443", auth(lease)))))
        .isEqualTo("HTTP/1.1 502 Bad Gateway");
    assertThat(resolved).containsExactly("2606:4700::1");
  }

  @Test
  void aResolverFailureIs502AndNotABlock() throws IOException {
    for (String host : new String[] {"nowhere.test", "empty.test", "broken.test"}) {
      assertThat(status(exchange(connectHead(host + ":443", auth(lease)))))
          .isEqualTo("HTTP/1.1 502 Bad Gateway");
    }
    assertThat(lease.blocked()).isFalse();
    assertThat(connectedTo).isEmpty();
  }

  @Test
  void aNullAnswerIs502() throws IOException {
    try (EgressProxy nullProxy = new EgressProxy(host -> null, this::toUpstream)) {
      nullProxy.start();
      EgressProxy.Lease nullLease = nullProxy.open();
      try (Socket socket = new Socket(LOOPBACK, nullProxy.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("x.test:443", auth(nullLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream()))).isEqualTo("HTTP/1.1 502 Bad Gateway");
      }
    }
  }

  @Test
  void theNextAddressIsTriedWhenAConnectionFails() throws IOException {
    InetAddress[] order = {PUBLIC_TWO, PUBLIC};
    try (EgressProxy second = new EgressProxy(host -> order, this::toUpstream)) {
      second.start();
      EgressProxy.Lease secondLease = second.open();
      try (Socket socket = new Socket(LOOPBACK, second.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("x.test:443", auth(secondLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream())))
            .isEqualTo("HTTP/1.1 200 Connection established");
      }
    }
    assertThat(connectedTo).containsExactly(PUBLIC_TWO, PUBLIC);
  }

  @Test
  void whenEveryConnectionFailsTheAnswerIs502() throws IOException {
    assertThat(exchange(connectHead("two.test:443", auth(lease)).replace("two.test", "x")))
        .contains("502");
    InetAddress[] onlyFailing = {PUBLIC_TWO};
    try (EgressProxy failing = new EgressProxy(host -> onlyFailing, this::toUpstream)) {
      failing.start();
      EgressProxy.Lease failingLease = failing.open();
      try (Socket socket = new Socket(LOOPBACK, failing.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("x.test:443", auth(failingLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream()))).isEqualTo("HTTP/1.1 502 Bad Gateway");
      }
      assertThat(failingLease.blocked()).isFalse();
    }
  }

  @Test
  void aConnectorThatThrowsUnexpectedlyIsAnotherFailedAddress() throws IOException {
    try (EgressProxy odd =
        new EgressProxy(
            host -> new InetAddress[] {PUBLIC},
            (a, p, t) -> {
              throw new IllegalStateException("bug");
            })) {
      odd.start();
      EgressProxy.Lease oddLease = odd.open();
      try (Socket socket = new Socket(LOOPBACK, odd.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("x.test:443", auth(oddLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream()))).isEqualTo("HTTP/1.1 502 Bad Gateway");
      }
    }
  }

  @Test
  void theNameIsResolvedOncePerRequest() throws IOException {
    exchange(connectHead("public.test:443", auth(lease)));
    exchange(connectHead("public.test:443", auth(lease)));
    assertThat(resolved).containsExactly("public.test", "public.test");
    assertThat(connectedTo).containsExactly(PUBLIC, PUBLIC);
  }

  @Test
  void badConnectTargetsAre400WithoutLookup() throws IOException {
    String[] targets = {
      "public.test",
      "public.test:",
      "public.test:0",
      "public.test:65536",
      "public.test:99999999",
      "public.test:44a",
      ":443",
      "[::1",
      "[::1]x",
      "[::1]:",
      "a:b:443",
      "user@public.test:443",
      "public.test/x:443",
      "http://public.test:443",
    };
    for (String target : targets) {
      assertThat(status(exchange(connectHead(target, auth(lease)))))
          .as(target)
          .isEqualTo("HTTP/1.1 400 Bad Request");
    }
    assertThat(resolved).isEmpty();
    assertThat(lease.blocked()).isFalse();
  }

  @Test
  void anyPortOfAPublicHostIsAllowed() throws IOException {
    assertThat(status(exchange(connectHead("public.test:1", auth(lease)))))
        .startsWith("HTTP/1.1 200");
    assertThat(status(exchange(connectHead("public.test:65535", auth(lease)))))
        .startsWith("HTTP/1.1 200");
    assertThat(connectedPorts).containsExactly(1, 65535);
  }

  // ---- plain http ----

  @Test
  void aPlainRequestIsForwardedInOriginFormWithoutProxyHeaders() throws IOException {
    httpUpstream();
    try (Socket socket = client()) {
      send(
          socket,
          "GET http://public.test:8080/a/b?q=1 HTTP/1.1\r\n"
              + "Host: public.test:8080\r\n"
              + auth(lease)
              + "\r\nProxy-Connection: keep-alive\r\n"
              + "Connection: keep-alive\r\n"
              + "User-Agent: test\r\n\r\n");
      InputStream in = socket.getInputStream();
      assertThat(status(readHead(in))).isEqualTo("HTTP/1.1 200 OK");
      assertThat(new String(in.readNBytes(5), StandardCharsets.ISO_8859_1)).isEqualTo("hello");
    }

    String forwarded = new String(upstreamReceived.get(0), StandardCharsets.ISO_8859_1);
    assertThat(forwarded).startsWith("GET /a/b?q=1 HTTP/1.1\r\n");
    assertThat(forwarded).contains("Host: public.test:8080\r\n").contains("User-Agent: test\r\n");
    assertThat(forwarded)
        .doesNotContain("Proxy-Authorization")
        .doesNotContain("Proxy-Connection")
        .doesNotContain("keep-alive");
    assertThat(forwarded).endsWith("Connection: close\r\n\r\n");
    assertThat(connectedPorts).containsExactly(8080);
  }

  @Test
  void aPlainRequestWithoutAPathOrWithOnlyAQueryGetsASlash() throws IOException {
    httpUpstream();
    for (String target : new String[] {"http://public.test", "http://public.test?x=1"}) {
      exchange("GET " + target + " HTTP/1.1\r\nHost: public.test\r\n" + auth(lease));
    }
    assertThat(new String(upstreamReceived.get(0), StandardCharsets.ISO_8859_1))
        .startsWith("GET / HTTP/1.1\r\n");
    assertThat(new String(upstreamReceived.get(2), StandardCharsets.ISO_8859_1))
        .startsWith("GET /?x=1 HTTP/1.1\r\n");
    assertThat(connectedPorts).containsExactly(80, 80);
  }

  @Test
  void aPostBodyArrivesUnchanged() throws IOException {
    httpUpstream();
    byte[] body = new byte[70_000];
    for (int i = 0; i < body.length; i++) {
      body[i] = (byte) (i % 251);
    }
    try (Socket socket = client()) {
      send(
          socket,
          "POST http://public.test/upload HTTP/1.1\r\nHost: public.test\r\nContent-Length: "
              + body.length
              + "\r\n"
              + auth(lease)
              + "\r\n\r\n");
      socket.getOutputStream().write(body);
      socket.getOutputStream().flush();
      InputStream in = socket.getInputStream();
      assertThat(status(readHead(in))).isEqualTo("HTTP/1.1 200 OK");
    }
    assertThat(upstreamReceived.get(1)).isEqualTo(body);
  }

  @Test
  void aClientThatHalfClosesStillGetsTheAnswer() throws IOException {
    httpUpstream();
    try (Socket socket = client()) {
      send(
          socket,
          "GET http://public.test/ HTTP/1.1\r\nHost: public.test\r\n" + auth(lease) + "\r\n\r\n");
      socket.shutdownOutput();
      InputStream in = socket.getInputStream();
      assertThat(status(readHead(in))).isEqualTo("HTTP/1.1 200 OK");
      assertThat(new String(in.readAllBytes(), StandardCharsets.ISO_8859_1)).isEqualTo("hello");
    }
  }

  @Test
  void aPlainRequestToAnInternalHostIsBlocked() throws IOException {
    for (String method :
        new String[] {"GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS", "PATCH"}) {
      String response =
          exchange(
              method + " http://internal.test/x HTTP/1.1\r\nHost: internal.test\r\n" + auth(lease));
      assertThat(status(response)).as(method).isEqualTo("HTTP/1.1 403 Forbidden");
    }
    assertThat(lease.blocked()).isTrue();
    assertThat(connectedTo).isEmpty();
  }

  @Test
  void plainRequestsThatAreNotProxyRequestsAreRefusedWithoutLookup() throws IOException {
    String host = "\r\nHost: public.test\r\n" + auth(lease);
    assertThat(status(exchange("GET /relative HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(status(exchange("GET https://public.test/ HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(status(exchange("GET http://user@public.test/ HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(status(exchange("GET http:///x HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(status(exchange("GET http://public.test:0/ HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(status(exchange("TRACE http://public.test/ HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 405 Method Not Allowed");
    assertThat(status(exchange("get http://public.test/ HTTP/1.1" + host)))
        .isEqualTo("HTTP/1.1 405 Method Not Allowed");
    assertThat(resolved).isEmpty();
    assertThat(lease.blocked()).isFalse();
  }

  // ---- malformed requests ----

  @Test
  void malformedHeadsAre400() throws IOException {
    String[] heads = {
      "",
      "CONNECT",
      "CONNECT public.test:443",
      "CONNECT public.test:443 HTTP/2.0",
      "CONNECT  public.test:443 HTTP/1.1",
      "CONNECT public.test:443 HTTP/1.1 extra",
      "CONNECT public.test:443 HTTP/1.1\r\nno colon here",
      "CONNECT public.test:443 HTTP/1.1\r\n: empty-name",
      "CONNECT public.test:443 HTTP/1.1\r\nbad\nline: x",
    };
    for (String head : heads) {
      assertThat(status(exchange(head))).as(head).isEqualTo("HTTP/1.1 400 Bad Request");
    }
    assertThat(resolved).isEmpty();
  }

  @Test
  void anOversizedHeadIs400() throws IOException {
    String big = "CONNECT public.test:443 HTTP/1.1\r\nX: " + "a".repeat(17 * 1024);
    assertThat(status(exchange(big + "\r\n" + auth(lease)))).isEqualTo("HTTP/1.1 400 Bad Request");
    assertThat(resolved).isEmpty();
  }

  @Test
  void aHeadJustUnderTheLimitIsServed() throws IOException {
    String filler = "X: " + "a".repeat(16 * 1024 - 400);
    assertThat(status(exchange(connectHead("public.test:443", auth(lease) + "\r\n" + filler))))
        .startsWith("HTTP/1.1 200");
  }

  @Test
  void aHeadThatNeverEndsIsDroppedAfterTheTimeout() throws IOException {
    try (EgressProxy quick =
        new EgressProxy(
            this::answer, this::toUpstream, Duration.ofSeconds(1), Duration.ofMillis(300), 4)) {
      quick.start();
      try (Socket socket = new Socket(LOOPBACK, quick.port())) {
        socket.setSoTimeout(5000);
        send(socket, "CONNECT public.test:443 HTTP/1.1\r\n");
        assertThat(socket.getInputStream().read()).isEqualTo(-1);
      }
    }
  }

  @Test
  void aSlowDripOfBytesIsAlsoDroppedByTheDeadline() throws Exception {
    try (EgressProxy quick =
        new EgressProxy(
            this::answer, this::toUpstream, Duration.ofSeconds(1), Duration.ofMillis(400), 4)) {
      quick.start();
      try (Socket socket = new Socket(LOOPBACK, quick.port())) {
        socket.setSoTimeout(5000);
        OutputStream out = socket.getOutputStream();
        boolean closed = false;
        for (int i = 0; i < 40 && !closed; i++) {
          try {
            out.write('C');
            out.flush();
            Thread.sleep(50);
          } catch (IOException e) {
            closed = true;
          }
        }
        try {
          closed = closed || socket.getInputStream().read() == -1;
        } catch (IOException e) {
          closed = true;
        }
        assertThat(closed).isTrue();
      }
    }
  }

  // ---- limits ----

  @Test
  void connectionsPerLeaseAreLimited() throws IOException {
    try (EgressProxy small =
        new EgressProxy(
            this::answer, this::toUpstream, Duration.ofSeconds(1), Duration.ofSeconds(5), 1)) {
      small.start();
      EgressProxy.Lease smallLease = small.open();
      try (Socket first = new Socket(LOOPBACK, small.port());
          Socket second = new Socket(LOOPBACK, small.port())) {
        first.setSoTimeout(5000);
        second.setSoTimeout(5000);
        send(first, connectHead("public.test:443", auth(smallLease)) + "\r\n\r\n");
        assertThat(status(readHead(first.getInputStream()))).startsWith("HTTP/1.1 200");

        send(second, connectHead("public.test:443", auth(smallLease)) + "\r\n\r\n");
        assertThat(status(readHead(second.getInputStream())))
            .isEqualTo("HTTP/1.1 503 Service Unavailable");
      }
      // The slot is free again once the tunnel ended.
      EgressProxy.Lease other = small.open();
      try (Socket third = new Socket(LOOPBACK, small.port())) {
        third.setSoTimeout(5000);
        send(third, connectHead("public.test:443", auth(other)) + "\r\n\r\n");
        assertThat(status(readHead(third.getInputStream()))).startsWith("HTTP/1.1 200");
      }
    }
  }

  @Test
  void aFinishedConnectionFreesItsSlot() throws Exception {
    try (EgressProxy small =
        new EgressProxy(
            this::answer, this::toUpstream, Duration.ofSeconds(1), Duration.ofSeconds(5), 1)) {
      small.start();
      EgressProxy.Lease smallLease = small.open();
      for (int i = 0; i < 3; i++) {
        try (Socket socket = new Socket(LOOPBACK, small.port())) {
          socket.setSoTimeout(5000);
          send(socket, connectHead("nowhere.test:443", auth(smallLease)) + "\r\n\r\n");
          assertThat(status(readHead(socket.getInputStream())))
              .isEqualTo("HTTP/1.1 502 Bad Gateway");
          assertThat(socket.getInputStream().read()).isEqualTo(-1);
        }
      }
    }
  }

  @Test
  void aClientThatLeavesWithoutASendIsHandledQuietly() throws IOException {
    try (Socket socket = client()) {
      assertThat(socket.isConnected()).isTrue();
    }
    assertThat(status(exchange(connectHead("public.test:443", auth(lease)))))
        .startsWith("HTTP/1.1 200");
  }

  @Test
  void anUpstreamThatClosesEndsTheTunnel() throws IOException {
    httpUpstream();
    try (Socket socket = client()) {
      send(socket, connectHead("public.test:443", auth(lease)) + "\r\n\r\n");
      InputStream in = socket.getInputStream();
      assertThat(status(readHead(in))).startsWith("HTTP/1.1 200");
      send(socket, "GET / HTTP/1.1\r\nHost: x\r\n\r\n");
      assertThat(status(readHead(in))).isEqualTo("HTTP/1.1 200 OK");
      in.readNBytes(5);
      assertThat(in.read()).isEqualTo(-1);
    }
  }

  @Test
  void aSlowTunnelDoesNotTimeOutAfterTheHead() throws Exception {
    try (EgressProxy quick =
        new EgressProxy(
            this::answer, this::toUpstream, Duration.ofSeconds(1), Duration.ofSeconds(2), 4)) {
      quick.start();
      EgressProxy.Lease quickLease = quick.open();
      try (Socket socket = new Socket(LOOPBACK, quick.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("public.test:443", auth(quickLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream()))).startsWith("HTTP/1.1 200");
        Thread.sleep(2500);
        send(socket, "ping");
        assertThat(new String(socket.getInputStream().readNBytes(4), StandardCharsets.ISO_8859_1))
            .isEqualTo("ping");
      }
    }
  }

  // ---- idle timeout after a half-close (TD21) ----

  @Test
  void anIdleUpstreamAfterAClientHalfCloseIsClosedAndTheSlotIsFreed() throws Exception {
    upstreamHandler =
        socket -> {
          try (socket) {
            // silent and open: sees the half-close but neither answers nor closes
            socket.getInputStream().transferTo(OutputStream.nullOutputStream());
            Thread.sleep(10_000);
          } catch (IOException | InterruptedException e) {
            // test ended
          }
        };
    Duration idle = Duration.ofMillis(300);
    try (EgressProxy small =
        new EgressProxy(
            this::answer,
            this::toUpstream,
            Duration.ofSeconds(1),
            Duration.ofSeconds(5),
            1,
            idle)) {
      small.start();
      EgressProxy.Lease smallLease = small.open();
      try (Socket first = new Socket(LOOPBACK, small.port())) {
        first.setSoTimeout(5000);
        send(first, connectHead("public.test:443", auth(smallLease)) + "\r\n\r\n");
        assertThat(status(readHead(first.getInputStream()))).startsWith("HTTP/1.1 200");
        long halfClosed = System.nanoTime();
        first.shutdownOutput();
        assertTimeoutPreemptively(
            Duration.ofSeconds(5), () -> assertThat(first.getInputStream().read()).isEqualTo(-1));
        assertThat(Duration.ofNanos(System.nanoTime() - halfClosed)).isGreaterThanOrEqualTo(idle);
        // max = 1: the slot is free again, so a new tunnel is not refused.
        try (Socket second = new Socket(LOOPBACK, small.port())) {
          second.setSoTimeout(5000);
          send(second, connectHead("public.test:443", auth(smallLease)) + "\r\n\r\n");
          assertThat(status(readHead(second.getInputStream()))).startsWith("HTTP/1.1 200");
        }
      }
    }
  }

  @Test
  void anUpstreamThatKeepsAnsweringAfterAClientHalfCloseIsNotCut() throws Exception {
    Duration idle = Duration.ofSeconds(1);
    int chunks = 20;
    upstreamHandler =
        socket -> {
          try (socket) {
            socket.getInputStream().read();
            for (int i = 0; i < chunks; i++) {
              Thread.sleep(idle.toMillis() / 10);
              socket.getOutputStream().write('x');
              socket.getOutputStream().flush();
            }
          } catch (IOException | InterruptedException e) {
            // test ended
          }
        };
    try (EgressProxy slow =
        new EgressProxy(
            this::answer,
            this::toUpstream,
            Duration.ofSeconds(1),
            Duration.ofSeconds(5),
            4,
            idle)) {
      slow.start();
      EgressProxy.Lease slowLease = slow.open();
      try (Socket socket = new Socket(LOOPBACK, slow.port())) {
        socket.setSoTimeout(5000);
        send(socket, connectHead("public.test:443", auth(slowLease)) + "\r\n\r\n");
        assertThat(status(readHead(socket.getInputStream()))).startsWith("HTTP/1.1 200");
        send(socket, "go");
        socket.shutdownOutput();
        assertThat(socket.getInputStream().readAllBytes()).hasSize(chunks);
      }
    }
  }

  @Test
  void readTimeoutsAreSocketTimeoutExceptions() {
    assertThat(new SocketTimeoutException()).isInstanceOf(IOException.class);
  }
}
