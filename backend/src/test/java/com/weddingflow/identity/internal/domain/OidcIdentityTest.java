package com.weddingflow.identity.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Claim normalization on login (IAM-3, D-26; DATABASE_DESIGN §4.1 column limits). */
class OidcIdentityTest {

    private static final String ISS = "https://issuer.example/realms/weddingflow";

    @Test
    void keepsTrimmedClaims() {
        OidcIdentity identity = OidcIdentity.fromClaims(ISS, "sub-1", "  Dana@Example.Test ", true, " Dana ", "he-IL");

        assertThat(identity.subject().issuer()).isEqualTo(ISS);
        assertThat(identity.subject().subject()).isEqualTo("sub-1");
        assertThat(identity.email()).contains("Dana@Example.Test");
        assertThat(identity.emailVerified()).isTrue();
        assertThat(identity.verifiedEmail()).contains("dana@example.test");
        assertThat(identity.displayName()).contains("Dana");
        assertThat(identity.locale()).isEqualTo(SupportedLocale.HE);
    }

    @Test
    void unverifiedEmailIsKeptButNeverReturnedAsVerified() {
        OidcIdentity identity = OidcIdentity.fromClaims(ISS, "s", "a@example.test", false, null, null);
        assertThat(identity.email()).contains("a@example.test");
        assertThat(identity.verifiedEmail()).isEmpty();
    }

    @Test
    void verifiedFlagWithoutAnEmailIsDropped() {
        OidcIdentity identity = OidcIdentity.fromClaims(ISS, "s", "  ", true, "", null);
        assertThat(identity.email()).isEmpty();
        assertThat(identity.emailVerified()).isFalse();
        assertThat(identity.displayName()).isEmpty();
        assertThat(identity.locale()).isEqualTo(SupportedLocale.EN);
    }

    @Test
    void overLongOptionalClaimsAreDroppedNotTruncated() {
        OidcIdentity identity = OidcIdentity.fromClaims(ISS, "s", "a".repeat(311) + "@x.example", true,
                "n".repeat(201), "en");
        assertThat(identity.email()).isEmpty();
        assertThat(identity.displayName()).isEmpty();
        // 200 code points fit even when they are outside the BMP (two UTF-16 units each).
        String emoji = "💍".repeat(200);
        assertThat(OidcIdentity.fromClaims(ISS, "s", null, null, emoji, null).displayName()).contains(emoji);
    }

    @Test
    void issuerAndSubjectMustFitTheKeyColumns() {
        assertThatIllegalArgumentException().isThrownBy(() -> OidcIdentity.fromClaims(ISS, "", null, null, null, null));
        assertThatIllegalArgumentException().isThrownBy(() -> OidcIdentity.fromClaims("", "s", null, null, null, null));
        assertThatIllegalArgumentException().isThrownBy(
                () -> OidcIdentity.fromClaims(ISS, "s".repeat(256), null, null, null, null));
        assertThat(OidcIdentity.fromClaims(ISS, "s".repeat(255), null, null, null, null).subject().subject()).hasSize(255);
    }

    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "he, HE", "he-IL, HE", "he_IL, HE", "iw, HE", "en, EN", "en-US, EN", "fr, EN", "null, EN", "'', EN", "xx-!!, EN"})
    void localeClaimMapsToASupportedLocale(String claim, SupportedLocale expected) {
        assertThat(SupportedLocale.fromClaim(claim)).isEqualTo(expected);
    }

    @Test
    void localeTagsRoundTrip() {
        for (SupportedLocale locale : SupportedLocale.values()) {
            assertThat(SupportedLocale.fromTag(locale.tag())).isEqualTo(locale);
        }
        assertThatIllegalArgumentException().isThrownBy(() -> SupportedLocale.fromTag("fr"));
    }
}
