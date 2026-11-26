package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.video2podcast.job.JobFailure;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class UrlValidatorTest {

  private final UrlValidator validator = new UrlValidator();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://www.youtube.com/watch?v=abc",
        "HTTP://example.com/x",
        "https://8.8.8.8/x",
        "https://[2001:4860:4860::8888]/x",
        "https://example.com./x",
        "https://172.32.0.1/x",
        "https://172.15.1.1/x",
        "https://192.169.1.1/x",
        "https://unresolvable.example/x",
        "https://100.128.0.1/x",
        "https://198.17.0.1/x",
        "https://198.20.0.1/x",
        "https://223.255.255.255/x",
        "https://[2606:4700:4700::1111]/x",
      })
  void acceptsPublicLinks(String url) {
    assertThat(validator.validate(url)).isEqualTo(url);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        " ",
        "https://example.com/a b",
        "https://example.com/a\nb",
        "https://example.com/a\tb",
        "https://example.com/a\rb",
        "https://example.com/a\u0000b",
        "https://user:@example.com/x",
        "http://172.31.255.254/x",
        "http://192.168.255.255/x",
        "not a url",
        "ftp://example.com/x",
        "file:///etc/passwd",
        "//example.com/x",
        "https:///x",
        "https://user@example.com/x",
        "http://localhost/x",
        "http://LOCALHOST./x",
        "http://app.localhost/x",
        "http://127.0.0.1/x",
        "http://0.0.0.0/x",
        "http://[::]/x",
        "http://[::1]/x",
        "http://169.254.169.254/x",
        "http://[fe80::1]/x",
        "http://[fe80::1%25eth0]/x",
        "http://10.0.0.1/x",
        "http://172.16.0.1/x",
        "http://192.168.1.1/x",
        "http://100.64.0.1/x",
        "http://[fc00::1]/x",
        "http://[fd12::1]/x",
        "http://[::ffff:127.0.0.1]/x",
        "http://[::ffff:10.0.0.1]/x",
        "http://2130706433/x",
        "http://127.1/x",
        "http://256.1.1.1/x",
        "http://[zzz]/x",
        "http://0.1.2.3/x",
        "http://0.255.255.255/x",
        "http://198.18.0.1/x",
        "http://198.19.255.255/x",
        "http://224.0.0.1/x",
        "http://239.255.255.255/x",
        "http://240.0.0.1/x",
        "http://255.255.255.255/x",
        "http://192.0.0.1/x",
        "http://192.0.2.1/x",
        "http://192.88.99.1/x",
        "http://[2001:db8::1]/x",
        "http://[ff02::1]/x",
        "http://[2002::1]/x",
        "http://[64:ff9b::808:808]/x",
        "http://[2001::1]/x",
      })
  void rejectsEverythingElse(String url) {
    assertThatThrownBy(() -> validator.validate(url))
        .isInstanceOfSatisfying(
            JobFailure.class, f -> assertThat(f.kind()).isEqualTo(JobFailure.Kind.UNSUPPORTED));
  }

  @Test
  void rejectsOverlongUrls() {
    String prefix = "https://example.com/";
    String longUrl = prefix + "a".repeat(2049 - prefix.length());
    assertThat(longUrl).hasSize(2049);
    assertThatThrownBy(() -> validator.validate(longUrl)).isInstanceOf(JobFailure.class);
    String limit = prefix + "a".repeat(2048 - prefix.length());
    assertThat(limit).hasSize(2048);
    assertThat(validator.validate(limit)).isEqualTo(limit);
  }

  private static InetAddress[] answer(String... literals) {
    return java.util.Arrays.stream(literals)
        .map(literal -> {
          try {
            return InetAddress.getByName(literal);
          } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
          }
        })
        .toArray(InetAddress[]::new);
  }

  @Test
  void validateMakesNoLookup() {
    UrlValidator noDns =
        new UrlValidator(host -> {
          throw new AssertionError("no lookup expected for " + host);
        });
    assertThat(noDns.validate("https://169.254.169.254.nip.io/x"))
        .isEqualTo("https://169.254.169.254.nip.io/x");
  }

  @Test
  void aNameThatResolvesToAPublicAddressPasses() {
    UrlValidator resolved = new UrlValidator(host -> answer("93.184.216.34", "2606:4700::1"));
    assertThat(resolved.validateResolved("https://example.com/x"))
        .isEqualTo("https://example.com/x");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"127.0.0.1", "10.1.2.3", "169.254.169.254", "198.18.0.1", "::1", "fd00::1"})
  void aNameThatResolvesToAnInternalAddressIsRefused(String internal) {
    UrlValidator resolved = new UrlValidator(host -> answer(internal));
    assertThatThrownBy(() -> resolved.validateResolved("https://169.254.169.254.nip.io/x"))
        .isInstanceOfSatisfying(
            JobFailure.class, f -> assertThat(f.kind()).isEqualTo(JobFailure.Kind.UNSUPPORTED));
  }

  @Test
  void everyAnswerIsChecked() {
    UrlValidator last = new UrlValidator(host -> answer("93.184.216.34", "8.8.8.8", "127.0.0.1"));
    assertThatThrownBy(() -> last.validateResolved("https://mixed.example/x"))
        .isInstanceOf(JobFailure.class);
    UrlValidator first = new UrlValidator(host -> answer("127.0.0.1", "93.184.216.34"));
    assertThatThrownBy(() -> first.validateResolved("https://mixed.example/x"))
        .isInstanceOf(JobFailure.class);
  }

  @Test
  void theNormalizedHostIsResolved() {
    java.util.List<String> asked = new java.util.ArrayList<>();
    UrlValidator resolved =
        new UrlValidator(host -> {
          asked.add(host);
          return answer("93.184.216.34");
        });
    resolved.validateResolved("https://WWW.Example.COM./x");
    assertThat(asked).containsExactly("www.example.com");
  }

  @Test
  void aNameThatDoesNotResolveIsNotRefusedHere() {
    UrlValidator dead =
        new UrlValidator(host -> {
          throw new UnknownHostException(host);
        });
    assertThat(dead.validateResolved("https://dead.example/x")).isEqualTo("https://dead.example/x");
    UrlValidator empty = new UrlValidator(host -> new InetAddress[0]);
    assertThat(empty.validateResolved("https://empty.example/x"))
        .isEqualTo("https://empty.example/x");
    UrlValidator none = new UrlValidator(host -> null);
    assertThat(none.validateResolved("https://none.example/x")).isEqualTo("https://none.example/x");
  }

  @Test
  void literalsAreNotResolvedButStillChecked() {
    UrlValidator noDns =
        new UrlValidator(host -> {
          throw new AssertionError("no lookup expected for " + host);
        });
    assertThat(noDns.validateResolved("https://8.8.8.8/x")).isEqualTo("https://8.8.8.8/x");
    assertThat(noDns.validateResolved("https://[2606:4700:4700::1111]/x"))
        .isEqualTo("https://[2606:4700:4700::1111]/x");
    assertThatThrownBy(() -> noDns.validateResolved("http://127.0.0.1/x"))
        .isInstanceOf(JobFailure.class);
  }

  @Test
  void validateResolvedKeepsTheSyntaxRules() {
    UrlValidator resolved = new UrlValidator(host -> answer("93.184.216.34"));
    assertThatThrownBy(() -> resolved.validateResolved("ftp://example.com/x"))
        .isInstanceOf(JobFailure.class);
    assertThatThrownBy(() -> resolved.validateResolved(null)).isInstanceOf(JobFailure.class);
  }
}
