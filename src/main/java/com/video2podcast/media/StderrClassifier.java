package com.video2podcast.media;

import com.video2podcast.job.JobFailure;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one table that turns yt-dlp's stderr into a failure kind. The markers are substrings, except
 * {@code age}, which matches only as a whole word (so "age-restricted" and "confirm your age"
 * match, but "webpage", "language" and "message" do not).
 */
final class StderrClassifier {

  private static final List<String> PRIVATE_MARKERS = List.of("private", "sign in", "members-only");
  private static final Pattern AGE_WORD = Pattern.compile("\\bage\\b");
  private static final List<String> UNSUPPORTED_MARKERS = List.of("unsupported url");

  private StderrClassifier() {}

  static JobFailure.Kind classify(String stderr) {
    String text = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
    if (containsAny(text, PRIVATE_MARKERS) || AGE_WORD.matcher(text).find()) {
      return JobFailure.Kind.PRIVATE;
    }
    if (containsAny(text, UNSUPPORTED_MARKERS)) {
      return JobFailure.Kind.UNSUPPORTED;
    }
    return JobFailure.Kind.FAILED;
  }

  private static boolean containsAny(String text, List<String> markers) {
    return markers.stream().anyMatch(text::contains);
  }
}
