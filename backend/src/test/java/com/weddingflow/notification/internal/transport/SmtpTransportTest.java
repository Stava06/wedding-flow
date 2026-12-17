package com.weddingflow.notification.internal.transport;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Map;

import jakarta.mail.AuthenticationFailedException;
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
 * Failure classification of {@link SmtpTransport}: 4xx and network errors transient (also during
 * AUTH); 5xx and unbuildable messages permanent, each with a closed G-2 code (PROBLEM_TYPES §6)
 * and a detailed code for the module's tables; rejected credentials are their own result, which
 * pauses the worker.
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

    private static SendResult classifyReply(int reply, String serverText) {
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

    @Test
    void aBadMessageIsAPermanentProviderError() {
        assertThat(SmtpTransport.classify(new MailParseException("bad address")))
                .isEqualTo(SendResult.Failed.permanentFailure("SMTP_MESSAGE_INVALID", EmailFailureCode.PROVIDER_ERROR));
    }

    // ---- authentication (Spring maps every AuthenticationFailedException to MailAuthenticationException)

    /** RFC 4954 §6: 454 is a temporary authentication failure. */
    @Test
    void aTemporaryAuthenticationFailureIsTransient() {
        MailAuthenticationException failure = new MailAuthenticationException(
                new AuthenticationFailedException("454 4.7.0 Temporary authentication failure"));
        assertThat(SmtpTransport.classify(failure)).isEqualTo(SendResult.Failed.transientFailure("SMTP_AUTH_454_4.7.0"));
    }

    @Test
    void rejectedCredentialsPauseTheWorkerInsteadOfFailingTheMessage() {
        MailAuthenticationException failure = new MailAuthenticationException(
                new AuthenticationFailedException("535 5.7.8 Authentication credentials invalid"));
        assertThat(SmtpTransport.classify(failure)).isEqualTo(new SendResult.CredentialsRejected("SMTP_AUTH_535_5.7.8"));
    }

    @Test
    void anAuthenticationFailureWithoutAReplyIsAConfigurationProblem() {
        assertThat(SmtpTransport.classify(new MailAuthenticationException("No authentication mechanisms supported")))
                .isEqualTo(new SendResult.CredentialsRejected("SMTP_AUTH"));
    }

    /** Angus wraps I/O errors during AUTH in an AuthenticationFailedException too. */
    @Test
    void aNetworkErrorDuringAuthenticationIsTransient() {
        MessagingException read = new MessagingException("Exception reading response",
                new SocketTimeoutException("Read timed out"));
        assertThat(SmtpTransport.classify(new MailAuthenticationException(new AuthenticationFailedException(null, read))))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_TIMEOUT"));

        MessagingException connect = new MessagingException("connect", new ConnectException("refused"));
        assertThat(SmtpTransport.classify(new MailAuthenticationException(new AuthenticationFailedException(null, connect))))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_CONNECT"));

        MessagingException reset = new MessagingException("Exception reading response",
                new IOException("Connection reset"));
        assertThat(SmtpTransport.classify(new MailAuthenticationException(new AuthenticationFailedException(null, reset))))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_AUTH_IO"));
    }

    /** An authentication requirement can also arrive as a reply to a later command. */
    @Test
    void anAuthenticationReplyAtMailFromIsRejectedCredentials() {
        assertThat(classifyReply(530, "530 5.7.0 Authentication required"))
                .isEqualTo(new SendResult.CredentialsRejected("SMTP_530_5.7.0"));
        assertThat(classifyReply(454, "454 4.7.0 Temporary authentication failure"))
                .isEqualTo(SendResult.Failed.transientFailure("SMTP_454_4.7.0"));
    }

    @Test
    void codesNeverCarryTheServerText() {
        SendResult failed = SmtpTransport.classify(new MailSendException("x", new SmtpReplyException(550)));
        assertThat(failed).isInstanceOfSatisfying(SendResult.Failed.class,
                f -> assertThat(f.code()).isEqualTo("SMTP_550").doesNotContain("@").doesNotContain("ruth"));
        assertThat(classifyReply(550, "550 5.1.1 <ruth@example.test> unknown")).isInstanceOfSatisfying(
                SendResult.Failed.class, f -> assertThat(f.code()).doesNotContain("@").doesNotContain("ruth"));
    }
}
