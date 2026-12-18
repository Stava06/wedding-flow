package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * Renders {@code MEMBER_INVITE} emails at send time (HLD §6.3, LLD §3.2): the token is decrypted
 * in memory only and put into the link {@code <base>/invite#<token>} (API.md §B2, the fragment
 * never reaches a server log). Cancels, with a PII-free reason code, when the wedding is read-only
 * ({@code WEDDING_READ_ONLY}) or the invite is no longer pending ({@code INVITE_NOT_PENDING}),
 * which covers the race of an invite created during cancellation (CONC §15.1). Called by the email
 * worker inside a transaction bound to the message's wedding ({@code MANDATORY}).
 */
@Component
class MemberInviteEmailContent implements EmailContentProvider {

    static final String WEDDING_READ_ONLY = "WEDDING_READ_ONLY";
    static final String INVITE_NOT_PENDING = "INVITE_NOT_PENDING";

    private final WeddingSql sql;
    private final TokenCodec tokens;
    private final Clock clock;
    private final String appBaseUrl;

    MemberInviteEmailContent(WeddingSql sql, TokenCodec tokens, Clock clock,
                             @Value("${weddingflow.app.base-url}") String appBaseUrl) {
        this.sql = sql;
        this.tokens = tokens;
        this.clock = clock;
        this.appBaseUrl = appBaseUrl.endsWith("/") ? appBaseUrl.substring(0, appBaseUrl.length() - 1) : appBaseUrl;
    }

    @Override
    public Set<EmailKind> kinds() {
        return Set.of(EmailKind.MEMBER_INVITE);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public RenderOutcome render(RenderRequest request) {
        Optional<WeddingSql.RenderableInvite> found = sql.renderableInvite(request.weddingId().value(),
                request.contentRef());
        if (found.isEmpty()) {
            return new RenderOutcome.Cancel(INVITE_NOT_PENDING);
        }
        WeddingSql.RenderableInvite invite = found.get();
        if (invite.weddingStatus().isReadOnly()) {
            return new RenderOutcome.Cancel(WEDDING_READ_ONLY);
        }
        if (!invite.open() || !invite.expiresAt().isAfter(clock.instant())) {
            return new RenderOutcome.Cancel(INVITE_NOT_PENDING);
        }
        Optional<TokenCodec.RawToken> token = tokens.open(invite.tokenKid(), invite.tokenCiphertext(),
                request.weddingId().value(), request.contentRef());
        if (token.isEmpty()) {
            return new RenderOutcome.Cancel(INVITE_NOT_PENDING);
        }
        String link = appBaseUrl + "/invite#" + token.get().encoded();
        return "he".equals(request.locale().getLanguage())
                ? hebrew(invite.weddingName(), invite.role(), link)
                : english(invite.weddingName(), invite.role(), link);
    }

    private static RenderOutcome.Render english(String wedding, WeddingRole role, String link) {
        String roleText = role == WeddingRole.OWNER ? "a co-owner" : "an editor";
        String subject = "You're invited to help plan " + oneLine(wedding);
        String text = """
                You've been invited to join "%s" on WeddingFlow as %s.

                Accept the invite: %s

                Sign in with this email address to accept. The link works once and expires in 7 days.
                If you weren't expecting this, you can ignore this email.
                """.formatted(wedding, roleText, link);
        String html = """
                <p>You've been invited to join <strong>%s</strong> on WeddingFlow as %s.</p>
                <p><a href="%s">Accept the invite</a></p>
                <p>Sign in with this email address to accept. The link works once and expires in 7 days.
                If you weren't expecting this, you can ignore this email.</p>
                """.formatted(HtmlUtils.htmlEscape(wedding), roleText, HtmlUtils.htmlEscape(link));
        return new RenderOutcome.Render(subject, text, html, Optional.empty());
    }

    private static RenderOutcome.Render hebrew(String wedding, WeddingRole role, String link) {
        String roleText = role == WeddingRole.OWNER ? "בעלים משותפים" : "עורכים";
        String subject = "הוזמנת לעזור בתכנון " + oneLine(wedding);
        String text = """
                הוזמנת להצטרף אל "%s" ב-WeddingFlow בתפקיד %s.

                לקבלת ההזמנה: %s

                יש להתחבר עם כתובת המייל הזו כדי לקבל את ההזמנה. הקישור פועל פעם אחת ותקף ל-7 ימים.
                אם לא ציפית להזמנה, אפשר להתעלם מהמייל.
                """.formatted(wedding, roleText, link);
        String html = """
                <div dir="rtl" lang="he">
                <p>הוזמנת להצטרף אל <strong><bdi>%s</bdi></strong> ב-WeddingFlow בתפקיד %s.</p>
                <p><a href="%s">לקבלת ההזמנה</a></p>
                <p>יש להתחבר עם כתובת המייל הזו כדי לקבל את ההזמנה. הקישור פועל פעם אחת ותקף ל-7 ימים.
                אם לא ציפית להזמנה, אפשר להתעלם מהמייל.</p>
                </div>
                """.formatted(HtmlUtils.htmlEscape(wedding), roleText, HtmlUtils.htmlEscape(link));
        return new RenderOutcome.Render(subject, text, html, Optional.empty());
    }

    /** A subject is one line: a name can't inject a header. */
    private static String oneLine(String value) {
        return value.replaceAll("[\\r\\n]+", " ");
    }
}
