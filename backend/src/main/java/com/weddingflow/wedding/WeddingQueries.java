package com.weddingflow.wedding;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.WeddingId;

/**
 * Read API of the {@code wedding} module for other modules (LLD §3.2). Joins the caller's
 * transaction and reads only the given wedding, which must be the one bound in
 * {@code TenantContext}. Grows with its consumers (the rest of LLD §3.2's list arrives with
 * slices 7.5 and 7.8).
 */
public interface WeddingQueries {

    /** Empty when the wedding doesn't exist (deleted). */
    Optional<PublicWeddingDetails> publicDetails(WeddingId wedding);

    /**
     * The couple's contact email (D-85): the {@code Reply-To} of guest emails (A-09). Empty when
     * it isn't set or the wedding doesn't exist. Kept out of {@link PublicWeddingDetails} on
     * purpose: the RSVP page never shows it (UX.md §6.15).
     */
    Optional<String> guestReplyTo(WeddingId wedding);

    /**
     * Every meal option of the wedding, retired ones included, in display order ({@code sort_order},
     * then name). The RSVP page offers only the active ones (WED-5, RSVP-3); old answers keep
     * pointing at retired ones, and their members may keep them (DATABASE_DESIGN §4.2).
     */
    List<MealOptionRef> mealOptions(WeddingId wedding);

    record MealOptionRef(UUID id, String name, boolean active) {
    }
}
