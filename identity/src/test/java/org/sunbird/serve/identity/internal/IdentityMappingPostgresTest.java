package org.sunbird.serve.identity.internal;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMapping;
import org.sunbird.serve.identity.api.IdentityMappingException;
import org.sunbird.serve.identity.api.IdentityMappingException.Reason;
import org.sunbird.serve.identity.api.IdentityOperationException;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.MappingActor;
import org.sunbird.serve.identity.api.MappingChange;
import org.sunbird.serve.identity.api.MappingEvent;
import org.sunbird.serve.identity.api.MappingEventType;
import org.sunbird.serve.identity.api.MappingOutcome;
import org.sunbird.serve.identity.api.MappingStatus;
import org.sunbird.serve.identity.api.Resolution;
import org.sunbird.serve.identity.api.ResolutionStatus;
import org.sunbird.serve.identity.config.IdentityFlywayAutoConfiguration;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/** The mapping rules, proven against a real PostgreSQL. Skipped when Docker is not available. */
@Testcontainers(disabledWithoutDocker = true)
class IdentityMappingPostgresTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String ISS = "https://keycloak.example.test/realms/serve";
    private static final MappingActor ACTOR = new MappingActor("test-workflow", "unit test");

    private DriverManagerDataSource ds;
    private JdbcTemplate jdbc;
    private final Set<String> users = ConcurrentHashMap.newKeySet();
    private JdbcIdentityMappingStore store;
    private DefaultIdentityResolver resolver;

    @BeforeEach
    void setUp() {
        ds = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP SCHEMA IF EXISTS identity CASCADE");
        Flyway.configure().dataSource(ds).schemas(IdentityFlywayAutoConfiguration.SCHEMA).defaultSchema(IdentityFlywayAutoConfiguration.SCHEMA)
                .table(IdentityFlywayAutoConfiguration.HISTORY_TABLE).locations(IdentityFlywayAutoConfiguration.LOCATION).load().migrate();
        users.clear();
        users.addAll(List.of("u1", "u2", "u3"));
        store = new JdbcIdentityMappingStore(ds, users::contains);
        resolver = new DefaultIdentityResolver(store, users::contains);
    }

    private static ExternalIdentity id(String subject) {
        return new ExternalIdentity(ISS, subject);
    }

    private IdentityMappingException refused(Callable<?> call) {
        try {
            call.call();
        } catch (IdentityMappingException e) {
            return e;
        } catch (Exception e) {
            throw new AssertionError("unexpected " + e, e);
        }
        throw new AssertionError("expected the write to be refused");
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM identity.identity_mapping", Integer.class);
    }

    @Test
    void establishesAndResolves() {
        MappingChange change = store.establish(id("kc-1"), "u1", ACTOR);

        assertEquals(MappingOutcome.CREATED, change.outcome());
        assertEquals(MappingStatus.ACTIVE, change.mapping().status());
        Resolution r = resolver.resolve(id("kc-1"));
        assertEquals(ResolutionStatus.RESOLVED, r.status());
        assertEquals("u1", r.userId());
        assertEquals(change.mapping().id(), r.mappingId());
    }

    @Test
    void establishingTheSameMappingAgainChangesNothing() {
        store.establish(id("kc-1"), "u1", ACTOR);

        MappingChange again = store.establish(id("kc-1"), "u1", ACTOR);

        assertEquals(MappingOutcome.ALREADY_ESTABLISHED, again.outcome());
        assertEquals(1, rows());
        assertEquals(1, store.history(id("kc-1")).size());
    }

    @Test
    void duplicateIssuerAndSubjectForAnotherUserIsRefused() {
        store.establish(id("kc-1"), "u1", ACTOR);

        assertEquals(Reason.IDENTITY_MAPPED_TO_OTHER_USER, refused(() -> store.establish(id("kc-1"), "u2", ACTOR)).getReason());

        assertEquals("u1", store.find(id("kc-1")).orElseThrow().userId());
        assertEquals(1, rows());
    }

    @Test
    void sameSubjectFromAnotherIssuerIsAnotherIdentity() {
        store.establish(id("kc-1"), "u1", ACTOR);

        store.establish(new ExternalIdentity("https://other.example.test/realms/x", "kc-1"), "u2", ACTOR);

        assertEquals(2, rows());
    }

    @Test
    void aUserCannotHaveTwoActiveIdentities() {
        store.establish(id("kc-1"), "u1", ACTOR);

        assertEquals(Reason.USER_HAS_ACTIVE_IDENTITY, refused(() -> store.establish(id("kc-2"), "u1", ACTOR)).getReason());

        assertEquals(1, rows());
    }

    @Test
    void aMissingUserIsRefusedAndNothingIsWritten() {
        assertEquals(Reason.USER_NOT_FOUND, refused(() -> store.establish(id("kc-1"), "ghost", ACTOR)).getReason());

        assertEquals(0, rows());
    }

    @Test
    void concurrentCreationOfTheSameIdentityForDifferentUsersYieldsOne() throws Exception {
        users.addAll(List.of("c0", "c1", "c2", "c3", "c4", "c5", "c6", "c7", "c8", "c9"));
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String user = "c" + i;
            tasks.add(() -> outcomeOf(() -> store.establish(id("race"), user, ACTOR)));
        }

        List<Object> results = runTogether(tasks);

        assertEquals(1, results.stream().filter(MappingOutcome.CREATED::equals).count());
        assertEquals(1, rows());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM identity.identity_mapping_event", Integer.class));
    }

    @Test
    void concurrentCreationOfManyIdentitiesForOneUserYieldsOneActive() throws Exception {
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String subject = "kc-" + i;
            tasks.add(() -> outcomeOf(() -> store.establish(id(subject), "u1", ACTOR)));
        }

        List<Object> results = runTogether(tasks);

        assertEquals(1, results.stream().filter(MappingOutcome.CREATED::equals).count());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM identity.identity_mapping WHERE user_id='u1' AND status='ACTIVE'", Integer.class));
    }

    @Test
    void concurrentCreationOfTheSameMappingIsIdempotent() throws Exception {
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> outcomeOf(() -> store.establish(id("same"), "u1", ACTOR)));
        }

        List<Object> results = runTogether(tasks);

        assertEquals(1, results.stream().filter(MappingOutcome.CREATED::equals).count());
        assertEquals(9, results.stream().filter(MappingOutcome.ALREADY_ESTABLISHED::equals).count());
        assertEquals(1, rows());
    }

    @Test
    void revokedMappingsDoNotResolveAndStayInTheHistory() {
        store.establish(id("kc-1"), "u1", ACTOR);

        MappingChange revoked = store.revoke(id("kc-1"), new MappingActor("admin:bob", "left"));

        assertEquals(MappingOutcome.REVOKED, revoked.outcome());
        assertNotNull(revoked.mapping().revokedAt());
        assertEquals(ResolutionStatus.REVOKED, resolver.resolve(id("kc-1")).status());
        assertEquals(MappingOutcome.ALREADY_REVOKED, store.revoke(id("kc-1"), ACTOR).outcome());
        assertEquals(Reason.NOT_FOUND, refused(() -> store.revoke(id("nobody"), ACTOR)).getReason());
        assertEquals(Reason.IDENTITY_REVOKED, refused(() -> store.establish(id("kc-1"), "u1", ACTOR)).getReason());
        List<MappingEvent> history = store.history(id("kc-1"));
        assertEquals(List.of(MappingEventType.ESTABLISHED, MappingEventType.REVOKED), history.stream().map(MappingEvent::type).toList());
        assertEquals("admin:bob", history.get(1).actor());
        assertEquals("left", history.get(1).reason());
        // after revocation the User may have a new identity
        store.establish(id("kc-2"), "u1", ACTOR);
    }

    @Test
    void unknownIdentityIsNotMapped() {
        assertEquals(ResolutionStatus.NOT_MAPPED, resolver.resolve(id("nobody")).status());
    }

    @Test
    void replacementRevokesTheOldAndCreatesTheNewAtomically() {
        store.establish(id("old"), "u1", ACTOR);

        MappingChange change = store.replace("u1", id("new"), new MappingActor("admin:bob", "account recreated"));

        assertEquals(MappingOutcome.REPLACED, change.outcome());
        assertEquals(ResolutionStatus.REVOKED, resolver.resolve(id("old")).status());
        assertEquals("u1", resolver.resolve(id("new")).userId());
        assertEquals("new", store.findActiveForUser("u1").orElseThrow().identity().subject());
        assertEquals(List.of(MappingEventType.ESTABLISHED, MappingEventType.REVOKED, MappingEventType.ESTABLISHED),
                store.historyForUser("u1").stream().map(MappingEvent::type).toList());
    }

    @Test
    void aRefusedReplacementLeavesTheOldMappingActive() {
        store.establish(id("old"), "u1", ACTOR);
        store.establish(id("taken"), "u2", ACTOR);

        assertEquals(Reason.IDENTITY_MAPPED_TO_OTHER_USER, refused(() -> store.replace("u1", id("taken"), ACTOR)).getReason());

        assertEquals("u1", resolver.resolve(id("old")).userId());
        assertEquals("u2", resolver.resolve(id("taken")).userId());
    }

    @Test
    void aRevokedIdentityCanBeReassignedOnlyThroughAnAuditedReplacement() {
        store.establish(id("kc-1"), "u1", ACTOR);
        store.revoke(id("kc-1"), ACTOR);

        store.replace("u2", id("kc-1"), new MappingActor("admin:bob", "ticket 42"));

        assertEquals("u2", resolver.resolve(id("kc-1")).userId());
        List<MappingEvent> h = store.history(id("kc-1"));
        assertEquals(List.of(MappingEventType.ESTABLISHED, MappingEventType.REVOKED, MappingEventType.REASSIGNED),
                h.stream().map(MappingEvent::type).toList());
        assertEquals("u1", h.get(2).previousUserId());
        assertEquals("u2", h.get(2).userId());
        assertEquals("admin:bob", h.get(2).actor());
    }

    @Test
    void reactivatingForTheSameUserIsRecordedAsReactivation() {
        store.establish(id("kc-1"), "u1", ACTOR);
        store.revoke(id("kc-1"), ACTOR);

        store.replace("u1", id("kc-1"), ACTOR);

        assertEquals(MappingEventType.REACTIVATED, store.history(id("kc-1")).get(2).type());
        assertEquals(ResolutionStatus.RESOLVED, resolver.resolve(id("kc-1")).status());
    }

    @Test
    void theDatabaseRefusesSilentReassignmentAndAnyRewriteOfHistory() {
        store.establish(id("kc-1"), "u1", ACTOR);

        assertRejected("UPDATE identity.identity_mapping SET user_id = 'u2'");
        assertRejected("UPDATE identity.identity_mapping SET subject = 'other'");
        assertRejected("UPDATE identity.identity_mapping SET issuer = 'other'");
        assertRejected("DELETE FROM identity.identity_mapping");
        assertRejected("TRUNCATE identity.identity_mapping CASCADE");
        assertRejected("UPDATE identity.identity_mapping_event SET actor = 'forged'");
        assertRejected("DELETE FROM identity.identity_mapping_event");
        assertRejected("TRUNCATE identity.identity_mapping_event");
        assertRejected("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), 'i', 's', 'u3', 'REVOKED')");
        assertEquals("u1", store.find(id("kc-1")).orElseThrow().userId());
        assertEquals(1, store.history(id("kc-1")).size());
    }

    @Test
    void theDatabaseRequiresAnActorForEveryChange() {
        JdbcTemplate fresh = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));

        assertThrows(DataAccessException.class, () -> fresh.update(
                "INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), 'i', 's', 'u1', 'ACTIVE')"));

        assertEquals(0, rows());
    }

    @Test
    void theDatabaseEnforcesUniquenessEvenForDirectWrites() {
        asActor("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), 'i', 's', 'u1', 'ACTIVE')");

        assertRejected("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), 'i', 's', 'u2', 'ACTIVE')");
        assertRejected("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), 'i', 't', 'u1', 'ACTIVE')");
        assertRejected("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (gen_random_uuid(), ' ', 't', 'u3', 'ACTIVE')");
    }

    @Test
    void anActiveMappingToAUserThatNoLongerExistsIsAConflictNotATrustedResult() {
        store.establish(id("kc-1"), "u1", ACTOR);
        users.remove("u1");

        Resolution r = resolver.resolve(id("kc-1"));

        assertEquals(ResolutionStatus.CONFLICT, r.status());
        assertNull(r.userId());
        assertEquals("USER_MISSING", r.detail());
    }

    @Test
    void aRegistryFailureIsReportedAsUnavailableNotAsAnAnswer() {
        store.establish(id("kc-1"), "u1", ACTOR);
        DefaultIdentityResolver failing = new DefaultIdentityResolver(store, u -> {
            throw new IdentityOperationException(503, "registry down", null);
        });

        assertThrows(IdentityUnavailableException.class, () -> failing.resolve(id("kc-1")));
    }

    @Test
    void deletingTheUserRevokesItsMapping() {
        store.establish(id("kc-1"), "u1", ACTOR);
        MappingUserDeletionListener listener = new MappingUserDeletionListener(store, new UserExistence(null, null));

        listener.afterUserDeleted("u1");

        assertEquals(MappingStatus.REVOKED, store.find(id("kc-1")).orElseThrow().status());
        assertEquals("identity-module", store.history(id("kc-1")).get(1).actor());
    }

    @Test
    void changingEmailOrMobileDoesNotTouchTheMapping() throws Exception {
        try (StubRegistry registry = new StubRegistry()) {
            registry.add("u1", "{\"contactDetails\":{\"email\":\"a@example.org\",\"mobile\":\"9000000001\"},\"identityDetails\":{\"fullname\":\"A\"}}");
            RcUserClient client = new RcUserClient(registry.baseUrl(), "2023-08-01T00:00:00Z", 2000, 50);
            UserCache cache = new UserCache(client);
            cache.refreshCache();
            DefaultIdentityCapability capability = new DefaultIdentityCapability(client, cache, null, List.of(), () -> Set.of("status"));
            UserExistence existence = new UserExistence(client, cache);
            JdbcIdentityMappingStore real = new JdbcIdentityMappingStore(ds, existence);
            DefaultIdentityResolver real2 = new DefaultIdentityResolver(real, existence);
            IdentityMapping before = real.establish(id("kc-1"), "u1", ACTOR).mapping();

            capability.updateUser("u1", new org.sunbird.serve.identity.api.IdentityUser(null, null,
                    new org.sunbird.serve.identity.api.ContactDetails("new.address@example.org", "9111111111", null), Map.of()));

            assertEquals("new.address@example.org", registry.users.get("u1").path("contactDetails").path("email").asText());
            assertEquals("u1", real2.resolve(id("kc-1")).userId());
            IdentityMapping after = real.find(id("kc-1")).orElseThrow();
            assertEquals(before, after);
            assertEquals(1, real.history(id("kc-1")).size());
        }
    }

    // ---- helpers ----

    /** Runs SQL on one connection that has declared an actor, as a careless script would. */
    private void asActor(String sql) {
        jdbc.execute("SET identity.actor = 'script'; SET identity.reason = 'direct sql'; " + sql);
    }

    private void assertRejected(String sql) {
        assertThrows(DataAccessException.class, () -> asActor(sql), sql);
    }

    private Object outcomeOf(Callable<MappingChange> call) {
        try {
            return call.call().outcome();
        } catch (IdentityMappingException e) {
            return e.getReason();
        } catch (Exception e) {
            return e;
        }
    }

    private List<Object> runTogether(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<Object> t : tasks) {
            futures.add(pool.submit(() -> {
                start.await();
                return t.call();
            }));
        }
        start.countDown();
        List<Object> results = new ArrayList<>();
        for (Future<Object> f : futures) {
            results.add(f.get());
        }
        pool.shutdown();
        results.forEach(r -> assertFalse(r instanceof Exception, "unexpected failure: " + r));
        return results;
    }
}
