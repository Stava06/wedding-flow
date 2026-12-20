package com.weddingflow.seating.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.seating.internal.domain.SeatingTable;

/** JPA access to {@code seating.seating_table} for the versioned edits (LLD §1.2); scoped by wedding (US-02). */
public interface SeatingTableRepository extends JpaRepository<SeatingTable, UUID> {

    @Query("select t from SeatingTable t where t.weddingId = ?1 and t.id = ?2")
    Optional<SeatingTable> findInWedding(UUID weddingId, UUID id);
}
