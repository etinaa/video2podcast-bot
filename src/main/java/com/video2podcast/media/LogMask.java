package com.video2podcast.media;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns tool output (yt-dlp, ffmpeg) into a log string without links and video IDs: every http(s)
 * URL, the link the user sent (in the forms yt-dlp echoes it) and the ID after the extractor tag
 * ({@code [youtube] <id>:}) are replaced. The extractor name and the reason stay readable.
 */
final class LogMask {

  /** Replaces every http/https URL and the submitted link. */
  static final String URL_PLACEHOLDER = "<url>";

  /** Replaces the video ID after "[extractor] ". */
  static final String ID_PLACEHOLDER = "<id>";

  /** Raw text longer than this is cut before masking (guards the regexes). */
  static final int INPUT_LIMIT = 65_536;

  /** Length of the logged text, counted after masking. */
  static final int LOG_LIMIT = 2000;

  private static final int MIN_FORM_LENGTH = 4;
  private static final int MIN_REPEATED_ID_LENGTH = 6;
  private static final int MAX_REPEATED_IDS = 50;
  private static final String DOWNLOAD_TAG = "[download]";
  private static final String TOKEN_TAIL = "[^\\s'\"<>]*";

  private static final Pattern ANY_URL =
      Pattern.compile("https?://[^\\s'\"<>]+", Pattern.CASE_INSENSITIVE);
  private static final Pattern SCHEME_NAME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:(?=//)");
  private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:(//)?");
  // Bounded, so that no input makes the scan quadratic.
  private static final Pattern TAGGED_ID =
      Pattern.compile("(\\[[^\\]\\s]{1,64}\\]) ([^\\s:]{1,200}?):(?=\\s|$)");

  private LogMask() {}

  /**
   * The text for a log line: masked, then cut to {@link #LOG_LIMIT}, then on one line.
   *
   * @param text yt-dlp (or ffmpeg) output; null counts as ""
   * @param submittedLink the link the user sent; null or blank when there is none
   * @return never null; contains no CR or LF; at most {@link #LOG_LIMIT} chars
   */
  static String forLog(String text, String submittedLink) {
    String raw = text == null ? "" : text;
    if (raw.length() > INPUT_LIMIT) {
      raw = raw.substring(0, INPUT_LIMIT);
    }
    String masked = mask(raw, submittedLink);
    if (masked.length() > LOG_LIMIT) {
      masked = masked.substring(0, LOG_LIMIT);
    }
    return masked.replace('\r', ' ').replace('\n', ' ');
  }

  /** The masking step alone (no cut, no line flattening). */
  static String mask(String text, String submittedLink) {
    String result = text == null ? "" : text;
    for (Pattern form : linkForms(submittedLink)) {
      result = form.matcher(result).replaceAll(Matcher.quoteReplacement(URL_PLACEHOLDER));
    }
    result = ANY_URL.matcher(result).replaceAll(Matcher.quoteReplacement(URL_PLACEHOLDER));
    return maskIds(result);
  }

  private static String maskIds(String text) {
    Set<String> repeated = new LinkedHashSet<>();
    Matcher matcher = TAGGED_ID.matcher(text);
    StringBuilder out = new StringBuilder(text.length());
    while (matcher.find()) {
      String id = matcher.group(2);
      if (DOWNLOAD_TAG.equals(matcher.group(1))) {
        matcher.appendReplacement(out, Matcher.quoteReplacement(matcher.group()));
        continue;
      }
      if (id.length() >= MIN_REPEATED_ID_LENGTH
          && id.indexOf('<') < 0
          && repeated.size() < MAX_REPEATED_IDS) {
        repeated.add(id);
      }
      matcher.appendReplacement(
          out, Matcher.quoteReplacement(matcher.group(1) + " " + ID_PLACEHOLDER + ":"));
    }
    matcher.appendTail(out);
    String result = out.toString();
    if (repeated.isEmpty()) {
      return result;
    }
    List<String> quoted = new ArrayList<>();
    for (String id : repeated) {
      quoted.add(Pattern.quote(id));
    }
    Pattern again =
        Pattern.compile("(?<![A-Za-z0-9_-])(?:" + String.join("|", quoted) + ")(?![A-Za-z0-9_-])");
    return again.matcher(result).replaceAll(Matcher.quoteReplacement(ID_PLACEHOLDER));
  }

  /** Patterns for the forms of the link, longest first; each also takes the rest of its token. */
  private static List<Pattern> linkForms(String submittedLink) {
    if (submittedLink == null || submittedLink.isBlank()) {
      return List.of();
    }
    String link = submittedLink.strip();
    Set<String> forms = new LinkedHashSet<>();
    forms.add(link);
    expand(forms, LogMask::withoutFragment);
    expand(forms, LogMask::withoutSchemeKeepingSlashes);
    expand(forms, LogMask::withoutScheme);
    expand(forms, LogMask::decoded);
    expand(forms, LogMask::encoded);
    expand(forms, LogMask::withoutTrailingSlash);
    return forms.stream()
        .filter(form -> form.length() >= MIN_FORM_LENGTH)
        .sorted(Comparator.comparingInt(String::length).reversed())
        .map(form ->
            Pattern.compile(
                Pattern.quote(form) + TOKEN_TAIL, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
        .toList();
  }

  private static void expand(Set<String> forms, UnaryOperator<String> derive) {
    for (String form : List.copyOf(forms)) {
      forms.add(derive.apply(form));
    }
  }

  private static String withoutFragment(String form) {
    int hash = form.indexOf('#');
    return hash < 0 ? form : form.substring(0, hash);
  }

  private static String withoutScheme(String form) {
    return SCHEME.matcher(form).replaceFirst("");
  }

  private static String withoutSchemeKeepingSlashes(String form) {
    return SCHEME_NAME.matcher(form).replaceFirst("");
  }

  private static String decoded(String form) {
    try {
      return URLDecoder.decode(form.replace("+", "%2B"), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException e) {
      return form;
    }
  }

  private static String encoded(String form) {
    try {
      return new URI(form).toASCIIString();
    } catch (URISyntaxException e) {
      return form;
    }
  }

  private static String withoutTrailingSlash(String form) {
    return form.endsWith("/") ? form.substring(0, form.length() - 1) : form;
  }
}
