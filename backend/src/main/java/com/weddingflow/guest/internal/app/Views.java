package com.weddingflow.guest.internal.app;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.guest.GuestAnswerProvider.GuestAnswer;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdRow;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRef;

/** Read models returned by the guest application services to the web layer (never entities, LLD §2.1). */
public final class Views {

    private Views() {
    }

    public record GuestView(GuestRow guest, List<TagRef> tags) {

        public GuestView {
            tags = List.copyOf(tags);
        }
    }

    /** A household member with its RSVP answer (G-1); notes are left out for a {@code VIEWER} (D-57). */
    public record MemberView(GuestView guest, Optional<GuestAnswer> answer, boolean dietaryNotesRedacted) {
    }

    public record HouseholdDetailView(HouseholdRow household, List<MemberView> members) {

        public HouseholdDetailView {
            members = List.copyOf(members);
        }
    }

    /** One row of the guest list (GST-3): facet values from {@code GuestFacetProvider}s (LLD §3.3). */
    public record GuestListItemView(GuestRow guest, List<TagRef> tags, String rsvpStatus, String seating,
                                    Optional<UUID> mealOptionId, Optional<UUID> tableId,
                                    Optional<String> tableName, Optional<Integer> tableNumber,
                                    int householdMemberCount) {

        public GuestListItemView {
            tags = List.copyOf(tags);
        }
    }
}
