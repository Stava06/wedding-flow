package com.weddingflow.wedding.internal.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.wedding.internal.domain.WeddingMember;

/** JPA access to {@code wedding.wedding_member}; every query is scoped by {@code wedding_id}. */
public interface WeddingMemberRepository extends JpaRepository<WeddingMember, WeddingMember.Key> {

    @Query("select m from WeddingMember m where m.weddingId = ?1 order by m.createdAt, m.userId")
    List<WeddingMember> listInWedding(UUID weddingId);

    @Query("select m from WeddingMember m where m.weddingId = ?1 and m.userId = ?2")
    Optional<WeddingMember> findInWedding(UUID weddingId, UUID userId);
}
