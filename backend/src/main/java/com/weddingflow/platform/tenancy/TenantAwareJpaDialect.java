package com.weddingflow.platform.tenancy;

import java.sql.SQLException;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;

import org.hibernate.Session;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;

/**
 * RLS context at transaction begin (LLD §8.1): after Hibernate has acquired the connection and
 * switched autocommit off, run {@link TenantSql#APPLY} on that connection, so the settings are
 * transaction-local and every statement of the transaction (JPA and {@code JdbcClient}) sees them.
 */
final class TenantAwareJpaDialect extends HibernateJpaDialect {

    @Override
    public Object beginTransaction(EntityManager entityManager, TransactionDefinition definition)
            throws PersistenceException, SQLException, TransactionException {
        Object transactionData = super.beginTransaction(entityManager, definition);
        entityManager.unwrap(Session.class)
                .doWork(connection -> TenantSql.apply(connection, TenantHolder.user(), TenantHolder.wedding()));
        return transactionData;
    }
}
