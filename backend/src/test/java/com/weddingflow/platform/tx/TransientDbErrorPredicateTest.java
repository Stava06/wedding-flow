package com.weddingflow.platform.tx;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;

/** LLD §7.2: retry 40P01 and 40001 anywhere on the cause chain; D-36: 55P03 is final. */
class TransientDbErrorPredicateTest {

    @Test
    void deadlocksAndSerializationFailuresAreTransientWhereverTheyAreWrapped() {
        assertThat(TransientDbErrorPredicate.isTransient(new SQLException("x", "40P01"))).isTrue();
        assertThat(TransientDbErrorPredicate.isTransient(
                new CannotAcquireLockException("x", new RuntimeException(new SQLException("x", "40001"))))).isTrue();
        assertThat(new TransientDbErrorPredicate().shouldRetry(null, new SQLException("x", "40001"))).isTrue();
    }

    @Test
    void concurrentMovesAreTransient() {
        assertThat(TransientDbErrorPredicate.isTransient(new IllegalStateException(new ConcurrentMoveDetected())))
                .isTrue();
    }

    @Test
    void everythingElseIsFinal() {
        for (String state : new String[] {"55P03", "57014", "23505", "23514", "42501", "08006"}) {
            assertThat(TransientDbErrorPredicate.isTransient(
                    new DataIntegrityViolationException("x", new SQLException("x", state)))).as(state).isFalse();
        }
        assertThat(TransientDbErrorPredicate.isTransient(new RuntimeException("no sql"))).isFalse();
        assertThat(TransientDbErrorPredicate.isTransient(null)).isFalse();
    }

    @Test
    void theFirstSqlStateOnTheChainCounts() {
        SQLException outer = new SQLException("outer", "23505", new SQLException("inner", "40P01"));
        assertThat(SqlStates.sqlState(outer)).contains("23505");
        assertThat(TransientDbErrorPredicate.isTransient(outer)).isFalse();
    }
}
