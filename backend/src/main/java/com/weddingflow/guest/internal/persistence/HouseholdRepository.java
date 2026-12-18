package com.weddingflow.guest.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.guest.internal.domain.Household;

/** JPA access to {@code guest.household} for the versioned edits (LLD §1.2); scoped by wedding (US-02). */
public interface HouseholdRepository extends JpaRepository<Household, UUID> {

    @Query("select h from Household h where h.weddingId = ?1 and h.id = ?2")
    Optional<Household> findInWedding(UUID weddingId, UUID id);
}
