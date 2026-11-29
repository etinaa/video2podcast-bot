package com.video2podcast.media;

import com.video2podcast.job.JobFailure;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The one table that turns yt-dlp's stderr into a failure kind. The markers are substrings, except
 * {@code age} and {@code private}, which match only as whole words ("age-restricted" matches,
 * "webpage" does not; "Private video" matches, a path such as {@code /private/var} does not). The
 * bot check is tested first because its text also contains "sign in".
 */
final class StderrClassifier {

  private static final List<String> PRIVATE_MARKERS = List.of("sign in", "members-only");
  private static final Pattern BOT_CHECK = Pattern.compile("confirm you.{1,3}re not a bot");
  private static final Pattern PRIVATE_WORD =
      Pattern.compile("(?<![\\w/\\\\])private(?![\\w/\\\\])");
  private static final Pattern AGE_WORD = Pattern.compile("\\bage\\b");
  private static final List<String> UNSUPPORTED_MARKERS = List.of("unsupported url");

  private StderrClassifier() {}

  static JobFailure.Kind classify(String stderr) {
    String text = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
    if (BOT_CHECK.matcher(text).find()) {
      return JobFailure.Kind.BOT_CHECK;
    }
    if (containsAny(text, PRIVATE_MARKERS)
        || PRIVATE_WORD.matcher(text).find()
        || AGE_WORD.matcher(text).find()) {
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
