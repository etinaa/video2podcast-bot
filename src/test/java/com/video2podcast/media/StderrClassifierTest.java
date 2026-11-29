package com.video2podcast.media;

import static org.assertj.core.api.Assertions.assertThat;

import com.video2podcast.job.JobFailure.Kind;
import org.junit.jupiter.api.Test;

class StderrClassifierTest {

  @Test
  void privateMarkers() {
    assertThat(StderrClassifier.classify("ERROR: Private video")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("Sign in to confirm")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("members-only content")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("confirm your age")).isEqualTo(Kind.PRIVATE);
  }

  @Test
  void ageMatchesOnlyAsWholeWord() {
    assertThat(StderrClassifier.classify("Sign in to confirm your age")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("This video is age-restricted")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("Age-restricted")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("language")).isNotEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("message")).isNotEqualTo(Kind.PRIVATE);
  }

  @Test
  void webpageDownloadErrorIsFailed() {
    assertThat(
            StderrClassifier.classify(
                "ERROR: [youtube] abc: Unable to download webpage: HTTP Error 429"))
        .isEqualTo(Kind.FAILED);
  }

  @Test
  void unsupportedUrl() {
    assertThat(StderrClassifier.classify("ERROR: Unsupported URL: x")).isEqualTo(Kind.UNSUPPORTED);
  }

  @Test
  void privateWinsWhenBothMatch() {
    assertThat(StderrClassifier.classify("Unsupported URL, private")).isEqualTo(Kind.PRIVATE);
  }

  @Test
  void otherwiseFailed() {
    assertThat(StderrClassifier.classify("HTTP 500")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify(null)).isEqualTo(Kind.FAILED);
  }

  @Test
  void botCheckIsItsOwnKindEvenThoughItSaysSignIn() {
    assertThat(
            StderrClassifier.classify(
                "ERROR: [youtube] abc: Sign in to confirm you're not a bot. Use --cookies"))
        .isEqualTo(Kind.BOT_CHECK);
    assertThat(StderrClassifier.classify("Sign in to confirm you\u2019re not a bot"))
        .isEqualTo(Kind.BOT_CHECK);
    assertThat(StderrClassifier.classify("CONFIRM YOU'RE NOT A BOT")).isEqualTo(Kind.BOT_CHECK);
    assertThat(StderrClassifier.classify("confirm youre not a bot")).isEqualTo(Kind.FAILED);
  }

  @Test
  void privateMatchesOnlyAsAWordThatIsNotPartOfAPath() {
    assertThat(StderrClassifier.classify("ERROR: this video is private.")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("Video (private)")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("private")).isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("Private video. Sign in if you've been granted access"))
        .isEqualTo(Kind.PRIVATE);
    assertThat(StderrClassifier.classify("ERROR: cannot write /private/tmp/x"))
        .isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("C:\\private\\x")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("/var/private")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("privately held")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("deprivate")).isEqualTo(Kind.FAILED);
    assertThat(StderrClassifier.classify("is private/")).isEqualTo(Kind.FAILED);
  }
}
