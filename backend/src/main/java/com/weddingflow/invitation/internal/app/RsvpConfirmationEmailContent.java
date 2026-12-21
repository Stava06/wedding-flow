package com.weddingflow.invitation.internal.app;

import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import com.weddingflow.guest.GuestRsvp;
import com.weddingflow.guest.GuestRsvp.RsvpHousehold;
import com.weddingflow.guest.GuestRsvp.RsvpMember;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.invitation.internal.persistence.RsvpSql.ResponseRow;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingQueries;
import com.weddingflow.wedding.WeddingQueries.MealOptionRef;

/**
 * Renders {@code RSVP_CONFIRMATION} emails (NTF-5, D-18): a summary of the household's answers as
 * they are at send time, so quick edits coalesced into one email show the final state. No link
 * (D-18) and no dietary notes (health-adjacent, PRV-1; the household sees them on its page).
 * Written in the wedding's language (A-09), with {@code Reply-To} set to the couple's contact email
 * when the wedding has one (A-09, D-85), so a guest's reply reaches the couple. User values are
 * HTML-escaped and wrapped in {@code <bdi>}.
 * {@code contentRef} is the household id. Cancels with {@code HOUSEHOLD_GONE} when the household
 * was deleted or anonymized, and {@code WEDDING_GONE} when the wedding no longer exists.
 */
@Component
class RsvpConfirmationEmailContent implements EmailContentProvider {

    static final String HOUSEHOLD_GONE = "HOUSEHOLD_GONE";
    static final String WEDDING_GONE = "WEDDING_GONE";

    private final GuestRsvp guests;
    private final RsvpSql rsvp;
    private final WeddingQueries weddings;

    RsvpConfirmationEmailContent(GuestRsvp guests, RsvpSql rsvp, WeddingQueries weddings) {
        this.guests = guests;
        this.rsvp = rsvp;
        this.weddings = weddings;
    }

    /** CONCURRENCY §14: one pending confirmation per household. */
    static String coalesceKey(UUID household) {
        return "rsvp-confirm:" + household;
    }

    @Override
    public Set<EmailKind> kinds() {
        return Set.of(EmailKind.RSVP_CONFIRMATION);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public RenderOutcome render(RenderRequest request) {
        Optional<PublicWeddingDetails> wedding = weddings.publicDetails(request.weddingId());
        if (wedding.isEmpty()) {
            return new RenderOutcome.Cancel(WEDDING_GONE);
        }
        Optional<RsvpHousehold> household = guests.household(request.weddingId(), HouseholdId.of(request.contentRef()))
                .filter(h -> !h.anonymized());
        if (household.isEmpty()) {
            return new RenderOutcome.Cancel(HOUSEHOLD_GONE);
        }
        Map<UUID, ResponseRow> answers = rsvp.householdResponses(request.weddingId().value(), request.contentRef())
                .stream().collect(Collectors.toMap(ResponseRow::guestId, r -> r));
        Map<UUID, String> meals = weddings.mealOptions(request.weddingId()).stream()
                .collect(Collectors.toMap(MealOptionRef::id, MealOptionRef::name));
        boolean hebrew = "he".equals(request.locale().getLanguage());
        PublicWeddingDetails w = wedding.get();
        String couple = w.partner1() + w.partner2().map(p -> (hebrew ? " ו" : " & ") + p).orElse("");
        String date = w.eventDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                .withLocale(hebrew ? Locale.forLanguageTag("he") : Locale.ENGLISH));
        String name = household.get().displayName();
        boolean solo = household.get().solo();   // D-112: speak to the one person, never "household"
        StringBuilder text = new StringBuilder();
        StringBuilder html = new StringBuilder(hebrew ? "<div dir=\"rtl\" lang=\"he\">\n" : "");
        if (hebrew) {
            String yours = solo ? "תודה! אלה התשובות שלך לחתונה של " : "תודה! אלה התשובות שלכם לחתונה של ";
            text.append(solo ? "שלום " + name + "," : name + " היקרים,").append("\n\n").append(yours).append(couple)
                    .append(" (").append(date).append("):\n\n");
            html.append(solo ? "<p>שלום " + bdi(name) + ",</p>\n" : "<p>" + bdi(name) + " היקרים,</p>\n")
                    .append("<p>").append(yours).append(bdi(couple)).append(" (").append(escape(date))
                    .append("):</p>\n<ul>\n");
        } else {
            text.append("Dear ").append(name).append(",\n\nThank you! These are your answers for the wedding of ")
                    .append(couple).append(" (").append(date).append("):\n\n");
            html.append("<p>Dear ").append(bdi(name)).append(",</p>\n<p>Thank you! These are your answers for the "
                    + "wedding of ").append(bdi(couple)).append(" (").append(escape(date)).append("):</p>\n<ul>\n");
        }
        for (RsvpMember m : household.get().members()) {
            if (m.erased()) {
                continue;
            }
            String member = m.firstName() + m.lastName().map(l -> " " + l).orElse("");
            Optional<ResponseRow> answer = Optional.ofNullable(answers.get(m.id().value()));
            String status = status(answer, hebrew);
            Optional<String> meal = meal(answer, meals);
            String mealLabel = hebrew ? ", מנה: " : ", meal: ";
            text.append("- ").append(member).append(": ").append(status)
                    .append(meal.map(x -> mealLabel + x).orElse("")).append('\n');
            html.append("<li>").append(bdi(member)).append(": ").append(escape(status))
                    .append(meal.map(x -> escape(mealLabel) + bdi(x)).orElse("")).append("</li>\n");
        }
        String outro = hebrew
                ? "אפשר לשנות את התשובות עד המועד האחרון דרך הקישור מההזמנה."
                : "You can change your answers until the RSVP deadline through the link in your invitation.";
        text.append('\n').append(outro).append('\n');
        html.append("</ul>\n<p>").append(escape(outro)).append("</p>\n").append(hebrew ? "</div>\n" : "");
        String subject = (hebrew ? (solo ? "התשובות שלך לחתונה של " : "התשובות שלכם לחתונה של ")
                : "Your RSVP for the wedding of ")
                + couple.replaceAll("[\\r\\n]+", " ");
        return new RenderOutcome.Render(subject, text.toString(), html.toString(),
                weddings.guestReplyTo(request.weddingId()));   // A-09, D-85
    }

    private static String status(Optional<ResponseRow> answer, boolean hebrew) {
        if (answer.isEmpty()) {
            return hebrew ? "טרם השיב/ה" : "no answer yet";
        }
        if (!answer.get().attending()) {
            return hebrew ? "לא מגיע/ה" : "not attending";
        }
        return hebrew ? "מגיע/ה" : "attending";
    }

    private static Optional<String> meal(Optional<ResponseRow> answer, Map<UUID, String> meals) {
        return answer.filter(ResponseRow::attending).map(ResponseRow::mealOptionId).map(meals::get);
    }

    /**
     * Escaped and isolated, so a name in the other script (a Latin name in a Hebrew email, or the
     * reverse) doesn't reorder the sentence around it (ACCESSIBILITY_AND_I18N, like the invitation).
     */
    private static String bdi(String value) {
        return "<bdi>" + escape(value) + "</bdi>";
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value);
    }
}
