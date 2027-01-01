package org.sunbird.serve.identity.config;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationInitializer;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.EntityManagerFactoryDependsOnPostProcessor;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * Migrates the database schema owned by the Identity module.
 *
 * <ul>
 *   <li>Schema: {@value #SCHEMA}. The name is fixed and not configurable; it must never be renamed
 *       after a deployment has migrated it.</li>
 *   <li>History: {@code identity.flyway_schema_history}, separate from the host's own history.</li>
 *   <li>Scripts: {@code classpath:db/identity/migration}.</li>
 *   <li>The host's {@code public} schema is never read or changed by these migrations.
 *       There is no baseline and Flyway clean is disabled.</li>
 * </ul>
 *
 * The bean is a plain {@link Flyway}, so Spring Boot's own Flyway configuration backs off and the host
 * is free to run Flyway for its own schema separately.
 */
@AutoConfiguration(
        after = DataSourceAutoConfiguration.class,
        before = {FlywayAutoConfiguration.class, HibernateJpaAutoConfiguration.class})
@ConditionalOnClass(Flyway.class)
@ConditionalOnSingleCandidate(DataSource.class)
@ConditionalOnProperty(prefix = "identity.flyway", name = "enabled", havingValue = "true", matchIfMissing = true)
public class IdentityFlywayAutoConfiguration {

    public static final String SCHEMA = "identity";
    public static final String LOCATION = "classpath:db/identity/migration";
    public static final String HISTORY_TABLE = "flyway_schema_history";

    /**
     * @param createSchema true (default) lets the module create the schema if it is missing. Set to false
     *                     when a DBA pre-creates the schema and the application role may not create schemas.
     */
    @Bean
    @ConditionalOnMissingBean(name = "identityFlyway")
    public Flyway identityFlyway(DataSource dataSource,
                                 @Value("${identity.flyway.create-schema:true}") boolean createSchema) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(SCHEMA)
                .defaultSchema(SCHEMA)
                .createSchemas(createSchema)
                .table(HISTORY_TABLE)
                .locations(LOCATION)
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .cleanDisabled(true)
                .load();
    }

    @Bean
    @ConditionalOnMissingBean(name = "identityFlywayInitializer")
    public FlywayMigrationInitializer identityFlywayInitializer(Flyway identityFlyway) {
        return new FlywayMigrationInitializer(identityFlyway, null);
    }

    /** Makes the JPA EntityManagerFactory (and so Hibernate validation) wait until the migration has run. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "jakarta.persistence.EntityManagerFactory")
    static class IdentityFlywayJpaDependency {

        @Bean
        static EntityManagerFactoryDependsOnPostProcessor identityFlywayEntityManagerFactoryDependsOnPostProcessor() {
            return new EntityManagerFactoryDependsOnPostProcessor("identityFlywayInitializer");
        }
    }
}
