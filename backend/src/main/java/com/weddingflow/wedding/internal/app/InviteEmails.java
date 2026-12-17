package com.weddingflow.wedding.internal.app;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.shared.WeddingId;

/**
 * Queues and cancels {@code MEMBER_INVITE} emails (IAM-6, HLD §6.3) through {@code notification}
 * (L8, the last lock level). Only the invite id travels; the link is rendered at send time by
 * {@link MemberInviteEmailContent}.
 */
@Component
class InviteEmails {

    private final OutboundEmails emails;

    InviteEmails(OutboundEmails emails) {
        this.emails = emails;
    }

    void enqueue(WeddingId wedding, UUID inviteId, String recipient, String locale) {
        emails.enqueue(new EmailRequest.Keyed(wedding, EmailKind.MEMBER_INVITE, inviteId, recipient,
                Locale.forLanguageTag(locale), "member-invite:" + inviteId, OptionalLong.empty(), Optional.empty()));
    }

    void cancel(WeddingId wedding, Collection<UUID> inviteIds) {
        inviteIds.stream().sorted().forEach(id -> emails.cancel(wedding, EmailKind.MEMBER_INVITE, id));
    }

    void deleteAll(WeddingId wedding) {
        emails.cancelAll(wedding);
    }
}
