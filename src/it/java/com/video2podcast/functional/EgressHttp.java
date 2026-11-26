package com.video2podcast.functional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Minimal HTTP/1.1 client: no ambient proxy settings, DNS, redirects or credential retries. */
final class EgressHttp {
  private EgressHttp() {}

  static Socket connect(String proxyUrl) throws IOException {
    URI proxy = URI.create(proxyUrl);
    Socket socket = new Socket();
    socket.connect(new InetSocketAddress("127.0.0.1", proxy.getPort()), 3000);
    socket.setSoTimeout(5000);
    return socket;
  }

  static String authorization(String proxyUrl) {
    return "Basic "
        + Base64.getEncoder()
            .encodeToString(URI.create(proxyUrl).getUserInfo().getBytes(StandardCharsets.UTF_8));
  }

  static Response get(String proxyUrl, String target) throws IOException {
    return request(proxyUrl, "GET", target, new byte[0], authorization(proxyUrl));
  }

  static Response request(String proxyUrl, String method, String target, byte[] body, String auth)
      throws IOException {
    try (Socket socket = connect(proxyUrl)) {
      String host = target.startsWith("http://") ? URI.create(target).getRawAuthority() : target;
      String head =
          method
              + " "
              + target
              + " HTTP/1.1\r\nHost: "
              + host
              + "\r\n"
              + (auth == null ? "" : "Proxy-Authorization: " + auth + "\r\n")
              + "Proxy-Connection: keep-alive\r\nConnection: close\r\nContent-Length: "
              + body.length
              + "\r\n\r\n";
      socket.getOutputStream().write(head.getBytes(StandardCharsets.ISO_8859_1));
      socket.getOutputStream().write(body);
      socket.getOutputStream().flush();
      return read(socket.getInputStream());
    }
  }

  static String readHead(InputStream input) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    int ending = 0;
    while (bytes.size() < 32 * 1024) {
      int b = input.read();
      if (b < 0) throw new IOException("EOF before complete HTTP response head");
      bytes.write(b);
      ending = (ending << 8) | b;
      if (ending == 0x0d0a0d0a) {
        return bytes.toString(StandardCharsets.ISO_8859_1);
      }
    }
    throw new IOException("Oversized response head");
  }

  static Response read(InputStream input) throws IOException {
    String head = readHead(input);
    return new Response(Integer.parseInt(head.split(" ")[1]), head, input.readAllBytes());
  }

  record Response(int status, String head, byte[] body) {
    String header(String name) {
      return head.lines()
          .filter(line -> line.regionMatches(true, 0, name + ":", 0, name.length() + 1))
          .map(line -> line.substring(line.indexOf(':') + 1).trim())
          .findFirst()
          .orElse("");
    }
  }
}
