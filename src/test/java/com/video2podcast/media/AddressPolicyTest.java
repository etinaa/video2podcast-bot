package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class AddressPolicyTest {

  private static InetAddress ip(String literal) throws UnknownHostException {
    return InetAddress.getByName(literal);
  }

  @ParameterizedTest
  @CsvSource({
    "0.0.0.0, this-network",
    "0.1.2.3, this-network",
    "0.255.255.255, this-network",
    "10.0.0.0, private",
    "10.255.255.255, private",
    "172.16.0.0, private",
    "172.31.255.255, private",
    "192.168.0.0, private",
    "192.168.255.255, private",
    "100.64.0.0, cgnat",
    "100.127.255.255, cgnat",
    "127.0.0.1, loopback",
    "127.255.255.255, loopback",
    "169.254.0.0, link-local",
    "169.254.169.254, link-local",
    "169.254.255.255, link-local",
    "192.0.0.0, ietf-protocol",
    "192.0.0.255, ietf-protocol",
    "192.0.2.0, documentation",
    "192.0.2.255, documentation",
    "198.51.100.7, documentation",
    "203.0.113.7, documentation",
    "192.88.99.1, 6to4-relay",
    "198.18.0.0, benchmark",
    "198.19.255.255, benchmark",
    "224.0.0.0, multicast",
    "239.255.255.255, multicast",
    "240.0.0.0, reserved",
    "255.255.255.255, reserved",
  })
  void blocksEveryIpv4Range(String literal, String name) throws UnknownHostException {
    assertThat(AddressPolicy.blockedRange(ip(literal))).contains(name);
    assertThat(AddressPolicy.isPublic(ip(literal))).isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1.0.0.0",
        "8.8.8.8",
        "9.255.255.255",
        "11.0.0.0",
        "93.184.216.34",
        "100.63.255.255",
        "100.128.0.0",
        "126.255.255.255",
        "128.0.0.0",
        "169.253.255.255",
        "169.255.0.0",
        "172.15.255.255",
        "172.32.0.0",
        "191.255.255.255",
        "192.0.1.0",
        "192.0.3.0",
        "192.88.98.255",
        "192.88.100.0",
        "192.167.255.255",
        "192.169.0.0",
        "198.17.255.255",
        "198.20.0.0",
        "198.51.99.255",
        "198.51.101.0",
        "203.0.112.255",
        "203.0.114.0",
        "223.255.255.255",
      })
  void passesPublicIpv4NextToBlockedRanges(String literal) throws UnknownHostException {
    assertThat(AddressPolicy.blockedRange(ip(literal))).isEmpty();
    assertThat(AddressPolicy.isPublic(ip(literal))).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "::, ipv6-non-global",
    "::1, ipv6-non-global",
    "64:ff9b::808:808, ipv6-non-global",
    "64:ff9b:1::1, ipv6-non-global",
    "100::1, ipv6-non-global",
    "fc00::1, ipv6-non-global",
    "fd12:3456::1, ipv6-non-global",
    "fe80::1, ipv6-non-global",
    "fec0::1, ipv6-non-global",
    "ff02::1, ipv6-non-global",
    "1fff:ffff::1, ipv6-non-global",
    "4000::1, ipv6-non-global",
    "2001::1, ietf-protocol",
    "2001:0:4136:e378:8000:63bf:3fff:fdd2, ietf-protocol",
    "2001:1ff::1, ietf-protocol",
    "2001:db8::1, documentation",
    "2001:db8:ffff::1, documentation",
    "3fff::1, documentation",
    "3fff:0fff::1, documentation",
    "2002::1, 6to4",
    "2002:7f00:1::1, 6to4",
  })
  void blocksEverythingOutsideGlobalUnicast(String literal, String name)
      throws UnknownHostException {
    assertThat(AddressPolicy.blockedRange(ip(literal))).contains(name);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "2001:4860:4860::8888",
        "2606:4700:4700::1111",
        "2001:200::1",
        "2001:db7::1",
        "2001:db9::1",
        "2003::1",
        "2a00:1450:4001::200e",
        "3ffe::1",
        "3fff:1000::1",
        "3fff:2000::1",
      })
  void passesGlobalUnicastIpv6(String literal) throws UnknownHostException {
    assertThat(AddressPolicy.blockedRange(ip(literal))).isEmpty();
  }

  private static InetAddress v6(String... groupsAsBytes) throws UnknownHostException {
    byte[] bytes = new byte[16];
    for (int i = 0; i < groupsAsBytes.length; i++) {
      bytes[16 - groupsAsBytes.length + i] = (byte) Integer.parseInt(groupsAsBytes[i]);
    }
    return Inet6Address.getByAddress(null, bytes, 0);
  }

  @Test
  void anIpv4MappedAddressIsCheckedAsIpv4EvenAsInet6Address() throws UnknownHostException {
    byte[] mapped = new byte[16];
    mapped[10] = (byte) 0xFF;
    mapped[11] = (byte) 0xFF;
    mapped[12] = 10;
    mapped[15] = 1;
    InetAddress privateMapped = Inet6Address.getByAddress(null, mapped, 0);
    assertThat(privateMapped).isInstanceOf(Inet6Address.class);
    assertThat(AddressPolicy.blockedRange(privateMapped)).contains("private");

    mapped[12] = 8;
    mapped[13] = 8;
    mapped[14] = 8;
    mapped[15] = 8;
    assertThat(AddressPolicy.blockedRange(Inet6Address.getByAddress(null, mapped, 0))).isEmpty();
  }

  @Test
  void anIpv4CompatibleAddressIsBlocked() throws UnknownHostException {
    for (InetAddress compatible :
        new InetAddress[] {
          v6("127", "0", "0", "1"), v6("169", "254", "169", "254"), v6("8", "8", "8", "8")
        }) {
      assertThat(AddressPolicy.blockedRange(compatible)).contains("ipv6-non-global");
    }
  }

  @Test
  void aScopedAddressIsBlocked() throws UnknownHostException {
    byte[] global = ip("2001:4860:4860::8888").getAddress();
    InetAddress scoped = Inet6Address.getByAddress(null, global, 3);
    assertThat(AddressPolicy.blockedRange(scoped)).contains("ipv6-non-global");
  }

  @Test
  void aHostNameInTheAddressDoesNotMatter() throws UnknownHostException {
    InetAddress named = InetAddress.getByAddress("example.com", new byte[] {127, 0, 0, 1});
    assertThat(AddressPolicy.blockedRange(named)).contains("loopback");
    InetAddress publicNamed = InetAddress.getByAddress("localhost", new byte[] {8, 8, 8, 8});
    assertThat(AddressPolicy.isPublic(publicNamed)).isTrue();
  }

  @Test
  void nullIsRejected() {
    assertThatThrownBy(() -> AddressPolicy.blockedRange(null))
        .isInstanceOf(NullPointerException.class);
  }
}
