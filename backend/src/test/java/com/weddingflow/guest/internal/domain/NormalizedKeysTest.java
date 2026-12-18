package com.weddingflow.guest.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** GST-6 normalization (DATABASE_DESIGN §4.3): the keys the duplicate check and the name search use. */
class NormalizedKeysTest {

    @Test
    void namesLoseDiacriticsCaseAndExtraSpaces() {
        assertThat(NormalizedKeys.name("  Leví ", "  CO\u0301HEN  ")).isEqualTo("levi cohen");
        assertThat(NormalizedKeys.name("Zoë", null)).isEqualTo("zoe");
        assertThat(NormalizedKeys.text("Ａｎｎａ\u00a0\u2003Lee")).isEqualTo("anna lee");   // NFKD folds full-width
    }

    @Test
    void hebrewNamesKeepTheirLettersAndLoseNiqqud() {
        assertThat(NormalizedKeys.text("שָׁלוֹם")).isEqualTo("שלום");
    }

    @Test
    void emailAndPhoneKeys() {
        assertThat(NormalizedKeys.email(" Dana@Example.TEST ")).isEqualTo("dana@example.test");
        assertThat(NormalizedKeys.phone("+972 50-123-4567")).isEqualTo("972501234567");
        assertThat(NormalizedKeys.phone("--")).isNull();
        assertThat(NormalizedKeys.email(null)).isNull();
        assertThat(NormalizedKeys.phone(null)).isNull();
    }

    /** U+FDFA decomposes to 18 characters: a valid 100 + 100 name must still fit ck_guest_name_key. */
    @Test
    void keysNeverExceedTheirColumnLimits() {
        String expanding = "\uFDFA".repeat(100);
        assertThat(NormalizedKeys.text(expanding).length()).isGreaterThan(1000);
        assertThat(NormalizedKeys.name(expanding, expanding)).hasSize(NormalizedKeys.NAME_KEY_MAX);
        String emailKey = NormalizedKeys.email("\u0130".repeat(300) + "@example.test");
        assertThat(emailKey.codePointCount(0, emailKey.length())).isEqualTo(NormalizedKeys.EMAIL_KEY_MAX);
        assertThat(NormalizedKeys.cut("a\uD83D\uDE00b", 2)).isEqualTo("a\uD83D\uDE00");
    }
}
