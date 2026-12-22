package com.weddingflow.guest.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.guest.internal.domain.RelationType;

/** JPA access to {@code guest.relation_type} for the versioned edits (D-116); scoped by wedding (US-02). */
public interface RelationTypeRepository extends JpaRepository<RelationType, UUID> {

    @Query("select t from RelationType t where t.weddingId = ?1 and t.id = ?2")
    Optional<RelationType> findInWedding(UUID weddingId, UUID id);

    @Query("select count(t) from RelationType t where t.weddingId = ?1")
    long countInWedding(UUID weddingId);
}
