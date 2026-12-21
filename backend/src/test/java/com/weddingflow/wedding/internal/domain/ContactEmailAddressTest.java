package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import jakarta.mail.internet.InternetAddress;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.weddingflow.notification.EmailAddresses;

/**
 * D-85: the couple's contact email becomes a {@code Reply-To} header, so every accepted value must
 * also pass the queue's header check and the SMTP transport's strict address parse; otherwise a
 * couple's typo would fail their guests' emails.
 */
class ContactEmailAddressTest {

    @ParameterizedTest
    @ValueSource(strings = {"couple@example.test", "Dana.Noa@Example.test", "dana+wedding@mail.example.co.il",
            "o'brien@example.test", "x_y-z@sub-domain.example.test", "a!#$%&*/=?^`{|}~@example.test"})
    void acceptedAddressesAreValidReplyToHeaders(String address) {
        assertThat(ContactEmailAddress.isValid(address)).isTrue();
        assertThat(EmailAddresses.isValid(address)).isTrue();
        assertThatCode(() -> new InternetAddress(address, true)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "couple", "couple@", "@example.test", "couple@localhost", "a b@example.test",
            "<x>@example.test", "x@example.test, y@example.test", "x;y@example.test", "\"x\"@example.test",
            ".x@example.test", "x.@example.test", "a..b@example.test", "x(y)@example.test", "x@-example.test",
            "x@example-.test", "x@example..test", "x@@example.test", "dana@דוגמה.test", "דנה@example.test",
            "x@example.test\r\nBcc: y@example.test"})
    void otherShapesAreRefused(String address) {
        assertThat(ContactEmailAddress.isValid(address)).isFalse();
    }

    @Test
    void atMost320Characters() {
        String domain = "@example.test";
        assertThat(ContactEmailAddress.isValid("x".repeat(320 - domain.length()) + domain)).isTrue();
        assertThat(ContactEmailAddress.isValid("x".repeat(321 - domain.length()) + domain)).isFalse();
    }
}
