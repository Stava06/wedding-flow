package com.weddingflow.guest.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.guest.internal.domain.Guest;

/** JPA access to {@code guest.guest} for the versioned edits (LLD §1.2); scoped by wedding (US-02). */
public interface GuestRepository extends JpaRepository<Guest, UUID> {

    @Query("select g from Guest g where g.weddingId = ?1 and g.id = ?2")
    Optional<Guest> findInWedding(UUID weddingId, UUID id);
}
