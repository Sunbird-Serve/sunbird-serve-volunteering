package org.sunbird.serve.identity.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.DependsOn;
import org.sunbird.serve.identity.api.IdentityMappingAdmin;
import org.sunbird.serve.identity.api.IdentityResolver;
import org.sunbird.serve.identity.internal.DefaultIdentityResolver;
import org.sunbird.serve.identity.internal.JdbcIdentityMappingStore;
import org.sunbird.serve.identity.internal.MappingUserDeletionListener;
import org.sunbird.serve.identity.internal.RcUserClient;
import org.sunbird.serve.identity.internal.UserCache;
import org.sunbird.serve.identity.internal.UserExistence;

import javax.sql.DataSource;

/**
 * IdentityMapping beans. They exist only when the module's own migration is active (identity.flyway.enabled),
 * because the mapping tables are created by that migration. No endpoint is registered here.
 */
@AutoConfiguration(after = {IdentityAutoConfiguration.class, IdentityFlywayAutoConfiguration.class})
@ConditionalOnBean(name = "identityFlyway")
public class IdentityMappingAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public UserExistence identityUserExistence(RcUserClient client, UserCache cache) {
        return new UserExistence(client, cache);
    }

    @Bean
    @DependsOn("identityFlywayInitializer")
    @ConditionalOnMissingBean(JdbcIdentityMappingStore.class)
    public JdbcIdentityMappingStore identityMappingStore(DataSource dataSource, UserExistence existence) {
        return new JdbcIdentityMappingStore(dataSource, existence);
    }

    /** For trusted internal workflows only. Nothing in this module exposes it over HTTP. */
    @Bean
    @ConditionalOnMissingBean(IdentityMappingAdmin.class)
    public IdentityMappingAdmin identityMappingAdmin(JdbcIdentityMappingStore store) {
        return store;
    }

    @Bean
    @ConditionalOnMissingBean(IdentityResolver.class)
    public IdentityResolver identityResolver(JdbcIdentityMappingStore store, UserExistence existence) {
        return new DefaultIdentityResolver(store, existence);
    }

    @Bean
    @ConditionalOnMissingBean(MappingUserDeletionListener.class)
    public MappingUserDeletionListener identityMappingDeletionListener(JdbcIdentityMappingStore store, UserExistence existence) {
        return new MappingUserDeletionListener(store, existence);
    }
}
