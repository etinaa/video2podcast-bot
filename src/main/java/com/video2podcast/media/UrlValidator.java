package com.video2podcast.media;

import com.video2podcast.job.JobFailure;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Checks a link before any process sees it. Only http(s) links to public hosts pass. {@link
 * #validate} looks at the spelling alone and makes no DNS lookup; {@link #validateResolved} also
 * resolves a host name and refuses it when any answer is not public.
 */
public class UrlValidator {

  private static final int MAX_LENGTH = 2048;
  private static final Pattern DIGITS_AND_DOTS = Pattern.compile("[0-9.]+");
  private static final Pattern DOTTED_QUAD =
      Pattern.compile(
          "(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");

  private final HostResolver resolver;

  public UrlValidator() {
    this(HostResolver.system());
  }

  public UrlValidator(HostResolver resolver) {
    this.resolver = resolver;
  }

  /**
   * Returns the URL unchanged when valid. No DNS lookup.
   *
   * @throws JobFailure {@code UNSUPPORTED} otherwise
   */
  public String validate(String url) {
    host(url);
    return url;
  }

  /**
   * {@link #validate}, then, when the host is a name, resolves it and refuses the link when any
   * address is not public. A name that does not resolve is not refused here: yt-dlp reports it.
   *
   * @throws JobFailure {@code UNSUPPORTED} otherwise
   */
  public String validateResolved(String url) {
    String host = host(url);
    if (!isLiteral(host)) {
      InetAddress[] answer;
      try {
        answer = resolver.resolve(host);
      } catch (UnknownHostException e) {
        return url;
      }
      if (answer != null) {
        for (InetAddress address : answer) {
          if (!AddressPolicy.isPublic(address)) {
            throw reject();
          }
        }
      }
    }
    return url;
  }

  private static boolean isLiteral(String host) {
    return host.startsWith("[") || DIGITS_AND_DOTS.matcher(host).matches();
  }

  /** The normalized host of a valid link. */
  private static String host(String url) {
    if (url == null || url.isBlank() || url.length() > MAX_LENGTH || hasForbiddenChar(url)) {
      throw reject();
    }
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw JobFailure.of(JobFailure.Kind.UNSUPPORTED, e);
    }
    String scheme = uri.getScheme();
    String host = uri.getHost();
    if (scheme == null
        || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
        || host == null
        || uri.getUserInfo() != null
        || isForbiddenHost(host)) {
      throw reject();
    }
    return normalize(host);
  }

  private static boolean hasForbiddenChar(String url) {
    return url.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c));
  }

  private static String normalize(String rawHost) {
    String host = rawHost.toLowerCase(Locale.ROOT);
    while (host.endsWith(".")) {
      host = host.substring(0, host.length() - 1);
    }
    return host;
  }

  private static boolean isForbiddenHost(String rawHost) {
    String host = normalize(rawHost);
    if (host.isEmpty() || "localhost".equals(host) || host.endsWith(".localhost")) {
      return true;
    }
    if (host.startsWith("[") && host.endsWith("]")) {
      return isForbiddenAddress(host.substring(1, host.length() - 1));
    }
    if (DIGITS_AND_DOTS.matcher(host).matches()) {
      return !DOTTED_QUAD.matcher(host).matches() || isForbiddenAddress(host);
    }
    return false;
  }

  /** {@code literal} is an IP literal, so {@code getByName} parses it without a lookup. */
  private static boolean isForbiddenAddress(String literal) {
    if (literal.indexOf('%') >= 0) {
      return true;
    }
    try {
      return !AddressPolicy.isPublic(InetAddress.getByName(literal));
    } catch (UnknownHostException e) {
      return true;
    }
  }

  private static JobFailure reject() {
    return JobFailure.of(JobFailure.Kind.UNSUPPORTED);
  }
}
