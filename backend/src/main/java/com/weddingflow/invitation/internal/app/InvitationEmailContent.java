package com.weddingflow.invitation.internal.app;

import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.weddingflow.guest.GuestRsvp;
import com.weddingflow.guest.GuestRsvp.RsvpHousehold;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingQueries;

/**
 * Renders {@code INVITATION} emails at send time (INV-8, HLD §6.3, LLD §6.3): the wedding's
 * details, the couple's optional message as plain text (escaped, never linkified, TM-A5) and the
 * household's link {@code <base>/rsvp#<token>} (D-22: the fragment never reaches a server log),
 * decrypted in memory only. Cancels with a PII-free code when the invitation is gone
 * ({@code INVITATION_GONE}), its link was revoked ({@code LINK_REVOKED}) or regenerated after the
 * email was queued ({@code LINK_REGENERATED}, CONCURRENCY §16), the wedding left {@code PLANNING}
 * ({@code WEDDING_NOT_PLANNING}, INV-7), or the stored link can't be decrypted
 * ({@code LINK_UNREADABLE}). An invitation for one person (a solo guest, D-112) speaks to them
 * and never says "household". Called by the email worker in a transaction bound to the message's
 * wedding ({@code MANDATORY}).
 */
@Component
class InvitationEmailContent implements EmailContentProvider {

    static final String INVITATION_GONE = "INVITATION_GONE";
    static final String LINK_REVOKED = "LINK_REVOKED";
    static final String LINK_REGENERATED = "LINK_REGENERATED";
    static final String WEDDING_NOT_PLANNING = "WEDDING_NOT_PLANNING";
    static final String LINK_UNREADABLE = "LINK_UNREADABLE";

    private final InvitationSql sql;
    private final WeddingQueries weddings;
    private final GuestRsvp guests;
    private final TokenCodec tokens;
    private final String appBaseUrl;

    InvitationEmailContent(InvitationSql sql, WeddingQueries weddings, GuestRsvp guests, TokenCodec tokens,
                           @Value("${weddingflow.app.base-url}") String appBaseUrl) {
        this.sql = sql;
        this.weddings = weddings;
        this.guests = guests;
        this.tokens = tokens;
        this.appBaseUrl = InvitationService.stripSlash(appBaseUrl);
    }

    @Override
    public Set<EmailKind> kinds() {
        return Set.of(EmailKind.INVITATION);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public RenderOutcome render(RenderRequest request) {
        var wedding = request.weddingId();
        Optional<InvitationSql.InvitationRow> invitation = sql.find(wedding.value(), request.contentRef());
        if (invitation.isEmpty()) {
            return new RenderOutcome.Cancel(INVITATION_GONE);
        }
        Optional<InvitationSql.SealedToken> sealed = sql.tokenOf(wedding.value(), request.contentRef());
        if (sealed.isEmpty()) {
            return new RenderOutcome.Cancel(LINK_REVOKED);
        }
        if (request.contentVersion().isPresent()
                && request.contentVersion().getAsLong() != sealed.get().generation()) {
            return new RenderOutcome.Cancel(LINK_REGENERATED);
        }
        Optional<PublicWeddingDetails> details = weddings.publicDetails(wedding);
        if (details.isEmpty() || details.get().status() != WeddingStatus.PLANNING) {
            return new RenderOutcome.Cancel(WEDDING_NOT_PLANNING);
        }
        HouseholdId householdId = HouseholdId.of(invitation.get().householdId());
        Optional<RsvpHousehold> found = guests.household(wedding, householdId);
        if (found.isEmpty()) {
            return new RenderOutcome.Cancel(INVITATION_GONE);
        }
        RsvpHousehold household = found.get();
        Optional<TokenCodec.RawToken> token = tokens.open(sealed.get().keyId(), sealed.get().ciphertext(),
                wedding.value(), request.contentRef());
        if (token.isEmpty()) {
            return new RenderOutcome.Cancel(LINK_UNREADABLE);
        }
        String link = appBaseUrl + "/rsvp#" + token.get().encoded();
        Optional<String> replyTo = weddings.guestReplyTo(wedding);   // A-09, D-85
        return "he".equals(request.locale().getLanguage())
                ? hebrew(details.get(), household.displayName(), household.solo(), link, replyTo)
                : english(details.get(), household.displayName(), household.solo(), link, replyTo);
    }

    private static RenderOutcome.Render english(PublicWeddingDetails w, String household, boolean solo, String link,
                                                Optional<String> replyTo) {
        String personal = solo ? "This link is personal to you. Please don't forward it."
                : "This link is personal to your household. Please don't forward it.";
        String couple = couple(w, " & ");
        String when = date(w, Locale.ENGLISH) + w.startTime().map(t -> " at " + t).orElse("");
        String where = venue(w);
        String subject = "You're invited to the wedding of " + oneLine(couple);
        StringBuilder text = new StringBuilder()
                .append("Dear ").append(household).append(",\n\n")
                .append(couple).append(" invite you to their wedding.\n\n")
                .append("When: ").append(when).append('\n');
        if (!where.isEmpty()) {
            text.append("Where: ").append(where).append('\n');
        }
        w.invitationMessage().ifPresent(m -> text.append('\n').append(m).append('\n'));
        text.append("\nPlease let us know if you can come: ").append(link).append('\n')
                .append('\n').append(personal).append('\n');
        StringBuilder html = new StringBuilder()
                .append("<p>Dear ").append(escape(household)).append(",</p>\n")
                .append("<p><strong>").append(escape(couple)).append("</strong> invite you to their wedding.</p>\n")
                .append("<p>When: ").append(escape(when)).append("</p>\n");
        if (!where.isEmpty()) {
            html.append("<p>Where: ").append(escape(where)).append("</p>\n");
        }
        w.invitationMessage().ifPresent(m -> html.append("<p>").append(paragraph(m)).append("</p>\n"));
        html.append("<p><a href=\"").append(escape(link)).append("\">Reply to the invitation</a></p>\n")
                .append("<p>").append(personal).append("</p>\n");
        return new RenderOutcome.Render(subject, text.toString(), html.toString(), replyTo);
    }

    /** Hebrew draft wording (the proofread is deferred); the solo form avoids gendered plurals. */
    private static RenderOutcome.Render hebrew(PublicWeddingDetails w, String household, boolean solo, String link,
                                               Optional<String> replyTo) {
        String invite = solo ? " מזמינים אותך לחתונתם." : " מזמינים אתכם לחתונתם.";
        String ask = solo ? "נשמח לדעת אם תוכל/י להגיע: " : "נשמח לדעת אם תגיעו: ";
        String personal = solo ? "הקישור אישי עבורך. אנא אל תעביר/י אותו הלאה."
                : "הקישור אישי למשק הבית שלכם. אנא אל תעבירו אותו הלאה.";
        String couple = couple(w, " ו");
        String when = date(w, Locale.forLanguageTag("he")) + w.startTime().map(t -> " בשעה " + t).orElse("");
        String where = venue(w);
        String subject = "הזמנה לחתונה של " + oneLine(couple);
        StringBuilder text = new StringBuilder()
                .append(solo ? "שלום " + household + "," : household + " היקרים,").append("\n\n")
                .append(couple).append(invite).append("\n\n")
                .append("מתי: ").append(when).append('\n');
        if (!where.isEmpty()) {
            text.append("איפה: ").append(where).append('\n');
        }
        w.invitationMessage().ifPresent(m -> text.append('\n').append(m).append('\n'));
        text.append('\n').append(ask).append(link).append('\n')
                .append('\n').append(personal).append('\n');
        StringBuilder html = new StringBuilder("<div dir=\"rtl\" lang=\"he\">\n")
                .append(solo ? "<p>שלום <bdi>" + escape(household) + "</bdi>,</p>\n"
                        : "<p><bdi>" + escape(household) + "</bdi> היקרים,</p>\n")
                .append("<p><strong><bdi>").append(escape(couple)).append("</bdi></strong>").append(invite)
                .append("</p>\n")
                .append("<p>מתי: ").append(escape(when)).append("</p>\n");
        if (!where.isEmpty()) {
            html.append("<p>איפה: <bdi>").append(escape(where)).append("</bdi></p>\n");
        }
        w.invitationMessage().ifPresent(m -> html.append("<p><bdi>").append(paragraph(m)).append("</bdi></p>\n"));
        html.append("<p><a href=\"").append(escape(link)).append("\">למענה על ההזמנה</a></p>\n")
                .append("<p>").append(personal).append("</p>\n</div>\n");
        return new RenderOutcome.Render(subject, text.toString(), html.toString(), replyTo);
    }

    private static String couple(PublicWeddingDetails w, String and) {
        return w.partner1() + w.partner2().map(p -> and + p).orElse("");
    }

    private static String date(PublicWeddingDetails w, Locale locale) {
        return w.eventDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale));
    }

    private static String venue(PublicWeddingDetails w) {
        return String.join(", ", Stream.of(w.venueName(), w.venueAddress()).flatMap(Optional::stream).toList());
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value);
    }

    /** Plain text in HTML: escaped, line breaks kept, never linkified (TM-A5). */
    private static String paragraph(String value) {
        return escape(value).replace("\r\n", "\n").replace("\n", "<br>\n");
    }

    /** A subject is one line: a name can't inject a header. */
    private static String oneLine(String value) {
        return value.replaceAll("[\\r\\n]+", " ");
    }
}
