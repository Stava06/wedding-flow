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
        StringBuilder text = new StringBuilder();
        StringBuilder html = new StringBuilder(hebrew ? "<div dir=\"rtl\" lang=\"he\">\n" : "");
        String greeting = hebrew ? household.get().displayName() + " היקרים," : "Dear " + household.get().displayName() + ",";
        String intro = hebrew
                ? "תודה! אלה התשובות שלכם לחתונה של " + couple + " (" + date + "):"
                : "Thank you! These are your answers for the wedding of " + couple + " (" + date + "):";
        text.append(greeting).append("\n\n").append(intro).append("\n\n");
        html.append("<p>").append(escape(greeting)).append("</p>\n<p>").append(escape(intro)).append("</p>\n<ul>\n");
        for (RsvpMember m : household.get().members()) {
            if (m.erased()) {
                continue;
            }
            String name = m.firstName() + m.lastName().map(l -> " " + l).orElse("");
            String line = name + ": " + answer(Optional.ofNullable(answers.get(m.id().value())), meals, hebrew);
            text.append("- ").append(line).append('\n');
            html.append("<li>").append(escape(line)).append("</li>\n");
        }
        String outro = hebrew
                ? "אפשר לשנות את התשובות עד המועד האחרון דרך הקישור מההזמנה."
                : "You can change your answers until the RSVP deadline through the link in your invitation.";
        text.append('\n').append(outro).append('\n');
        html.append("</ul>\n<p>").append(escape(outro)).append("</p>\n").append(hebrew ? "</div>\n" : "");
        String subject = (hebrew ? "התשובות שלכם לחתונה של " : "Your RSVP for the wedding of ")
                + couple.replaceAll("[\\r\\n]+", " ");
        return new RenderOutcome.Render(subject, text.toString(), html.toString(), Optional.empty());
    }

    private static String answer(Optional<ResponseRow> answer, Map<UUID, String> meals, boolean hebrew) {
        if (answer.isEmpty()) {
            return hebrew ? "טרם השיב/ה" : "no answer yet";
        }
        if (!answer.get().attending()) {
            return hebrew ? "לא מגיע/ה" : "not attending";
        }
        String meal = Optional.ofNullable(answer.get().mealOptionId()).map(meals::get)
                .map(name -> (hebrew ? ", מנה: " : ", meal: ") + name).orElse("");
        return (hebrew ? "מגיע/ה" : "attending") + meal;
    }

    private static String escape(String value) {
        return HtmlUtils.htmlEscape(value);
    }
}
