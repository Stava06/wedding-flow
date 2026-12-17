package com.weddingflow.notification.internal.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailSendException;

import com.weddingflow.notification.EmailFailureCode;

/**
 * Failure classification of {@link SmtpTransport}: 4xx and network errors transient; 5xx,
 * authentication and unbuildable messages permanent, each with a closed G-2 code (PROBLEM_TYPES
 * §6) and a detailed code for the module's tables.
 */
class SmtpTransportTest {

    /** Same shape as Angus Mail's SMTPAddressFailedException / SMTPSendFailedException. */
    static final class SmtpReplyException extends MessagingException {
        private final int returnCode;

        SmtpReplyException(int returnCode, String serverText) {
            super(serverText);
            this.returnCode = returnCode;
        }

        SmtpReplyException(int returnCode) {
            this(returnCode, returnCode + " rejected <ruth@example.test>");
        }

        public int getReturnCode() {
            return returnCode;
        }
    }

    private static SendResult.Failed classifyReply(int reply, String serverText) {
        MessagingException top = new MessagingException("send failed");
        top.setNextException(new SmtpReplyException(reply, serverText));
        return SmtpTransport.classify(new MailSendException(Map.of(new Object(), top)));
    }

    @ParameterizedTest(name = "{0} \"{1}\" -> {2} / {3}")
    @CsvSource(delimiter = '|', textBlock = """
            550 | 550 5.1.1 <ruth@example.test>: Recipient address rejected: User unknown | SMTP_550_5.1.1 | INVALID_RECIPIENT
            553 | 553 5.1.3 Invalid address                                                 | SMTP_553_5.1.3 | INVALID_RECIPIENT
            550 | 550 Mailbox unavailable                                                   | SMTP_550       | INVALID_RECIPIENT
            551 | 551 User not local                                                        | SMTP_551       | INVALID_RECIPIENT
            550 | 550 5.7.1 Message rejected as spam                                        | SMTP_550_5.7.1 | REJECTED
            554 | 554 Transaction failed                                                    | SMTP_554       | REJECTED
            554 | 554-5.7.1 Suppressed address                                              | SMTP_554_5.7.1 | REJECTED
            552 | 552 5.3.4 Message size exceeds fixed limit                                | SMTP_552_5.3.4 | PROVIDER_ERROR
            535 | 535 5.7.8 Authentication credentials invalid                              | SMTP_535_5.7.8 | PROVIDER_ERROR
            500 | 500 Syntax error                                                          | SMTP_500       | PROVIDER_ERROR
            550 | 550 4.1.1 inconsistent status class is ignored                            | SMTP_550       | INVALID_RECIPIENT
            """)
    void permanentRepliesMapToTheClosedCodes(int reply, String serverText, String detail, EmailFailureCode closed) {
        assertThat(classifyReply(reply, serverText))
                .isEqualTo(SendResult.Failed.permanentFailure(detail, closed));
    }

    /** The real Angus Mail exception: its message is the server reply line. */
    @Test
    void anAngusAddressFailureIsClassifiedByItsReply() throws Exception {
        MessagingException rcpt = new org.eclipse.angus.mail.smtp.SMTPAddressFailedException(
                new InternetAddress("ruth@example.test"), "RCPT TO:<ruth@example.test>", 550,
                "550 5.1.1 <ruth@example.test>: Recipient address rejected: User unknown\n");
        MessagingException top = new org.eclipse.angus.mail.smtp.SMTPSendFailedException("RCPT", 550,
                "Invalid Addresses", rcpt, null, null, null);
        assertThat(SmtpTransport.classify(new MailSendException(Map.of(new Object(), top))))
                .isEqualTo(SendResult.Failed.permanentFailure("SMTP_550_5.1.1", EmailFailureCode.INVALID_RECIPIENT));
    }

    @Test
    void aTransientReplyCodeIsRetried() {
        assertThat(classifyReply(451, "451 4.7.1 Try again later"))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_451_4.7.1"));
        MailSendException failure = new MailSendException("send failed", new SmtpReplyException(421, "421 busy"));
        assertThat(SmtpTransport.classify(failure)).isEqualTo(SendResult.Failed.transientFailure("SMTP_421"));
    }

    @Test
    void networkErrorsAreTransient() {
        MessagingException connect = new MessagingException("Couldn't connect", new ConnectException("refused"));
        assertThat(SmtpTransport.classify(new MailSendException("Mail server connection failed", connect)))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_CONNECT"));

        MessagingException timeout = new MessagingException("read", new SocketTimeoutException("timed out"));
        assertThat(SmtpTransport.classify(new MailSendException("failed", timeout)))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_TIMEOUT"));

        assertThat(SmtpTransport.classify(new MailSendException("unknown")))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_ERROR"));
    }

    /** PROBLEM_TYPES §6: authentication and configuration errors are PROVIDER_ERROR (permanent). */
    @Test
    void authenticationAndABadMessageArePermanentProviderErrors() {
        assertThat(SmtpTransport.classify(new MailAuthenticationException("bad credentials")))
                .isEqualTo(SendResult.Failed.permanentFailure("SMTP_AUTH", EmailFailureCode.PROVIDER_ERROR));
        assertThat(SmtpTransport.classify(new MailParseException("bad address")))
                .isEqualTo(SendResult.Failed.permanentFailure("SMTP_MESSAGE_INVALID", EmailFailureCode.PROVIDER_ERROR));
    }

    @Test
    void codesNeverCarryTheServerText() {
        SendResult.Failed failed = SmtpTransport.classify(new MailSendException("x", new SmtpReplyException(550)));
        assertThat(failed.code()).isEqualTo("SMTP_550").doesNotContain("@").doesNotContain("ruth");
        assertThat(classifyReply(550, "550 5.1.1 <ruth@example.test> unknown").code())
                .doesNotContain("@").doesNotContain("ruth");
    }
}
