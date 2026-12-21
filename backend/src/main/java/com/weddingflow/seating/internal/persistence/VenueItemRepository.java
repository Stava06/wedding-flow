package com.weddingflow.seating.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.seating.internal.domain.VenueItem;

/** JPA access to {@code seating.venue_item} for the versioned edits (LLD §1.2); scoped by wedding (US-02). */
public interface VenueItemRepository extends JpaRepository<VenueItem, UUID> {

    @Query("select i from VenueItem i where i.weddingId = ?1 and i.id = ?2")
    Optional<VenueItem> findInWedding(UUID weddingId, UUID id);
}
