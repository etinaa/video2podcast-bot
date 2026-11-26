package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class LogMaskTest {

  private static final String LINK = "https://www.youtube.com/watch?v=jNQXAC9IVRw&t=5#frag";

  private static String mask(String text) {
    return LogMask.mask(text, null);
  }

  @Test
  void everyHttpUrlIsMaskedAndTheTextAroundItStays() {
    assertThat(mask("[youtube] Extracting URL: https://a.example/v?x=1"))
        .isEqualTo("[youtube] Extracting URL: <url>");
    assertThat(mask("ERROR: Unsupported URL: HTTP://a.example/x y"))
        .isEqualTo("ERROR: Unsupported URL: <url> y");
    assertThat(mask("Redirecting to \"http://b.example/r\" now"))
        .isEqualTo("Redirecting to \"<url>\" now");
    assertThat(mask("see [https://c.example/m3u8] and <https://d.example/p> end"))
        .isEqualTo("see [<url> and <<url>> end");
  }

  @Test
  void theSubmittedLinkIsMaskedInEveryEchoedForm() {
    String[] echoes = {
      LINK,
      "https://www.youtube.com/watch?v=jNQXAC9IVRw&t=5",
      "//www.youtube.com/watch?v=jNQXAC9IVRw&t=5",
      "www.youtube.com/watch?v=jNQXAC9IVRw&t=5",
      "HTTPS://WWW.YOUTUBE.COM/WATCH?V=JNQXAC9IVRW&T=5",
    };
    for (String echo : echoes) {
      assertThat(LogMask.mask("got " + echo + " end", LINK)).isEqualTo("got <url> end");
    }
  }

  @Test
  void aLinkWithEscapesIsMaskedDecodedAndEncoded() {
    String link = "https://example.com/a%20b/café";
    assertThat(LogMask.mask("x https://example.com/a b/café y", link)).isEqualTo("x <url> y");
    assertThat(LogMask.mask("x example.com/a%20b/caf%C3%A9 y", link)).isEqualTo("x <url> y");
  }

  @Test
  void aTrailingSlashIsPartOfTheForm() {
    assertThat(LogMask.mask("a example.com/v b", "https://example.com/v/")).isEqualTo("a <url> b");
  }

  @Test
  void theRestOfTheTokenAfterTheLinkIsMaskedToo() {
    assertThat(LogMask.mask("a example.com/v/other?q=1 b", "https://example.com/v/"))
        .isEqualTo("a <url> b");
  }

  @Test
  void shortFormsAreNotUsed() {
    assertThat(LogMask.mask("a b.c abc", "b.c")).isEqualTo("a b.c abc");
    assertThat(LogMask.mask("a b.co abc", "b.co")).isEqualTo("a <url> abc");
  }

  @Test
  void theIdAfterTheExtractorIsMaskedAndTheReasonStays() {
    assertThat(mask("ERROR: [youtube] jNQXAC9IVRw: Video unavailable"))
        .isEqualTo("ERROR: [youtube] <id>: Video unavailable");
    assertThat(mask("[youtube:tab] PLabc123xyz: Downloading page"))
        .isEqualTo("[youtube:tab] <id>: Downloading page");
    assertThat(mask("[generic] v: Downloading")).isEqualTo("[generic] <id>: Downloading");
    assertThat(mask("[info] jNQXAC9IVRw: Downloading 1 format(s)"))
        .isEqualTo("[info] <id>: Downloading 1 format(s)");
    assertThat(mask("[info] jNQXAC9IVRw:")).isEqualTo("[info] <id>:");
  }

  @Test
  void aLongIdIsMaskedEverywhereAsAWholeToken() {
    assertThat(mask("[youtube] jNQXAC9IVRw: a\nmid jNQXAC9IVRw end jNQXAC9IVRwX -jNQXAC9IVRw"))
        .isEqualTo("[youtube] <id>: a\nmid <id> end jNQXAC9IVRwX -jNQXAC9IVRw");
  }

  @Test
  void aShortIdIsMaskedOnlyWhereItIsFound() {
    assertThat(mask("[generic] abcde: x abcde")).isEqualTo("[generic] <id>: x abcde");
    assertThat(mask("[generic] abcdef: x abcdef")).isEqualTo("[generic] <id>: x <id>");
  }

  @Test
  void downloadLinesAndExtractingLinesAreLeftAlone() {
    assertThat(mask("[download] Destination: /w/j1/source.m4a"))
        .isEqualTo("[download] Destination: /w/j1/source.m4a");
    assertThat(mask("[download] Got error: boom")).isEqualTo("[download] Got error: boom");
    assertThat(mask("[youtube] Extracting URL: x")).isEqualTo("[youtube] Extracting URL: x");
    assertThat(mask("no tag here: nothing")).isEqualTo("no tag here: nothing");
  }

  @Test
  void aWholeStderrKeepsTheExtractorAndTheReason() {
    String stderr =
        "[youtube] Extracting URL: "
            + LINK
            + "\n"
            + "[youtube] jNQXAC9IVRw: Downloading player\n"
            + "ERROR: [youtube] jNQXAC9IVRw: Video unavailable\n";
    assertThat(LogMask.forLog(stderr, LINK))
        .isEqualTo(
            "[youtube] Extracting URL: <url> [youtube] <id>: Downloading player"
                + " ERROR: [youtube] <id>: Video unavailable ");
  }

  @Test
  void aLinkAtTheCutIsMaskedBeforeTheCut() {
    String text = "a".repeat(1989) + " https://secret.example/v?t=1 " + "b".repeat(100);
    String logged = LogMask.forLog(text, null);
    assertThat(logged).doesNotContain("http").doesNotContain("secret").hasSize(LogMask.LOG_LIMIT);
    assertThat(logged).contains("<url>");
  }

  @Test
  void aLongTextIsCutToTheLimitAfterMasking() {
    assertThat(LogMask.forLog("c".repeat(5000), null)).hasSize(2000);
    assertThat(LogMask.forLog("c".repeat(2000), null)).hasSize(2000);
    assertThat(LogMask.forLog("c".repeat(1999), null)).hasSize(1999);
  }

  @Test
  void aLinkBeyondTheInputLimitNeverShowsAsAReadablePrefix() {
    String text = "a ".repeat(LogMask.INPUT_LIMIT / 2 - 5) + " https://secret.example/path";
    assertThat(LogMask.forLog(text, null)).doesNotContain("secret");
    String half = "a".repeat(LogMask.INPUT_LIMIT - 20) + " https://secret.example/path";
    assertThat(LogMask.forLog(half, null)).doesNotContain("secret");
  }

  @Test
  void theResultIsOneLine() {
    String text = LogMask.forLog("a\r\nb" + "c".repeat(5000), null);
    assertThat(text).hasSize(2000).doesNotContain("\n").doesNotContain("\r").startsWith("a  b");
  }

  @Test
  void oddInputNeverThrows() {
    assertThat(LogMask.forLog(null, null)).isEmpty();
    assertThat(LogMask.forLog("", "")).isEmpty();
    assertThat(LogMask.forLog("x", "   ")).isEqualTo("x");
    assertThatCode(() -> LogMask.mask("x http://[bad y", "http://[bad")).doesNotThrowAnyException();
    assertThat(LogMask.mask("x http://[bad y", "http://[bad")).isEqualTo("x <url> y");
    assertThat(LogMask.mask("x https://e.com/%zz y", "https://e.com/%zz")).isEqualTo("x <url> y");
    assertThat(LogMask.mask("a+b example.com/a+b c", "https://example.com/a+b"))
        .isEqualTo("a+b <url> c");
  }

  @Test
  void maskingIsIdempotent() {
    String text =
        "[youtube] Extracting URL: " + LINK + "\nERROR: [youtube] jNQXAC9IVRw: x jNQXAC9IVRw <id>:";
    String once = LogMask.mask(text, LINK);
    assertThat(LogMask.mask(once, LINK)).isEqualTo(once);
  }

  @Test
  void bigInputsAreFast() {
    String tags = "[a] ".repeat(1_300_000);
    String noSpaces = "x".repeat(5_000_000);
    String brackets = "[".repeat(5_000_000);
    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> LogMask.forLog(tags, LINK));
    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> LogMask.forLog(noSpaces, LINK));
    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> LogMask.forLog(brackets, LINK));
    String manyIds = "[a] abcdefg: ".repeat(5000);
    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> LogMask.forLog(manyIds, LINK));
  }

  @Test
  void maskNeverShortensTheLimitsOfTheConstants() {
    assertThat(LogMask.URL_PLACEHOLDER).isEqualTo("<url>");
    assertThat(LogMask.ID_PLACEHOLDER).isEqualTo("<id>");
    assertThat(LogMask.INPUT_LIMIT).isEqualTo(65_536);
  }
}
