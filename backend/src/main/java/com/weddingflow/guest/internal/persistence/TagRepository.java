package com.weddingflow.guest.internal.persistence;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.guest.internal.domain.Tag;

/** JPA access to {@code guest.tag} for the versioned edits (LLD §1.2); scoped by wedding (US-02). */
public interface TagRepository extends JpaRepository<Tag, UUID> {

    @Query("select t from Tag t where t.weddingId = ?1 and t.id = ?2")
    Optional<Tag> findInWedding(UUID weddingId, UUID id);

    @Query("select count(t) from Tag t where t.weddingId = ?1")
    long countInWedding(UUID weddingId);
}
