package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.internal.app.GuestInput;
import com.weddingflow.guest.internal.app.HouseholdInput;
import com.weddingflow.identity.UserProfile;
import com.weddingflow.invitation.internal.app.RsvpPage;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.internal.app.MemberView;

/**
 * HLD §9.1, PR #113 finding 6: records that carry personal data print no name, contact, note or
 * dietary note in {@code toString}, so an accidental log line or exception message can't leak them.
 * Synthetic values only.
 */
class PersonalDataToStringTest {

    private static final String[] SECRETS = {"Dana", "Levi", "dana@example.test", "+972500000001", "nut allergy",
        "The Levi family"};

    @Test
    void guestAndHouseholdInputsHideTheirPersonalFields() {
        GuestInput guest = new GuestInput("Dana", "Levi", AgeGroup.ADULT, true, "dana@example.test",
                "+972500000001", "nut allergy", List.of(), 1, null);
        assertHidden(guest.toString());
        assertThat(guest.toString()).contains("ageGroup=ADULT", "plusOneAllowance=1", "notes=[redacted]");
        assertThat(new GuestInput("Dana", null, null, null, "", null, null, null).toString())
                .contains("lastName=null", "email=[blank]");

        HouseholdInput household = new HouseholdInput("The Levi family", "dana@example.test", "+972500000001", 2,
                "nut allergy");
        assertHidden(household.toString());
        assertThat(household.toString()).contains("plusOneAllowance=2");
    }

    @Test
    void userProfileAndMemberViewHideTheNameAndEmail() {
        UUID id = UUID.randomUUID();
        UserProfile profile = new UserProfile(UserId.of(id), Optional.of("Dana Levi"), Optional.of("dana@example.test"),
                true, "he");
        assertHidden(profile.toString());
        assertThat(profile.toString()).contains(id.toString(), "locale=he");

        MemberView member = new MemberView(id, Optional.of("Dana Levi"), Optional.empty(), WeddingRole.EDITOR,
                Instant.EPOCH, 3);
        assertHidden(member.toString());
        assertThat(member.toString()).contains("email=[none]", "role=EDITOR");
    }

    @Test
    void theRsvpPageHidesNamesAndDietaryNotes() {
        UUID guestId = UUID.randomUUID();
        RsvpPage.Member member = new RsvpPage.Member(guestId, "Dana", Optional.of("Levi"), AgeGroup.ADULT,
                GuestOrigin.MANUAL, Optional.of(new RsvpPage.Answer(true, Optional.empty(), Optional.of("nut allergy"))),
                0, Optional.empty());
        RsvpPage page = new RsvpPage(null, false, Optional.of(LocalDate.of(2027, 5, 1)), "The Levi family", 1, 4,
                List.of(member), List.of(), Optional.empty(), RsvpPage.Scope.HOUSEHOLD);
        assertHidden(page.toString());
        assertThat(page.toString()).contains(guestId.toString(), "attending=true", "dietaryNotes=[redacted]");
    }

    private static void assertHidden(String text) {
        assertThat(text).doesNotContain(SECRETS);
    }
}
