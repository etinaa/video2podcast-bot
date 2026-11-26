package com.video2podcast.media;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;

/**
 * The only way the egress proxy opens a connection. It gets an address that already passed the
 * check and never resolves a name.
 */
@FunctionalInterface
public interface UpstreamConnector {

  /** Opens a TCP connection to exactly {@code checked}:{@code port}. */
  Socket connect(InetAddress checked, int port, Duration timeout) throws IOException;

  /** A plain socket to exactly that address. */
  @SuppressFBWarnings(
      value = "UNENCRYPTED_SOCKET",
      justification =
          "The proxy copies bytes between yt-dlp and the upstream. A TLS session runs inside the"
              + " CONNECT tunnel, so nothing is sent unencrypted that yt-dlp had encrypted.")
  static UpstreamConnector direct() {
    return (checked, port, timeout) -> {
      Socket socket = new Socket();
      try {
        socket.connect(new InetSocketAddress(checked, port), (int) timeout.toMillis());
        return socket;
      } catch (IOException | RuntimeException e) {
        try {
          socket.close();
        } catch (IOException suppressed) {
          e.addSuppressed(suppressed);
        }
        throw e;
      }
    };
  }
}
