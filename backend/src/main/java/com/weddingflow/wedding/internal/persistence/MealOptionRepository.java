package com.weddingflow.wedding.internal.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.weddingflow.wedding.internal.domain.MealOption;

/** JPA access to {@code wedding.meal_option}; every query is scoped by {@code wedding_id} (US-02). */
public interface MealOptionRepository extends JpaRepository<MealOption, UUID> {

    @Query("select o from MealOption o where o.weddingId = ?1 and o.id = ?2")
    Optional<MealOption> findInWedding(UUID weddingId, UUID id);

    @Query("select o from MealOption o where o.weddingId = ?1 and o.retiredAt is null"
            + " order by o.sortOrder, lower(o.name), o.id")
    List<MealOption> listActive(UUID weddingId);

    @Query("select o from MealOption o where o.weddingId = ?1 order by o.sortOrder, lower(o.name), o.id")
    List<MealOption> listAll(UUID weddingId);

    @Query("select count(o) from MealOption o where o.weddingId = ?1 and o.retiredAt is null")
    long countActive(UUID weddingId);
}
