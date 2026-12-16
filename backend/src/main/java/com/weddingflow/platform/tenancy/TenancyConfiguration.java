package com.weddingflow.platform.tenancy;

import org.springframework.boot.jpa.autoconfigure.JpaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;
import org.springframework.orm.jpa.JpaVendorAdapter;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

/**
 * Installs {@link TenantAwareJpaDialect} (LLD §8.1, spike S1). {@code JpaTransactionManager}
 * takes its dialect from the {@code EntityManagerFactory}, which takes it from the vendor
 * adapter, so the adapter is replaced. Boot backs off its own adapter
 * ({@code @ConditionalOnMissingBean}); this bean applies the same {@code spring.jpa.*}
 * properties that Boot's {@code JpaBaseConfiguration.jpaVendorAdapter()} applies.
 */
@Configuration(proxyBeanMethods = false)
class TenancyConfiguration {

    @Bean
    JpaVendorAdapter jpaVendorAdapter(JpaProperties properties) {
        HibernateJpaVendorAdapter adapter = new TenantAwareHibernateJpaVendorAdapter();
        adapter.setShowSql(properties.isShowSql());
        if (properties.getDatabase() != null) {
            adapter.setDatabase(properties.getDatabase());
        }
        if (properties.getDatabasePlatform() != null) {
            adapter.setDatabasePlatform(properties.getDatabasePlatform());
        }
        adapter.setGenerateDdl(properties.isGenerateDdl());
        return adapter;
    }

    static final class TenantAwareHibernateJpaVendorAdapter extends HibernateJpaVendorAdapter {

        private final TenantAwareJpaDialect dialect = new TenantAwareJpaDialect();

        @Override
        public HibernateJpaDialect getJpaDialect() {
            return dialect;
        }
    }
}
