package com.weddingflow.notification.internal.transport;

import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import com.weddingflow.notification.EmailFailureCode;

/**
 * SMTP {@link EmailTransport} (NTF-1, LLD §3.6 {@code SmtpTransport}; D-69): Mailpit locally,
 * a provider's SMTP endpoint for the demo (ADR-006). Active when {@code spring.mail.host} is set,
 * the same condition as Boot's {@code JavaMailSender} auto-configuration.
 *
 * <p>Builds a {@code multipart/alternative} UTF-8 message (text and HTML, both as rendered by the
 * content provider, which escapes user values) with {@code Reply-To}, a {@code Message-ID}
 * derived from the queue row id (stable across retries, so a resend after a crash is
 * recognisable as the same message, HLD §6.3 risk R5) and {@code Auto-Submitted:
 * auto-generated} (RFC 3834, so auto-responders don't reply).
 *
 * <p><b>Failure classification</b> ({@link #classify}). Each failure gets a detailed code for the
 * {@code notification} tables ({@code SMTP_<reply>[_<enhanced status>]}, {@code SMTP_CONNECT},
 * …) and, when permanent, one of the closed G-2 codes of PROBLEM_TYPES §6
 * ({@link EmailFailureCode}), which is all that leaves the module:
 * <ul>
 *   <li>4xx replies, connection problems, timeouts and unknown errors are transient (retried
 *       with backoff; after the 6th attempt the worker reports {@code MAX_ATTEMPTS}).</li>
 *   <li>5xx with an enhanced status 5.1.x, or 550/551/553 without one: {@code INVALID_RECIPIENT}.
 *       </li>
 *   <li>5xx with an enhanced status 5.7.x, or 554 without one: {@code REJECTED}.</li>
 *   <li>Any other 5xx, a message that can't be built, and authentication failures:
 *       {@code PROVIDER_ERROR}.</li>
 * </ul>
 * <b>Authentication is permanent</b>, as PROBLEM_TYPES §6 lists authentication and configuration
 * errors under {@code PROVIDER_ERROR}. The alternative, retrying it as transient, would deliver
 * the backlog once a broken credential is fixed (within the ~15 h retry window), but it would
 * also hide a misconfiguration for hours behind {@code SENDING} invitations and then report it as
 * {@code MAX_ATTEMPTS}, the wrong remedy. Failing fast shows {@code PROVIDER_ERROR} at once, and
 * the couple re-sends after the operator fixes the credential; the failure is logged at
 * {@code ERROR} so the operator sees it.
 *
 * <p>Nothing about the message is logged except its id: SMTP error texts often quote the
 * recipient address. The server text is only matched for the enhanced status code, never stored.
 */
@Component
@ConditionalOnProperty(name = "spring.mail.host")
public class SmtpTransport implements EmailTransport {

    private static final Logger log = LoggerFactory.getLogger(SmtpTransport.class);

    /** RFC 4954 §6: authentication required, failed, or needing encryption first. */
    private static final Set<Integer> AUTH_REPLIES = Set.of(530, 534, 535, 538);

    /** An enhanced status code (RFC 3463) right after the reply code: {@code 550 5.1.1 …}. */
    private static final Pattern ENHANCED_STATUS = Pattern.compile("^\\s*(\\d)\\d\\d[ -]([245]\\.\\d{1,3}\\.\\d{1,3})\\b");

    private final JavaMailSender mailSender;

    public SmtpTransport(JavaMailSender mailSender) {
        this.mailSender = mailSender;
    }

    @Override
    public SendResult send(OutgoingEmail email) {
        MimeMessage message;
        String messageId;
        try {
            InternetAddress from = new InternetAddress(email.from(), true);
            messageId = "<" + email.idempotencyKey() + "@" + domainOf(from) + ">";
            message = new FixedIdMimeMessage(mailSender.createMimeMessage(), messageId);
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(new InternetAddress(email.to(), true));
            if (email.replyTo().isPresent()) {
                helper.setReplyTo(new InternetAddress(email.replyTo().get(), true));
            }
            helper.setSubject(email.subject());
            message.setContent(alternative(email));
            message.setHeader("Auto-Submitted", "auto-generated");
        } catch (MessagingException | MailException e) {
            log.warn("email {} could not be built: {}", email.messageId(), e.getClass().getSimpleName());
            return SendResult.Failed.permanentFailure("SMTP_MESSAGE_INVALID", EmailFailureCode.PROVIDER_ERROR);
        }
        try {
            mailSender.send(message);
            return new SendResult.Accepted(messageId);
        } catch (MailException e) {
            SendResult.Failed failed = classify(e);
            if (e instanceof MailAuthenticationException) {
                log.error("email {} SMTP authentication failed: check the SMTP credentials", email.messageId());
            } else {
                log.info("email {} SMTP failure {} ({})", email.messageId(), failed.code(),
                        e.getClass().getSimpleName());
            }
            return failed;
        }
    }

    /** {@code multipart/alternative}: plain text first, HTML last (RFC 2046 §5.1.4: preferred last). */
    private static MimeMultipart alternative(OutgoingEmail email) throws MessagingException {
        MimeBodyPart text = new MimeBodyPart();
        text.setText(email.text(), StandardCharsets.UTF_8.name(), "plain");
        MimeBodyPart html = new MimeBodyPart();
        html.setText(email.html(), StandardCharsets.UTF_8.name(), "html");
        MimeMultipart alternative = new MimeMultipart("alternative");
        alternative.addBodyPart(text);
        alternative.addBodyPart(html);
        return alternative;
    }

    /** Maps a send failure to codes without PII (see the class comment). Package-private for the unit test. */
    static SendResult.Failed classify(MailException e) {
        if (e instanceof MailAuthenticationException) {
            return SendResult.Failed.permanentFailure("SMTP_AUTH", EmailFailureCode.PROVIDER_ERROR);
        }
        if (e instanceof MailParseException || e instanceof MailPreparationException) {
            return SendResult.Failed.permanentFailure("SMTP_MESSAGE_INVALID", EmailFailureCode.PROVIDER_ERROR);
        }
        Optional<Reply> reply = reply(e);
        if (reply.isPresent()) {
            Reply r = reply.get();
            String code = "SMTP_" + r.code() + r.enhanced().map(status -> "_" + status).orElse("");
            return r.code() >= 500
                    ? SendResult.Failed.permanentFailure(code, closedCode(r))
                    : SendResult.Failed.transientFailure(code);
        }
        if (hasCause(e, ConnectException.class) || hasCause(e, UnknownHostException.class)) {
            return SendResult.Failed.transientFailure("SMTP_CONNECT");
        }
        if (hasCause(e, SocketTimeoutException.class)) {
            return SendResult.Failed.transientFailure("SMTP_TIMEOUT");
        }
        return SendResult.Failed.transientFailure("SMTP_ERROR");
    }

    /** PROBLEM_TYPES §6 for a 5xx reply. */
    private static EmailFailureCode closedCode(Reply reply) {
        if (AUTH_REPLIES.contains(reply.code())) {
            return EmailFailureCode.PROVIDER_ERROR;     // 5.7.x as well, but not a recipient policy
        }
        if (reply.enhanced().isPresent()) {
            String status = reply.enhanced().get();
            if (status.startsWith("5.1.")) {
                return EmailFailureCode.INVALID_RECIPIENT;
            }
            if (status.startsWith("5.7.")) {
                return EmailFailureCode.REJECTED;
            }
        }
        return switch (reply.code()) {
            case 550, 551, 553 -> EmailFailureCode.INVALID_RECIPIENT;
            case 554 -> EmailFailureCode.REJECTED;
            default -> EmailFailureCode.PROVIDER_ERROR;
        };
    }

    /** An SMTP reply: the code, and the enhanced status code when the server sent one. */
    private record Reply(int code, Optional<String> enhanced) { }

    /**
     * The SMTP reply in the failure: the first exception with a reply code and an enhanced
     * status, else the first with a reply code. Angus wraps the per-recipient
     * {@code SMTPAddressFailedException} (which has the server's reply line, with the enhanced
     * status) in a summary exception that may carry a reply code but no status.
     */
    private static Optional<Reply> reply(Throwable root) {
        Optional<Reply> first = Optional.empty();
        for (Throwable t : causes(root)) {
            OptionalInt code = replyCode(t);
            if (code.isEmpty()) {
                continue;
            }
            Reply reply = new Reply(code.getAsInt(), enhancedStatus(code.getAsInt(), t.getMessage()));
            if (reply.enhanced().isPresent()) {
                return Optional.of(reply);
            }
            if (first.isEmpty()) {
                first = Optional.of(reply);
            }
        }
        return first;
    }

    /** The enhanced status at the start of the server's reply line, if its class matches the reply's. */
    private static Optional<String> enhancedStatus(int reply, String serverText) {
        if (serverText == null) {
            return Optional.empty();
        }
        Matcher m = ENHANCED_STATUS.matcher(serverText);
        String replyClass = String.valueOf(reply / 100);
        if (m.find() && m.group(1).equals(replyClass) && m.group(2).startsWith(replyClass)) {
            return Optional.of(m.group(2));
        }
        return Optional.empty();
    }

    /**
     * The SMTP reply code of one exception, from Angus Mail's {@code SMTPSendFailedException} /
     * {@code SMTPAddressFailedException} ({@code getReturnCode()}). Read reflectively, because
     * Angus is a runtime-only dependency behind the Jakarta Mail API.
     */
    private static OptionalInt replyCode(Throwable t) {
        try {
            Method getter = t.getClass().getMethod("getReturnCode");
            Object value = getter.invoke(t);
            if (value instanceof Integer reply && reply >= 400 && reply < 600) {
                return OptionalInt.of(reply);
            }
        } catch (ReflectiveOperationException ignored) {
            // not an SMTP exception with a reply code
        }
        return OptionalInt.empty();
    }

    private static boolean hasCause(Throwable root, Class<? extends Throwable> type) {
        return causes(root).stream().anyMatch(type::isInstance);
    }

    /** The cause chain plus Jakarta Mail's {@code getNextException()} chain and failed messages. */
    private static java.util.List<Throwable> causes(Throwable root) {
        java.util.List<Throwable> all = new java.util.ArrayList<>();
        java.util.Deque<Throwable> todo = new java.util.ArrayDeque<>();
        todo.add(root);
        while (!todo.isEmpty() && all.size() < 32) {
            Throwable t = todo.poll();
            if (t == null || all.contains(t)) {
                continue;
            }
            all.add(t);
            Optional.ofNullable(t.getCause()).ifPresent(todo::add);
            if (t instanceof MessagingException me && me.getNextException() != null) {
                todo.add(me.getNextException());
            }
            if (t instanceof org.springframework.mail.MailSendException send) {
                send.getFailedMessages().values().forEach(todo::add);
            }
        }
        return all;
    }

    private static String domainOf(InternetAddress from) {
        String address = from.getAddress();
        return address.substring(address.lastIndexOf('@') + 1);
    }

    /** Keeps our {@code Message-ID}: {@code MimeMessage.saveChanges()} would replace it. */
    private static final class FixedIdMimeMessage extends MimeMessage {

        private final String messageId;

        FixedIdMimeMessage(MimeMessage session, String messageId) {
            super(session.getSession());
            this.messageId = messageId;
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", messageId);
        }
    }
}
