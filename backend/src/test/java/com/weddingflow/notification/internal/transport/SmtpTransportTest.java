package com.weddingflow.notification.internal.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import jakarta.mail.MessagingException;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;

/** Failure classification of {@link SmtpTransport}: 5xx permanent, 4xx and network errors transient. */
class SmtpTransportTest {

    /** Same shape as Angus Mail's SMTPAddressFailedException / SMTPSendFailedException. */
    static final class SmtpReplyException extends MessagingException {
        private final int returnCode;

        SmtpReplyException(int returnCode) {
            super("server said " + returnCode + " for ruth@example.test");
            this.returnCode = returnCode;
        }

        public int getReturnCode() {
            return returnCode;
        }
    }

    @Test
    void aPermanentReplyCodeIsAPermanentFailure() {
        MessagingException top = new MessagingException("send failed");
        top.setNextException(new SmtpReplyException(550));
        MailSendException failure = new MailSendException(Map.of(new Object(), top));

        assertThat(SmtpTransport.classify(failure)).isEqualTo(new SendResult.Failed(true, "SMTP_550"));
    }

    @Test
    void aTransientReplyCodeIsRetried() {
        MailSendException failure = new MailSendException("send failed", new SmtpReplyException(451));

        assertThat(SmtpTransport.classify(failure)).isEqualTo(new SendResult.Failed(false, "SMTP_451"));
    }

    @Test
    void networkErrorsAreTransient() {
        MessagingException connect = new MessagingException("Couldn't connect", new ConnectException("refused"));
        assertThat(SmtpTransport.classify(new MailSendException("Mail server connection failed", connect)))
                .isEqualTo(new SendResult.Failed(false, "SMTP_CONNECT"));

        MessagingException timeout = new MessagingException("read", new SocketTimeoutException("timed out"));
        assertThat(SmtpTransport.classify(new MailSendException("failed", timeout)))
                .isEqualTo(new SendResult.Failed(false, "SMTP_TIMEOUT"));

        assertThat(SmtpTransport.classify(new MailSendException("unknown")))
                .isEqualTo(new SendResult.Failed(false, "SMTP_ERROR"));
    }

    @Test
    void authenticationIsTransientAndABadMessageIsPermanent() {
        assertThat(SmtpTransport.classify(new MailAuthenticationException("bad credentials")))
                .isEqualTo(new SendResult.Failed(false, "SMTP_AUTH"));
        assertThat(SmtpTransport.classify(new MailParseException("bad address")))
                .isEqualTo(new SendResult.Failed(true, "SMTP_MESSAGE_INVALID"));
    }

    @Test
    void codesNeverCarryTheServerText() {
        SendResult.Failed failed = SmtpTransport.classify(new MailSendException("x", new SmtpReplyException(550)));
        assertThat(failed.code()).doesNotContain("@").doesNotContain("ruth");
    }
}
