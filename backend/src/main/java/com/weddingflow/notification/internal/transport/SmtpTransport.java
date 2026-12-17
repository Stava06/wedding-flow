package com.weddingflow.notification.internal.transport;

import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.OptionalInt;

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
 * <p>Failures are classified by the SMTP reply code where the server gave one: 5xx is permanent,
 * 4xx transient; connection problems and timeouts are transient. Nothing about the message is
 * logged except its id: SMTP error texts often quote the recipient address.
 */
@Component
@ConditionalOnProperty(name = "spring.mail.host")
public class SmtpTransport implements EmailTransport {

    private static final Logger log = LoggerFactory.getLogger(SmtpTransport.class);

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
            return new SendResult.Failed(true, "SMTP_MESSAGE_INVALID");
        }
        try {
            mailSender.send(message);
            return new SendResult.Accepted(messageId);
        } catch (MailException e) {
            SendResult.Failed failed = classify(e);
            log.info("email {} SMTP failure {} ({})", email.messageId(), failed.code(), e.getClass().getSimpleName());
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

    /** Maps a send failure to a code without PII. Package-private for the unit test. */
    static SendResult.Failed classify(MailException e) {
        if (e instanceof MailAuthenticationException) {
            return new SendResult.Failed(false, "SMTP_AUTH");
        }
        if (e instanceof MailParseException || e instanceof MailPreparationException) {
            return new SendResult.Failed(true, "SMTP_MESSAGE_INVALID");
        }
        OptionalInt code = replyCode(e);
        if (code.isPresent()) {
            int reply = code.getAsInt();
            return new SendResult.Failed(reply >= 500, "SMTP_" + reply);
        }
        if (hasCause(e, ConnectException.class) || hasCause(e, UnknownHostException.class)) {
            return new SendResult.Failed(false, "SMTP_CONNECT");
        }
        if (hasCause(e, SocketTimeoutException.class)) {
            return new SendResult.Failed(false, "SMTP_TIMEOUT");
        }
        return new SendResult.Failed(false, "SMTP_ERROR");
    }

    /**
     * The SMTP reply code, from Angus Mail's {@code SMTPSendFailedException} /
     * {@code SMTPAddressFailedException} ({@code getReturnCode()}). Read reflectively, because
     * Angus is a runtime-only dependency behind the Jakarta Mail API.
     */
    private static OptionalInt replyCode(Throwable root) {
        for (Throwable t : causes(root)) {
            try {
                Method getter = t.getClass().getMethod("getReturnCode");
                Object value = getter.invoke(t);
                if (value instanceof Integer reply && reply >= 400 && reply < 600) {
                    return OptionalInt.of(reply);
                }
            } catch (ReflectiveOperationException ignored) {
                // not an SMTP exception with a reply code
            }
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
