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
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;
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
 *
 * <p>D-106: after an answer through a personal link, {@code contentRef} is the personal invitation
 * id. The email then goes to that person, greets them by first name and lists only them and the
 * plus-ones they bring ("Dana +1"); it cancels with {@code GUEST_GONE} when the personal link or
 * the person is gone, erased or anonymized.
 */
@Component
class RsvpConfirmationEmailContent implements EmailContentProvider {

    static final String HOUSEHOLD_GONE = "HOUSEHOLD_GONE";
    static final String WEDDING_GONE = "WEDDING_GONE";
    static final String GUEST_GONE = "GUEST_GONE";

    private final GuestRsvp guests;
    private final PersonalInvitationSql personal;
    private final RsvpSql rsvp;
    private final WeddingQueries weddings;

    RsvpConfirmationEmailContent(GuestRsvp guests, PersonalInvitationSql personal, RsvpSql rsvp,
                                 WeddingQueries weddings) {
        this.guests = guests;
        this.personal = personal;
        this.rsvp = rsvp;
        this.weddings = weddings;
    }

    /** CONCURRENCY §14: one pending confirmation per household (or per personal link, D-106). */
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
        Optional<PersonalRow> link = personal.find(request.weddingId().value(), request.contentRef());
        UUID householdId = link.map(PersonalRow::householdId).orElse(request.contentRef());
        Optional<RsvpHousehold> household = guests.household(request.weddingId(), HouseholdId.of(householdId))
                .filter(h -> !h.anonymized());
        if (household.isEmpty()) {
            return new RenderOutcome.Cancel(link.isPresent() ? GUEST_GONE : HOUSEHOLD_GONE);
        }
        Optional<RsvpMember> self = link.filter(l -> l.anonymizedAt() == null)
                .flatMap(l -> household.get().members().stream()
                        .filter(m -> m.id().value().equals(l.guestId()) && !m.erased()).findFirst());
        if (link.isPresent() && self.isEmpty()) {
            return new RenderOutcome.Cancel(GUEST_GONE);
        }
        Map<UUID, String> names = household.get().members().stream()
                .collect(Collectors.toMap(m -> m.id().value(), RsvpMember::firstName));
        Map<UUID, ResponseRow> answers = rsvp.householdResponses(request.weddingId().value(), householdId)
                .stream().collect(Collectors.toMap(ResponseRow::guestId, r -> r));
        Map<UUID, String> meals = weddings.mealOptions(request.weddingId()).stream()
                .collect(Collectors.toMap(MealOptionRef::id, MealOptionRef::name));
        boolean hebrew = "he".equals(request.locale().getLanguage());
        PublicWeddingDetails w = wedding.get();
        String couple = w.partner1() + w.partner2().map(p -> (hebrew ? " ו" : " & ") + p).orElse("");
        String date = w.eventDate().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)
                .withLocale(hebrew ? Locale.forLanguageTag("he") : Locale.ENGLISH));
        String name = self.map(RsvpMember::firstName).orElse(household.get().displayName());
        // D-106: one adult's own link; D-112: a solo guest. Both speak to the one person.
        boolean onePerson = self.isPresent() || household.get().solo();
        StringBuilder text = new StringBuilder();
        StringBuilder html = new StringBuilder(hebrew ? "<div dir=\"rtl\" lang=\"he\">\n" : "");
        if (hebrew && onePerson) {
            // Draft Hebrew, gender-neutral greeting (D-106, D-112).
            text.append("שלום ").append(name).append(",\n\nתודה! אלה התשובות שלך לחתונה של ").append(couple)
                    .append(" (").append(date).append("):\n\n");
            html.append("<p>שלום ").append(bdi(name)).append(",</p>\n<p>תודה! אלה התשובות שלך לחתונה של ")
                    .append(bdi(couple)).append(" (").append(escape(date)).append("):</p>\n<ul>\n");
        } else if (hebrew) {
            text.append(name).append(" היקרים,\n\nתודה! אלה התשובות שלכם לחתונה של ").append(couple).append(" (")
                    .append(date).append("):\n\n");
            html.append("<p>").append(bdi(name)).append(" היקרים,</p>\n<p>תודה! אלה התשובות שלכם לחתונה של ")
                    .append(bdi(couple)).append(" (").append(escape(date)).append("):</p>\n<ul>\n");
        } else {
            text.append("Dear ").append(name).append(",\n\nThank you! These are your answers for the wedding of ")
                    .append(couple).append(" (").append(date).append("):\n\n");
            html.append("<p>Dear ").append(bdi(name)).append(",</p>\n<p>Thank you! These are your answers for the "
                    + "wedding of ").append(bdi(couple)).append(" (").append(escape(date)).append("):</p>\n<ul>\n");
        }
        for (RsvpMember m : household.get().members()) {
            if (m.erased() || self.isPresent() && !inScope(m, self.get())) {
                continue;
            }
            String member = label(m, names);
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
        String subject = (hebrew ? (onePerson ? "התשובות שלך לחתונה של " : "התשובות שלכם לחתונה של ")
                : "Your RSVP for the wedding of ")
                + couple.replaceAll("[\\r\\n]+", " ");
        return new RenderOutcome.Render(subject, text.toString(), html.toString(),
                weddings.guestReplyTo(request.weddingId()));   // A-09, D-85
    }

    /** D-106: a personal link's summary covers the person and the plus-ones they bring. */
    private static boolean inScope(RsvpMember m, RsvpMember self) {
        return m.id().equals(self.id()) || m.broughtBy().filter(self.id()::equals).isPresent();
    }

    /** A plus-one brought by a member reads "Dana +1" (D-106); everyone else by full name. */
    private static String label(RsvpMember m, Map<UUID, String> firstNames) {
        String full = m.firstName() + m.lastName().map(l -> " " + l).orElse("");
        return m.broughtBy().map(b -> firstNames.get(b.value()))
                .map(bringer -> full + " (" + bringer + " +1)").orElse(full);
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
