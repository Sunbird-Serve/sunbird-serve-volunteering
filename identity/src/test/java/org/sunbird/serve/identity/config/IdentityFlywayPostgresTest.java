package org.sunbird.serve.identity.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Migration tests against a real PostgreSQL. They are skipped when Docker is not available.
 * Each test starts from an empty database with a legacy table in the public schema.
 */
@Testcontainers(disabledWithoutDocker = true)
class IdentityFlywayPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = LegacyHours.class)
    static class JpaHost {
    }

    private JdbcTemplate admin;

    @BeforeEach
    void resetDatabase() {
        admin = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        admin.execute("DROP SCHEMA IF EXISTS identity CASCADE");
        admin.execute("DROP SCHEMA public CASCADE");
        admin.execute("CREATE SCHEMA public");
        admin.execute("DO $$ BEGIN IF EXISTS (SELECT FROM pg_roles WHERE rolname='idapp') THEN DROP OWNED BY idapp; DROP ROLE idapp; END IF; END $$");
        admin.execute("CREATE TABLE public.volunteering_hours (id BIGINT PRIMARY KEY, user_id VARCHAR(255), hours DOUBLE PRECISION)");
        admin.execute("INSERT INTO public.volunteering_hours VALUES (1, 'u1', 2.5), (2, 'u2', 4)");
    }

    private ApplicationContextRunner runner(String... extra) {
        ApplicationContextRunner r = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, IdentityFlywayAutoConfiguration.class,
                        FlywayAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=" + POSTGRES.getUsername(),
                        "spring.datasource.password=" + POSTGRES.getPassword());
        return extra.length == 0 ? r : r.withPropertyValues(extra);
    }

    private String publicFingerprint() {
        List<String> rows = admin.queryForList("""
                SELECT table_name || '.' || column_name || ':' || data_type FROM information_schema.columns
                WHERE table_schema = 'public' ORDER BY 1""", String.class);
        return String.join(",", rows) + "|" + admin.queryForObject("SELECT count(*) FROM public.volunteering_hours", Integer.class);
    }

    @Test
    void freshDatabase_createsIdentitySchemaWithItsOwnHistory() {
        runner().run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertTrue(ctx.containsBean("identityFlyway"));
            assertEquals(1, ctx.getBeansOfType(Flyway.class).size(), "Boot's own Flyway must back off");
        });

        assertEquals(1, admin.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname='identity'", Integer.class));
        assertEquals(2, admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success AND type = 'SQL'", Integer.class));
        assertEquals("1,2", admin.queryForObject("SELECT string_agg(version, ',' ORDER BY installed_rank) FROM identity.flyway_schema_history WHERE type = 'SQL'", String.class));
        assertEquals(0, admin.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema='public' AND table_name='flyway_schema_history'", Integer.class));
        assertEquals("identity_mapping,identity_mapping_event", admin.queryForObject(
                "SELECT string_agg(table_name, ',' ORDER BY table_name) FROM information_schema.tables WHERE table_schema='identity' AND table_name <> 'flyway_schema_history'", String.class));
    }

    @Test
    void existingPublicSchemaAndDataAreUntouched() {
        String before = publicFingerprint();

        runner().run(ctx -> assertNull(ctx.getStartupFailure()));

        assertEquals(before, publicFingerprint());
    }

    @Test
    void repeatedStartupChangesNothing() {
        runner().run(ctx -> assertNull(ctx.getStartupFailure()));
        Object first = admin.queryForMap("SELECT count(*) c, max(installed_on) t, max(checksum) k FROM identity.flyway_schema_history");

        runner().run(ctx -> assertNull(ctx.getStartupFailure()));
        runner().run(ctx -> assertNull(ctx.getStartupFailure()));

        assertEquals(first, admin.queryForMap("SELECT count(*) c, max(installed_on) t, max(checksum) k FROM identity.flyway_schema_history"));
    }

    @Test
    void hibernateValidationOfTheHostSchemaStillPassesAndWaitsForTheMigration() {
        runner("spring.jpa.hibernate.ddl-auto=validate")
                .withConfiguration(AutoConfigurations.of(HibernateJpaAutoConfiguration.class))
                .withUserConfiguration(JpaHost.class)
                .run(ctx -> {
                    assertNull(ctx.getStartupFailure());
                    String[] dependsOn = ctx.getBeanFactory().getBeanDefinition("entityManagerFactory").getDependsOn();
                    assertNotNull(dependsOn);
                    assertTrue(List.of(dependsOn).contains("identityFlywayInitializer"));
                });
    }

    @Test
    void preCreatedSchemaWithRestrictedPrivileges_migratesWithoutCreateSchemaRight() {
        admin.execute("CREATE ROLE idapp LOGIN PASSWORD 'idapp'");
        admin.execute("GRANT CONNECT ON DATABASE " + POSTGRES.getDatabaseName() + " TO idapp");
        admin.execute("GRANT USAGE ON SCHEMA public TO idapp");
        admin.execute("CREATE SCHEMA identity AUTHORIZATION idapp");

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, IdentityFlywayAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=idapp", "spring.datasource.password=idapp",
                        "identity.flyway.create-schema=false")
                .run(ctx -> assertNull(ctx.getStartupFailure()));

        assertEquals(2, admin.queryForObject("SELECT count(*) FROM identity.flyway_schema_history WHERE success AND type = 'SQL'", Integer.class));
    }

    @Test
    void restrictedRoleWithoutPreCreatedSchema_failsClearlyInsteadOfChangingPublic() {
        admin.execute("CREATE ROLE idapp LOGIN PASSWORD 'idapp'");
        admin.execute("GRANT CONNECT ON DATABASE " + POSTGRES.getDatabaseName() + " TO idapp");
        String before = publicFingerprint();

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, IdentityFlywayAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "spring.datasource.username=idapp", "spring.datasource.password=idapp")
                .run(ctx -> assertNotNull(ctx.getStartupFailure()));

        assertEquals(before, publicFingerprint());
    }

    @Test
    void canBeSwitchedOff() {
        runner("identity.flyway.enabled=false", "spring.flyway.enabled=false").run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertFalse(ctx.containsBean("identityFlyway"));
        });
        assertEquals(0, admin.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname='identity'", Integer.class));
    }

    @Test
    void upgradeFromTheFirstIdentityVersionAddsTheMappingTablesAndKeepsEverythingElse() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .schemas("identity").defaultSchema("identity").table("flyway_schema_history")
                .locations(IdentityFlywayAutoConfiguration.LOCATION).target("1").load().migrate();
        assertEquals("1", admin.queryForObject("SELECT string_agg(version, ',') FROM identity.flyway_schema_history WHERE type = 'SQL'", String.class));
        String before = publicFingerprint();

        runner("spring.jpa.hibernate.ddl-auto=validate")
                .withConfiguration(AutoConfigurations.of(HibernateJpaAutoConfiguration.class))
                .withUserConfiguration(JpaHost.class)
                .run(ctx -> assertNull(ctx.getStartupFailure()));

        assertEquals("1,2", admin.queryForObject("SELECT string_agg(version, ',' ORDER BY installed_rank) FROM identity.flyway_schema_history WHERE type = 'SQL'", String.class));
        assertEquals(2, admin.queryForObject("SELECT count(*) FROM information_schema.tables WHERE table_schema='identity' AND table_name LIKE 'identity_mapping%'", Integer.class));
        assertEquals(before, publicFingerprint());
    }

    @Test
    void mappingBeansExistOnlyWhileTheModuleMigrationIsActive() {
        String[] props = {"rc.service.base-url=http://127.0.0.1:1/", "user.cache.refresh-interval-ms=3600000",
                "keycloak.admin.url=http://127.0.0.1:1", "keycloak.admin.realm=r", "keycloak.admin.client-id=c",
                "keycloak.admin.client-secret=s"};
        runner(props).withConfiguration(AutoConfigurations.of(IdentityAutoConfiguration.class, IdentityMappingAutoConfiguration.class))
                .run(ctx -> {
                    assertNull(ctx.getStartupFailure());
                    assertNotNull(ctx.getBean(org.sunbird.serve.identity.api.IdentityResolver.class));
                    assertNotNull(ctx.getBean(org.sunbird.serve.identity.api.IdentityMappingAdmin.class));
                });
        runner(props).withPropertyValues("identity.flyway.enabled=false", "spring.flyway.enabled=false")
                .withConfiguration(AutoConfigurations.of(IdentityAutoConfiguration.class, IdentityMappingAutoConfiguration.class))
                .run(ctx -> {
                    assertNull(ctx.getStartupFailure());
                    assertTrue(ctx.getBeansOfType(org.sunbird.serve.identity.api.IdentityResolver.class).isEmpty());
                });
    }}
