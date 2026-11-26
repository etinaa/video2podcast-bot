package com.video2podcast.media;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A small HTTP proxy on 127.0.0.1 that every yt-dlp run must use. It resolves the host name itself,
 * checks every address against {@link AddressPolicy} and connects to the address it checked, so
 * yt-dlp never resolves a target name (no rebinding window) and each redirect is a new checked
 * request. Only {@code CONNECT} and plain {@code http://} requests are served; the bytes of a
 * tunnel are not looked at.
 */
@SuppressWarnings("PMD.CloseResource") // sockets are tracked by the lease and closed by it
public class EgressProxy implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(EgressProxy.class);

  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
  static final Duration HEAD_TIMEOUT = Duration.ofSeconds(10);
  static final Duration IDLE_TIMEOUT = Duration.ofSeconds(30);
  static final int MAX_CONNECTIONS_PER_LEASE = 64;
  private static final int MAX_HEAD_BYTES = 16 * 1024;
  private static final int BUFFER_BYTES = 16 * 1024;
  private static final int BACKLOG = 128;
  private static final String CRLF = "\r\n";
  private static final String USER = "egress";
  private static final int TOKEN_BYTES = 16;
  private static final Set<String> FORWARDED_METHODS =
      Set.of("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS", "PATCH");
  private static final Set<String> DROPPED_HEADERS =
      Set.of("proxy-authorization", "proxy-connection", "connection");

  private final HostResolver resolver;
  private final UpstreamConnector connector;
  private final Duration connectTimeout;
  private final Duration headTimeout;
  private final int maxConnections;
  private final Duration idleTimeout;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, Lease> leases = new ConcurrentHashMap<>();
  private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicReference<ServerSocket> server = new AtomicReference<>();

  public EgressProxy(HostResolver resolver, UpstreamConnector connector) {
    this(resolver, connector, CONNECT_TIMEOUT, HEAD_TIMEOUT, MAX_CONNECTIONS_PER_LEASE);
  }

  EgressProxy(
      HostResolver resolver,
      UpstreamConnector connector,
      Duration connectTimeout,
      Duration headTimeout,
      int maxConnections) {
    this(resolver, connector, connectTimeout, headTimeout, maxConnections, IDLE_TIMEOUT);
  }

  EgressProxy(
      HostResolver resolver,
      UpstreamConnector connector,
      Duration connectTimeout,
      Duration headTimeout,
      int maxConnections,
      Duration idleTimeout) {
    this.idleTimeout = idleTimeout;
    this.resolver = resolver;
    this.connector = connector;
    this.connectTimeout = connectTimeout;
    this.headTimeout = headTimeout;
    this.maxConnections = maxConnections;
  }

  /** Binds 127.0.0.1 on a free port and starts accepting. */
  @SuppressFBWarnings(
      value = "UNENCRYPTED_SERVER_SOCKET",
      justification =
          "A forward proxy on the loopback interface only. HTTPS traffic is a CONNECT tunnel and"
              + " stays encrypted end to end; the proxy never terminates TLS.")
  public void start() throws IOException {
    if (server.get() != null || closed.get()) {
      throw new IllegalStateException("The egress proxy was already started");
    }
    ServerSocket socket =
        new ServerSocket(0, BACKLOG, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    server.set(socket);
    Thread.ofVirtual().name("egress-accept").start(() -> acceptLoop(socket));
  }

  /** The bound port; valid after {@link #start()}. */
  public int port() {
    ServerSocket socket = server.get();
    if (socket == null) {
      throw new IllegalStateException("The egress proxy is not started");
    }
    return socket.getLocalPort();
  }

  /**
   * A new run with a fresh random token. Closing the lease invalidates the token and closes every
   * socket the lease still holds.
   *
   * @throws IllegalStateException when the proxy is not started or already closed
   */
  public Lease open() {
    if (server.get() == null || closed.get()) {
      throw new IllegalStateException("The egress proxy is not running");
    }
    byte[] raw = new byte[TOKEN_BYTES];
    random.nextBytes(raw);
    Lease lease = new Lease(this, HexFormat.of().formatHex(raw), maxConnections);
    leases.put(lease.token, lease);
    if (closed.get()) {
      lease.close();
      throw new IllegalStateException("The egress proxy is not running");
    }
    return lease;
  }

  /** Stops accepting and closes every lease and connection. */
  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    ServerSocket socket = server.get();
    if (socket != null) {
      closeQuietly(socket);
    }
    for (Lease lease : List.copyOf(leases.values())) {
      lease.close();
    }
    for (Socket client : clients) {
      closeQuietly(client);
    }
  }

  /** One yt-dlp run's right to use the proxy. */
  public static final class Lease implements AutoCloseable {

    private final EgressProxy owner;
    private final String token;
    private final int maxConnections;
    private final AtomicBoolean blocked = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicInteger connections = new AtomicInteger();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();

    private Lease(EgressProxy owner, String token, int maxConnections) {
      this.owner = owner;
      this.token = token;
      this.maxConnections = maxConnections;
    }

    /** {@code http://egress:<token>@127.0.0.1:<port>}. */
    public String proxyUrl() {
      return "http://" + USER + ":" + token + "@127.0.0.1:" + owner.port();
    }

    /** True once any request of this lease was refused for an internal address. */
    public boolean blocked() {
      return blocked.get();
    }

    @Override
    public void close() {
      if (closed.compareAndSet(false, true)) {
        owner.leases.remove(token);
        for (Socket socket : sockets) {
          closeQuietly(socket);
        }
        sockets.clear();
      }
    }

    private boolean acquire() {
      if (connections.incrementAndGet() > maxConnections) {
        connections.decrementAndGet();
        return false;
      }
      return true;
    }

    private void release() {
      connections.decrementAndGet();
    }

    /** False (and the socket is closed) when the lease is already closed. */
    private boolean track(Socket socket) {
      sockets.add(socket);
      if (closed.get()) {
        sockets.remove(socket);
        closeQuietly(socket);
        return false;
      }
      return true;
    }

    private void untrack(Socket socket) {
      sockets.remove(socket);
    }
  }

  // ---- accepting ----

  private void acceptLoop(ServerSocket socket) {
    while (!closed.get()) {
      try {
        Socket client = socket.accept();
        clients.add(client);
        if (closed.get()) {
          clients.remove(client);
          closeQuietly(client);
          return;
        }
        Thread.ofVirtual().name("egress-conn").start(() -> serve(client));
      } catch (IOException e) {
        if (!closed.get()) {
          LOG.error("The egress proxy stopped accepting connections", e);
        }
        return;
      }
    }
  }

  private void serve(Socket client) {
    Lease lease = null;
    try {
      client.setSoTimeout((int) headTimeout.toMillis());
      InputStream in = new BufferedInputStream(client.getInputStream(), BUFFER_BYTES);
      OutputStream out = client.getOutputStream();
      Head head = readHead(in);
      if (head == null) {
        respond(out, 400, "Bad Request", null);
        return;
      }
      lease = authenticate(head);
      if (lease == null) {
        respond(
            out,
            407,
            "Proxy Authentication Required",
            "Proxy-Authenticate: Basic realm=\"egress\"");
        return;
      }
      if (!lease.track(client)) {
        return;
      }
      if (!lease.acquire()) {
        respond(out, 503, "Service Unavailable", null);
        return;
      }
      try {
        handle(lease, client, in, out, head);
      } finally {
        lease.release();
      }
    } catch (IOException | RuntimeException ignored) {
      // The client went away or sent garbage: nothing to answer, nothing to log (no link in logs).
    } finally {
      if (lease != null) {
        lease.untrack(client);
      }
      clients.remove(client);
      closeQuietly(client);
    }
  }

  // ---- request head ----

  private record Head(String method, String target, List<String> headers) {}

  private record Target(String host, int port) {}

  /** The request head, or null when it is malformed or too big. */
  private Head readHead(InputStream in) throws IOException {
    long deadline = System.nanoTime() + headTimeout.toNanos();
    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    int matched = 0;
    while (matched < 4) {
      if (System.nanoTime() > deadline) {
        throw new SocketTimeoutException("request head too slow");
      }
      int b = in.read();
      if (b < 0) {
        throw new IOException("closed before the end of the head");
      }
      if (buffer.size() >= MAX_HEAD_BYTES) {
        return null;
      }
      buffer.write(b);
      boolean expected = b == (matched % 2 == 0 ? '\r' : '\n');
      matched = expected ? matched + 1 : (b == '\r' ? 1 : 0);
    }
    String text = buffer.toString(StandardCharsets.ISO_8859_1);
    String[] lines = text.substring(0, text.length() - 4).split(CRLF, -1);
    String[] request = lines[0].split(" ", -1);
    if (request.length != 3 || !request[2].startsWith("HTTP/1.") || request[0].isEmpty()) {
      return null;
    }
    List<String> headers = new ArrayList<>();
    for (int i = 1; i < lines.length; i++) {
      String line = lines[i];
      if (line.indexOf(':') <= 0 || line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0) {
        return null;
      }
      headers.add(line);
    }
    if (request[1].isEmpty() || request[1].indexOf('\r') >= 0 || request[1].indexOf('\n') >= 0) {
      return null;
    }
    return new Head(request[0], request[1], headers);
  }

  private Lease authenticate(Head head) {
    String value = headerValue(head, "proxy-authorization");
    if (value == null || value.length() < 6 || !value.regionMatches(true, 0, "Basic ", 0, 6)) {
      return null;
    }
    String decoded;
    try {
      decoded =
          new String(Base64.getDecoder().decode(value.substring(6).trim()), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return null;
    }
    String prefix = USER + ":";
    if (!decoded.startsWith(prefix)) {
      return null;
    }
    Lease lease = leases.get(decoded.substring(prefix.length()));
    return lease == null || lease.closed.get() ? null : lease;
  }

  /** The trimmed value of the first header with this lower-case name, or null. */
  private static String headerValue(Head head, String lowerCaseName) {
    return head.headers().stream()
        .filter(line ->
            lowerCaseName.equals(
                line.substring(0, line.indexOf(':')).trim().toLowerCase(Locale.ROOT)))
        .map(line -> line.substring(line.indexOf(':') + 1).trim())
        .findFirst()
        .orElse(null);
  }

  // ---- requests ----

  private void handle(Lease lease, Socket client, InputStream in, OutputStream out, Head head)
      throws IOException {
    if ("CONNECT".equals(head.method())) {
      Target target = parseAuthority(head.target(), -1);
      if (target == null) {
        respond(out, 400, "Bad Request", null);
        return;
      }
      Socket upstream = openUpstream(lease, target, out);
      if (upstream == null) {
        return;
      }
      client.setSoTimeout(0);
      out.write(
          ("HTTP/1.1 200 Connection established" + CRLF + "Connection: close" + CRLF + CRLF)
              .getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
      pump(lease, client, in, out, upstream);
      return;
    }
    if (!FORWARDED_METHODS.contains(head.method())) {
      respond(out, 405, "Method Not Allowed", null);
      return;
    }
    String target = head.target();
    if (!target.regionMatches(true, 0, "http://", 0, 7)) {
      respond(out, 400, "Bad Request", null);
      return;
    }
    String rest = target.substring(7);
    int end = indexOfAny(rest, "/?#");
    String authority = end < 0 ? rest : rest.substring(0, end);
    String path = end < 0 ? "/" : rest.substring(end);
    if (path.charAt(0) != '/') {
      path = "/" + path;
    }
    Target destination = parseAuthority(authority, 80);
    if (destination == null) {
      respond(out, 400, "Bad Request", null);
      return;
    }
    Socket upstream = openUpstream(lease, destination, out);
    if (upstream == null) {
      return;
    }
    client.setSoTimeout(0);
    StringBuilder request =
        new StringBuilder(head.method()).append(' ').append(path).append(" HTTP/1.1").append(CRLF);
    for (String line : head.headers()) {
      String name = line.substring(0, line.indexOf(':')).trim().toLowerCase(Locale.ROOT);
      if (!DROPPED_HEADERS.contains(name)) {
        request.append(line).append(CRLF);
      }
    }
    request.append("Connection: close").append(CRLF).append(CRLF);
    try {
      upstream.getOutputStream().write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
      upstream.getOutputStream().flush();
    } catch (IOException e) {
      closeQuietly(upstream);
      throw e;
    }
    pump(lease, client, in, out, upstream);
  }

  /**
   * Resolves once, checks every address, then connects to an address of that same answer.
   *
   * @return the connected socket, or null after the error response was written
   */
  private Socket openUpstream(Lease lease, Target target, OutputStream out) throws IOException {
    InetAddress[] answer;
    try {
      answer = resolver.resolve(target.host());
    } catch (UnknownHostException | RuntimeException e) {
      respond(out, 502, "Bad Gateway", null);
      return null;
    }
    if (answer == null || answer.length == 0) {
      respond(out, 502, "Bad Gateway", null);
      return null;
    }
    for (InetAddress address : answer) {
      Optional<String> range = AddressPolicy.blockedRange(address);
      if (range.isPresent()) {
        // The flag is set before the 403 is written, so yt-dlp ending right after sees it.
        lease.blocked.set(true);
        if (LOG.isWarnEnabled()) {
          LOG.warn("egress blocked: range={} port={}", range.get(), target.port());
        }
        respond(out, 403, "Forbidden", "X-Egress-Blocked: " + range.get());
        return null;
      }
    }
    for (InetAddress address : answer) {
      Socket upstream = tryConnect(address, target.port());
      if (upstream != null) {
        return lease.track(upstream) ? upstream : null;
      }
    }
    respond(out, 502, "Bad Gateway", null);
    return null;
  }

  private Socket tryConnect(InetAddress address, int port) {
    try {
      return connector.connect(address, port, connectTimeout);
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  /**
   * Copies both ways until either side ends, then closes both. After the client half-closes, the
   * upstream may stay silent for at most the idle timeout; every chunk from it restarts the clock.
   */
  private void pump(Lease lease, Socket client, InputStream in, OutputStream out, Socket upstream) {
    try {
      InputStream fromUpstream = upstream.getInputStream();
      OutputStream toUpstream = upstream.getOutputStream();
      AtomicLong lastDown = new AtomicLong(System.nanoTime());
      Thread down =
          Thread.ofVirtual()
              .name("egress-down")
              .start(() -> {
                copy(fromUpstream, out, lastDown);
                closeQuietly(client);
                closeQuietly(upstream);
              });
      copy(in, toUpstream, null);
      // The client has nothing more to send; the answer may still be on its way.
      upstream.shutdownOutput();
      lastDown.accumulateAndGet(System.nanoTime(), Math::max);
      awaitDown(down, lastDown);
    } catch (IOException ignored) {
      // upstream already closed: fall through to the close
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      closeQuietly(upstream);
      lease.untrack(upstream);
      closeQuietly(client);
    }
  }

  /** Waits until {@code down} ends or the upstream has been silent for the idle timeout. */
  private void awaitDown(Thread down, AtomicLong lastDown) throws InterruptedException {
    long idleNanos = idleTimeout.toNanos();
    while (down.isAlive()) {
      long remaining = idleNanos - (System.nanoTime() - lastDown.get());
      if (remaining <= 0) {
        LOG.debug("Closing a half-closed tunnel after the idle timeout");
        return;
      }
      down.join(Duration.ofNanos(remaining));
    }
  }

  private static void copy(InputStream from, OutputStream to, AtomicLong lastRead) {
    byte[] buffer = new byte[BUFFER_BYTES];
    try {
      int n;
      while ((n = from.read(buffer)) >= 0) {
        if (lastRead != null) {
          lastRead.set(System.nanoTime());
        }
        to.write(buffer, 0, n);
        to.flush();
      }
    } catch (IOException ignored) {
      // either side closed
    }
  }

  // ---- helpers ----

  private static void respond(OutputStream out, int code, String reason, String extraHeader)
      throws IOException {
    StringBuilder text =
        new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason).append(CRLF);
    if (extraHeader != null) {
      text.append(extraHeader).append(CRLF);
    }
    text.append("Content-Length: 0")
        .append(CRLF)
        .append("Connection: close")
        .append(CRLF)
        .append(CRLF);
    out.write(text.toString().getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
  }

  /** {@code host[:port]} or {@code [v6][:port]}; a negative default means the port is required. */
  private static Target parseAuthority(String authority, int defaultPort) {
    if (authority.isEmpty() || authority.indexOf('@') >= 0 || hasForbiddenChar(authority)) {
      return null;
    }
    String host;
    String portText;
    if (authority.charAt(0) == '[') {
      int close = authority.indexOf(']');
      if (close < 0) {
        return null;
      }
      host = authority.substring(1, close);
      String after = authority.substring(close + 1);
      if (after.isEmpty()) {
        portText = null;
      } else if (after.charAt(0) == ':') {
        portText = after.substring(1);
      } else {
        return null;
      }
    } else {
      int colon = authority.lastIndexOf(':');
      host = colon < 0 ? authority : authority.substring(0, colon);
      portText = colon < 0 ? null : authority.substring(colon + 1);
      if (host.indexOf(':') >= 0) {
        return null;
      }
    }
    if (host.isEmpty()) {
      return null;
    }
    int port = defaultPort;
    if (portText != null) {
      if (portText.isEmpty()
          || portText.length() > 5
          || !portText.chars().allMatch(c -> c >= '0' && c <= '9')) {
        return null;
      }
      port = Integer.parseInt(portText);
    }
    return port < 1 || port > 65535 ? null : new Target(host, port);
  }

  private static boolean hasForbiddenChar(String text) {
    return text.codePoints()
        .anyMatch(c ->
            Character.isWhitespace(c)
                || Character.isISOControl(c)
                || c == '/'
                || c == '?'
                || c == '#');
  }

  private static int indexOfAny(String text, String chars) {
    for (int i = 0; i < text.length(); i++) {
      if (chars.indexOf(text.charAt(i)) >= 0) {
        return i;
      }
    }
    return -1;
  }

  private static void closeQuietly(AutoCloseable closeable) {
    try {
      closeable.close();
    } catch (Exception ignored) {
      // already closed
    }
  }
}
