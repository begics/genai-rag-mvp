package com.begics.rag.preparation.scholarly;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Decides whether a paper may be stored, from the licence its source reports. arXiv reports a licence URL,
 * Unpaywall a short code such as {@code cc-by}; both are reduced to one short code. A missing or unrecognised
 * licence is never allowed.
 */
public final class LicensePolicy {
  public static final String DEFAULT_ALLOWED =
      "cc0,cc-by,cc-by-sa,cc-by-nd,cc-by-nc,cc-by-nc-sa,cc-by-nc-nd,public-domain,arxiv-nonexclusive-distrib";
  private static final Pattern CC_URL =
      Pattern.compile("^https?://creativecommons\\.org/licenses/([a-z-]+)/[0-9.]+/?$");
  private static final Pattern CC_ZERO_URL =
      Pattern.compile("^https?://creativecommons\\.org/publicdomain/zero/[0-9.]+/?$");
  private static final Pattern ARXIV_URL =
      Pattern.compile("^https?://arxiv\\.org/licenses/nonexclusive-distrib/[0-9.]+/?$");

  private final Set<String> allowed;

  public LicensePolicy(String allowedCodes) {
    this.allowed = Set.of(allowedCodes.split(",")).stream()
        .map(code -> code.strip().toLowerCase(Locale.ROOT))
        .filter(code -> !code.isEmpty())
        .collect(Collectors.toUnmodifiableSet());
  }

  public boolean allows(String reported) {
    String code = code(reported);
    return code != null && allowed.contains(code);
  }

  /** The short code of a reported licence, or null when it is missing or not recognised. */
  public static String code(String reported) {
    if (reported == null || reported.isBlank()) {
      return null;
    }
    String value = reported.strip().toLowerCase(Locale.ROOT);
    Matcher cc = CC_URL.matcher(value);
    if (cc.matches()) {
      return "cc-" + cc.group(1);
    }
    if (CC_ZERO_URL.matcher(value).matches()) {
      return "cc0";
    }
    if (ARXIV_URL.matcher(value).matches()) {
      return "arxiv-nonexclusive-distrib";
    }
    if (value.matches("^https?://creativecommons\\.org/licenses/publicdomain/?$") || value.equals("pd")) {
      return "public-domain";
    }
    return value.matches("[a-z0-9-]{1,40}") ? value : null;
  }
}
