package com.begics.rag.preparation.scholarly;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LicensePolicyTest {
  private final LicensePolicy defaults = new LicensePolicy(LicensePolicy.DEFAULT_ALLOWED);

  @ParameterizedTest
  @ValueSource(strings = {
      "cc-by", "CC-BY-NC-SA", "cc0", "public-domain", "pd",
      "http://creativecommons.org/licenses/by/4.0/", "https://creativecommons.org/licenses/by-nc-nd/4.0",
      "http://creativecommons.org/licenses/by-sa/4.0/", "http://creativecommons.org/publicdomain/zero/1.0/",
      "http://creativecommons.org/licenses/publicdomain/", "http://arxiv.org/licenses/nonexclusive-distrib/1.0/"})
  void allowsOpenLicencesAndArxivsDistributionLicence(String reported) {
    assertThat(defaults.allows(reported)).as(reported).isTrue();
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"  ", "implied-oa", "publisher-specific-oa", "unknown", "acs-specific: authorchoice",
      "http://example.org/licenses/by/4.0/", "https://creativecommons.org/licenses/by/4.0/legalcode",
      "elsevier-specific: oa user license"})
  void refusesMissingUnknownOrPublisherSpecificLicences(String reported) {
    assertThat(defaults.allows(reported)).as(reported).isFalse();
  }

  @Test
  void theAllowedListIsConfigurable() {
    var strict = new LicensePolicy(" cc-by , cc0,");
    assertThat(strict.allows("http://creativecommons.org/licenses/by/4.0/")).isTrue();
    assertThat(strict.allows("cc-by-nc")).isFalse();
    assertThat(strict.allows("http://arxiv.org/licenses/nonexclusive-distrib/1.0/")).isFalse();
    assertThat(new LicensePolicy("implied-oa").allows("implied-oa")).isTrue();
  }
}
