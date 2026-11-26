package com.video2podcast.media;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Name lookup. A seam so tests can answer names without real DNS. */
@FunctionalInterface
public interface HostResolver {

  /**
   * Every address of {@code host}; an IP literal is returned as itself without a lookup.
   *
   * @throws UnknownHostException when the name has no address
   */
  InetAddress[] resolve(String host) throws UnknownHostException;

  /** The operating system's resolver. */
  static HostResolver system() {
    return InetAddress::getAllByName;
  }
}
