package com.weddingflow.wedding.internal.persistence;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.weddingflow.wedding.internal.domain.Wedding;

/** JPA access to {@code wedding.wedding} for the versioned edits (LLD §1.2). */
public interface WeddingRepository extends JpaRepository<Wedding, UUID> {
}
