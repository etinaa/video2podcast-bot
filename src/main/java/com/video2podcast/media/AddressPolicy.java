package com.video2podcast.media;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Objects;
import java.util.Optional;

/**
 * The single list of address ranges that yt-dlp must never reach. The decision is made on the
 * resolved {@link InetAddress}, never on how a host was written. IPv4 is a block list, IPv6 an
 * allow-list: only global unicast {@code 2000::/3} passes, minus a few special blocks.
 */
public final class AddressPolicy {

  private static final String IPV6_NON_GLOBAL = "ipv6-non-global";
  private static final int IPV4_LENGTH = 4;
  private static final int IPV6_LENGTH = 16;

  /** An IPv4 block: network address as an int, prefix length, name. */
  private record V4(int network, int bits, String name) {
    boolean contains(int address) {
      int mask = bits == 0 ? 0 : -1 << (32 - bits);
      return (address & mask) == (network & mask);
    }
  }

  private static final V4[] IPV4_BLOCKS = {
    v4(0, 0, 0, 0, 8, "this-network"),
    v4(10, 0, 0, 0, 8, "private"),
    v4(100, 64, 0, 0, 10, "cgnat"),
    v4(127, 0, 0, 0, 8, "loopback"),
    v4(169, 254, 0, 0, 16, "link-local"),
    v4(172, 16, 0, 0, 12, "private"),
    v4(192, 0, 0, 0, 24, "ietf-protocol"),
    v4(192, 0, 2, 0, 24, "documentation"),
    v4(192, 88, 99, 0, 24, "6to4-relay"),
    v4(192, 168, 0, 0, 16, "private"),
    v4(198, 18, 0, 0, 15, "benchmark"),
    v4(198, 51, 100, 0, 24, "documentation"),
    v4(203, 0, 113, 0, 24, "documentation"),
    v4(224, 0, 0, 0, 4, "multicast"),
    v4(240, 0, 0, 0, 4, "reserved"),
  };

  private AddressPolicy() {}

  private static V4 v4(int a, int b, int c, int d, int bits, String name) {
    return new V4((a << 24) | (b << 16) | (c << 8) | d, bits, name);
  }

  /**
   * Which blocked range {@code address} is in.
   *
   * @return empty when the address is public, otherwise the range name
   */
  public static Optional<String> blockedRange(InetAddress address) {
    Objects.requireNonNull(address, "address");
    byte[] bytes = address.getAddress();
    if (bytes.length == IPV4_LENGTH) {
      return blockedV4(bytes, 0);
    }
    if (bytes.length != IPV6_LENGTH) {
      return Optional.of(IPV6_NON_GLOBAL);
    }
    if (address instanceof Inet6Address v6
        && (v6.getScopeId() != 0 || v6.getScopedInterface() != null)) {
      return Optional.of(IPV6_NON_GLOBAL);
    }
    if (hasZeroPrefix(bytes)) {
      // ::ffff:a.b.c.d is IPv4 in disguise. ::a.b.c.d (deprecated) is never routed: blocked.
      boolean mapped = (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
      return mapped ? blockedV4(bytes, 12) : Optional.of(IPV6_NON_GLOBAL);
    }
    return blockedV6(bytes);
  }

  /** True when {@link #blockedRange} is empty. */
  public static boolean isPublic(InetAddress address) {
    return blockedRange(address).isEmpty();
  }

  /** First 10 bytes zero and the next two either {@code 0000} or {@code ffff}. */
  private static boolean hasZeroPrefix(byte[] bytes) {
    for (int i = 0; i < 10; i++) {
      if (bytes[i] != 0) {
        return false;
      }
    }
    boolean compatible = bytes[10] == 0 && bytes[11] == 0;
    boolean mapped = (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    return compatible || mapped;
  }

  private static Optional<String> blockedV4(byte[] bytes, int offset) {
    int value =
        ((bytes[offset] & 0xFF) << 24)
            | ((bytes[offset + 1] & 0xFF) << 16)
            | ((bytes[offset + 2] & 0xFF) << 8)
            | (bytes[offset + 3] & 0xFF);
    for (V4 block : IPV4_BLOCKS) {
      if (block.contains(value)) {
        return Optional.of(block.name());
      }
    }
    return Optional.empty();
  }

  private static Optional<String> blockedV6(byte[] b) {
    if ((b[0] & 0xE0) != 0x20) {
      return Optional.of(IPV6_NON_GLOBAL);
    }
    int b0 = b[0] & 0xFF;
    int b1 = b[1] & 0xFF;
    int b2 = b[2] & 0xFF;
    int b3 = b[3] & 0xFF;
    if (b0 == 0x20 && b1 == 0x01) {
      if ((b2 & 0xFE) == 0) {
        return Optional.of("ietf-protocol");
      }
      if (b2 == 0x0D && b3 == 0xB8) {
        return Optional.of("documentation");
      }
    }
    if (b0 == 0x20 && b1 == 0x02) {
      return Optional.of("6to4");
    }
    if (b0 == 0x3F && b1 == 0xFF && (b2 & 0xF0) == 0) {
      return Optional.of("documentation");
    }
    return Optional.empty();
  }
}
