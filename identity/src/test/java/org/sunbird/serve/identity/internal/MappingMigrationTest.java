package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMappingAdmin;
import org.sunbird.serve.identity.api.IdentityMappingException;
import org.sunbird.serve.identity.api.MappingActor;
import org.sunbird.serve.identity.api.MappingChange;
import org.sunbird.serve.identity.config.IdentityFlywayAutoConfiguration;
import org.sunbird.serve.identity.internal.MappingMigration.Outcome;
import org.sunbird.serve.identity.internal.MigrationApprovals.Approval;
import org.sunbird.serve.identity.internal.MigrationReport.Classification;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** The migration utility against synthetic data: stub Keycloak, stub registry, real PostgreSQL. */
@Testcontainers(disabledWithoutDocker = true)
class MappingMigrationTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String ISS = "https://keycloak.example.test/realms/serve";

    private StubKeycloak keycloak;
    private StubRegistry registry;
    private DriverManagerDataSource ds;
    private JdbcTemplate jdbc;
    private RcRegistryUsers users;
    private JdbcIdentityMappingStore store;
    private KeycloakAccountReader reader;

    @BeforeEach
    void setUp() throws Exception {
        keycloak = new StubKeycloak();
        registry = new StubRegistry();
        ds = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP SCHEMA IF EXISTS identity CASCADE");
        Flyway.configure().dataSource(ds).schemas(IdentityFlywayAutoConfiguration.SCHEMA).defaultSchema(IdentityFlywayAutoConfiguration.SCHEMA)
                .table(IdentityFlywayAutoConfiguration.HISTORY_TABLE).locations(IdentityFlywayAutoConfiguration.LOCATION).load().migrate();
        RcUserClient rc = new RcUserClient(registry.baseUrl(), "2023-08-01T00:00:00Z", 2000, 200);
        users = new RcRegistryUsers(rc);
        store = new JdbcIdentityMappingStore(ds, id -> users.find(id).isPresent());
        reader = new KeycloakAccountReader(keycloak.baseUrl(), "r", "client", "secret");
    }

    @AfterEach
    void tearDown() {
        keycloak.close();
        registry.close();
    }

    private void pair(String kcId, String userId, String email, boolean verified, boolean enabled) throws Exception {
        keycloak.add(kcId, email, verified, enabled);
        registry.add(userId, "{\"role\":[\"Volunteer\"],\"status\":\"Active\",\"contactDetails\":{\"email\":\"" + email
                + "\",\"mobile\":\"9000000000\"},\"identityDetails\":{\"fullname\":\"Synthetic Person\"}}");
    }

    private MappingMigration migration(IdentityMappingAdmin admin) {
        return new MappingMigration(ISS, reader, users, store, admin);
    }

    private static Map<String, String> byKeycloakId(MigrationReport r) {
        return r.items().stream().filter(i -> i.keycloakId() != null)
                .collect(Collectors.toMap(MigrationReport.Item::keycloakId, MigrationReport.Item::classification, (a, b) -> a));
    }

    private static Map<String, String> byUserId(MigrationReport r) {
        return r.items().stream().filter(i -> i.keycloakId() == null && i.userId() != null)
                .collect(Collectors.toMap(MigrationReport.Item::userId, MigrationReport.Item::classification, (a, b) -> a));
    }

    private MigrationApprovals approve(MigrationReport dry, String... keycloakIds) {
        List<String> wanted = List.of(keycloakIds);
        List<Approval> list = dry.items().stream()
                .filter(i -> wanted.contains(i.keycloakId()))
                .map(i -> new Approval(i.keycloakId(), i.userId(), i.fingerprint(), true, false)).toList();
        return new MigrationApprovals(ISS, "alice", list);
    }

    private int mappings() {
        return jdbc.queryForObject("SELECT count(*) FROM identity.identity_mapping", Integer.class);
    }

    private int events() {
        return jdbc.queryForObject("SELECT count(*) FROM identity.identity_mapping_event", Integer.class);
    }

    private void seedVariety() throws Exception {
        pair("kc-verified", "rc-verified", "verified@example.org", true, true);
        pair("kc-unverified", "rc-unverified", "unverified@example.org", false, true);
        pair("kc-disabled", "rc-disabled", "disabled@example.org", true, false);
        keycloak.add("kc-orphan", "orphan@example.org", true, true);
        registry.add("rc-orphan", "{\"contactDetails\":{\"email\":\"norole@example.org\"}}");
        keycloak.add("kc-dup-a", "dup@example.org", true, true);
        keycloak.add("kc-dup-b", "DUP@example.org", true, true);
        registry.add("rc-dup", "{\"contactDetails\":{\"email\":\"dup@example.org\"}}");
        keycloak.add("kc-rcdup", "rcdup@example.org", true, true);
        registry.add("rc-rcdup-1", "{\"contactDetails\":{\"email\":\"rcdup@example.org\"}}");
        registry.add("rc-rcdup-2", "{\"contactDetails\":{\"email\":\"RCDUP@example.org\"}}");
        keycloak.add("kc-noemail", null, true, true);
        registry.add("rc-noemail", "{\"identityDetails\":{\"fullname\":\"No Email\"}}");
    }

    @Test
    void dryRunClassifiesEveryKindOfRecordAndWritesNothing() throws Exception {
        seedVariety();
        pair("kc-mapped", "rc-mapped", "mapped@example.org", true, true);
        pair("kc-other", "rc-other", "other@example.org", true, true);
        registry.add("rc-elsewhere", "{\"contactDetails\":{\"email\":\"elsewhere@example.org\"}}");
        pair("kc-userbusy", "rc-userbusy", "userbusy@example.org", true, true);
        pair("kc-revoked", "rc-revoked", "revoked@example.org", true, true);
        MappingActor setup = new MappingActor("setup", "test");
        store.establish(new ExternalIdentity(ISS, "kc-mapped"), "rc-mapped", setup);
        store.establish(new ExternalIdentity(ISS, "kc-other"), "rc-elsewhere", setup);          // email matches rc-other
        store.establish(new ExternalIdentity(ISS, "kc-somebody-else"), "rc-userbusy", setup);   // user has another identity
        store.establish(new ExternalIdentity(ISS, "kc-revoked"), "rc-revoked", setup);
        store.revoke(new ExternalIdentity(ISS, "kc-revoked"), setup);
        int mappingsBefore = mappings();
        int eventsBefore = events();
        registry.requests.clear();
        keycloak.requests.clear();
        Map<String, ObjectNode> registryBefore = Map.copyOf(registry.users.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().deepCopy())));

        MigrationReport report = migration(null).dryRun();

        Map<String, String> kc = byKeycloakId(report);
        assertEquals("CANDIDATE_VERIFIED_EMAIL", kc.get("kc-verified"));
        assertEquals("CANDIDATE_UNVERIFIED_EMAIL", kc.get("kc-unverified"));
        assertEquals("CANDIDATE_DISABLED_ACCOUNT", kc.get("kc-disabled"));
        assertEquals("KEYCLOAK_WITHOUT_USER", kc.get("kc-orphan"));
        assertEquals("DUPLICATE_EMAIL_KEYCLOAK", kc.get("kc-dup-a"));
        assertEquals("DUPLICATE_EMAIL_KEYCLOAK", kc.get("kc-dup-b"));
        assertEquals("DUPLICATE_EMAIL_REGISTRY", kc.get("kc-rcdup"));
        assertEquals("INVALID_RECORD", kc.get("kc-noemail"));
        assertEquals("ALREADY_MAPPED", kc.get("kc-mapped"));
        assertEquals("CONFLICT_IDENTITY_MAPPED_TO_OTHER_USER", kc.get("kc-other"));
        assertEquals("CONFLICT_USER_HAS_OTHER_IDENTITY", kc.get("kc-userbusy"));
        assertEquals("CONFLICT_REVOKED_MAPPING", kc.get("kc-revoked"));
        Map<String, String> rc = byUserId(report);
        assertEquals("USER_WITHOUT_KEYCLOAK", rc.get("rc-orphan"));
        assertEquals("INVALID_RECORD", rc.get("rc-noemail"));

        // nothing was written anywhere
        assertEquals(mappingsBefore, mappings());
        assertEquals(eventsBefore, events());
        assertEquals(List.of(), keycloak.writes());
        assertTrue(registry.requests.stream().allMatch(r -> r.startsWith("GET ") || r.startsWith("POST /Users/search")), registry.requests.toString());
        assertEquals(registryBefore, Map.copyOf(registry.users));
    }

    @Test
    void candidatesCarryHonestEvidenceAndAlwaysNeedApproval() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);

        MigrationReport report = migration(null).dryRun();

        MigrationReport.Item item = report.items().stream().filter(i -> "kc-1".equals(i.keycloakId())).findFirst().orElseThrow();
        assertTrue(Classification.valueOf(item.classification()).isCandidate());
        assertNotNull(item.fingerprint());
        assertTrue(item.evidence().contains("keycloak-email-verified=true"));
        assertTrue(item.evidence().stream().anyMatch(e -> e.startsWith("no-stored-link")));
        assertTrue(item.note().contains("explicit approval"));
        MigrationApprovals template = MappingMigration.template(report);
        assertEquals(1, template.approvals().size());
        assertFalse(template.approvals().get(0).approved(), "the template approves nothing");
    }

    @Test
    void dryRunOnAReadOnlyDatabaseSessionSucceedsAndACanaryWriteFails() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        DriverManagerDataSource readOnly = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Properties p = new Properties();
        p.setProperty("options", "-c default_transaction_read_only=on");
        readOnly.setConnectionProperties(p);
        JdbcIdentityMappingStore readOnlyStore = new JdbcIdentityMappingStore(readOnly, id -> true);

        MigrationReport report = new MappingMigration(ISS, reader, users, readOnlyStore, null).dryRun();

        assertEquals("CANDIDATE_VERIFIED_EMAIL", byKeycloakId(report).get("kc-1"));
        assertThrows(DataAccessException.class, () -> new JdbcTemplate(readOnly).execute("CREATE TABLE identity.canary (x int)"));
        assertThrows(RuntimeException.class, () -> readOnlyStore.establish(new ExternalIdentity(ISS, "kc-1"), "rc-1", new MappingActor("a", "b")));
        assertEquals(0, mappings());
    }

    @Test
    void applyCreatesOnlyApprovedMappingsAndPreservesEveryUserId() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        pair("kc-2", "rc-2", "two@example.org", false, true);
        pair("kc-3", "rc-3", "three@example.org", true, true);       // not approved
        pair("kc-4", "rc-4", "four@example.org", true, false);       // disabled, approved without allowance
        MigrationReport dry = migration(null).dryRun();
        Map<String, ObjectNode> registryBefore = snapshotRegistry();
        registry.requests.clear();
        keycloak.requests.clear();

        MigrationReport result = migration(store).apply(approve(dry, "kc-1", "kc-2", "kc-4"));

        Map<String, String> outcomes = byKeycloakId(result);
        assertEquals("APPLIED", outcomes.get("kc-1"));
        assertEquals("APPLIED", outcomes.get("kc-2"));
        assertEquals("REJECTED_DISABLED", outcomes.get("kc-4"));
        assertFalse(outcomes.containsKey("kc-3"));
        assertEquals(2, mappings());
        assertEquals("rc-1", store.find(new ExternalIdentity(ISS, "kc-1")).orElseThrow().userId());
        assertEquals("migration:alice", store.history(new ExternalIdentity(ISS, "kc-1")).get(0).actor());
        // no account or User was touched, and every canonical User ID is the same
        assertEquals(List.of(), keycloak.writes());
        assertTrue(registry.requests.stream().allMatch(r -> r.startsWith("GET ") || r.startsWith("POST /Users/search")), registry.requests.toString());
        assertEquals(registryBefore, snapshotRegistry());
        assertEquals(result.summary().get("APPLIED"), 2L);
    }

    @Test
    void approvedDisabledAccountIsAppliedOnlyWithAnExplicitAllowance() throws Exception {
        pair("kc-4", "rc-4", "four@example.org", true, false);
        MigrationReport dry = migration(null).dryRun();
        Item4 i = new Item4(dry);

        MigrationReport result = migration(store).apply(new MigrationApprovals(ISS, "alice",
                List.of(new Approval("kc-4", "rc-4", i.fingerprint, true, true))));

        assertEquals("APPLIED", byKeycloakId(result).get("kc-4"));
    }

    @Test
    void runningApplyAgainChangesNothing() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        MigrationApprovals approvals = approve(migration(null).dryRun(), "kc-1");
        migration(store).apply(approvals);
        int eventsAfterFirst = events();

        MigrationReport second = migration(store).apply(approvals);

        assertEquals("ALREADY_APPLIED", byKeycloakId(second).get("kc-1"));
        assertEquals(1, mappings());
        assertEquals(eventsAfterFirst, events());
    }

    @Test
    void anInterruptedRunLeavesCompleteMappingsAndRestartsSafely() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        pair("kc-2", "rc-2", "two@example.org", true, true);
        pair("kc-3", "rc-3", "three@example.org", true, true);
        MigrationApprovals approvals = approve(migration(null).dryRun(), "kc-1", "kc-2", "kc-3");
        AtomicInteger calls = new AtomicInteger();
        IdentityMappingAdmin crashing = new DelegatingAdmin(store) {
            @Override
            public MappingChange establish(ExternalIdentity identity, String userId, MappingActor actor) {
                if (calls.incrementAndGet() == 2) {
                    throw new IllegalStateException("simulated crash");
                }
                return super.establish(identity, userId, actor);
            }
        };

        MigrationReport interrupted = migration(crashing).apply(approvals);

        assertEquals(1L, interrupted.summary().get("FAILED"));
        assertEquals(2L, interrupted.summary().get("APPLIED"));
        assertEquals(2, mappings());

        MigrationReport restarted = migration(store).apply(approvals);

        assertEquals(2L, restarted.summary().get("ALREADY_APPLIED"));
        assertEquals(1L, restarted.summary().get("APPLIED"));
        assertEquals(3, mappings());
        assertEquals(3, events());
    }

    @Test
    void approvalsAreRejectedWhenTheSourceRecordsChangedAfterReview() throws Exception {
        pair("kc-email", "rc-email", "a@example.org", true, true);
        pair("kc-verify", "rc-verify", "b@example.org", true, true);
        pair("kc-user", "rc-user", "c@example.org", true, true);
        pair("kc-gone", "rc-gone", "d@example.org", true, true);
        pair("kc-dup", "rc-dup", "e@example.org", true, true);
        pair("kc-swap", "rc-swap", "f@example.org", true, true);
        MigrationApprovals approvals = approve(migration(null).dryRun(), "kc-email", "kc-verify", "kc-user", "kc-gone", "kc-dup", "kc-swap");

        keycloak.accounts.get("kc-email").put("email", "changed@example.org");
        keycloak.accounts.get("kc-verify").put("emailVerified", false);
        ((ObjectNode) registry.users.get("rc-user").get("contactDetails")).put("email", "moved@example.org");
        keycloak.accounts.remove("kc-gone");
        keycloak.add("kc-dup-2", "e@example.org", true, true);                       // now ambiguous
        registry.users.remove("rc-swap");                                            // the User behind the approval is gone
        registry.add("rc-swap-2", "{\"contactDetails\":{\"email\":\"f@example.org\"}}");

        MigrationReport result = migration(store).apply(approvals);

        Map<String, String> o = byKeycloakId(result);
        assertEquals("REJECTED_NOT_A_CANDIDATE", o.get("kc-email"));
        assertEquals("REJECTED_CHANGED", o.get("kc-verify"));
        assertEquals("REJECTED_NOT_A_CANDIDATE", o.get("kc-user"));
        assertEquals("REJECTED_CHANGED", o.get("kc-gone"));
        assertEquals("REJECTED_NOT_A_CANDIDATE", o.get("kc-dup"));
        assertEquals("REJECTED_CHANGED", o.get("kc-swap"));
        assertEquals(0, mappings());
    }

    @Test
    void aConflictThatAppearsBeforeTheWriteIsRejectedNotOverwritten() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        MigrationApprovals approvals = approve(migration(null).dryRun(), "kc-1");
        IdentityMappingAdmin racing = new DelegatingAdmin(store) {
            @Override
            public MappingChange establish(ExternalIdentity identity, String userId, MappingActor actor) {
                // another workflow maps the same User to a different identity first
                super.establish(new ExternalIdentity(ISS, "someone-else"), userId, new MappingActor("other-workflow", "race"));
                return super.establish(identity, userId, actor);
            }
        };

        MigrationReport result = migration(racing).apply(approvals);

        assertEquals("REJECTED_CONFLICT", byKeycloakId(result).get("kc-1"));
        assertEquals("someone-else", store.findActiveForUser("rc-1").orElseThrow().identity().subject());
        assertEquals(1, mappings());
    }

    @Test
    void approvalsForAnotherIssuerOrWithoutAnApproverAreRefused() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        MigrationApprovals ok = approve(migration(null).dryRun(), "kc-1");

        assertThrows(IllegalArgumentException.class, () -> migration(store).apply(new MigrationApprovals("https://other", "alice", ok.approvals())));
        assertThrows(IllegalArgumentException.class, () -> migration(store).apply(new MigrationApprovals(ISS, " ", ok.approvals())));
        assertThrows(IllegalStateException.class, () -> migration(null).apply(ok));
        assertEquals(0, mappings());
    }

    @Test
    void anApprovalIsNotNeededToBeRejectedWhenItIsNotApproved() throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        MigrationApprovals template = MappingMigration.template(migration(null).dryRun());

        MigrationReport result = migration(store).apply(new MigrationApprovals(ISS, "alice", template.approvals()));

        assertEquals(0, result.items().size());
        assertEquals(0, mappings());
    }

    @Test
    void readsKeycloakInPagesAndReportsDoNotContainFullEmailsOrTheGitTree(@TempDir Path tmp) throws Exception {
        for (int i = 0; i < 450; i++) {
            keycloak.add("kc-" + i, "user" + i + "@example.org", true, true);
        }
        assertEquals(450, reader.listAll().size());
        assertTrue(keycloak.requests.stream().filter(r -> r.endsWith("/users")).count() >= 3);

        pair("kc-x", "rc-x", "secret.person@example.org", true, true);
        MigrationReport report = migration(null).dryRun();
        MigrationReportWriter writer = new MigrationReportWriter();
        Path json = writer.writeReport(tmp.resolve("out"), report);
        Path template = writer.writeApprovalTemplate(tmp.resolve("out"), report.runId(), MappingMigration.template(report));
        String all = Files.readString(json) + Files.readString(template) + Files.readString(Path.of(json.toString().replace(".json", ".csv")));
        assertFalse(all.contains("secret.person@example.org"));
        assertTrue(all.contains("s***@example.org"));
        assertFalse(all.contains("Synthetic Person"));
        assertFalse(all.contains("9000000000"));

        Path repo = Files.createDirectories(tmp.resolve("work"));
        Files.createDirectories(repo.resolve(".git"));
        assertThrows(IllegalArgumentException.class, () -> writer.writeReport(repo.resolve("reports"), report));
    }

    @Test
    void theCommandLineToolRunsDryRunThenApprovedApplyEndToEnd(@TempDir Path tmp) throws Exception {
        pair("kc-1", "rc-1", "one@example.org", true, true);
        pair("kc-2", "rc-2", "two@example.org", true, true);
        Map<String, String> env = Map.of("DB_URL", POSTGRES.getJdbcUrl(), "DB_USERNAME", POSTGRES.getUsername(),
                "DB_PASSWORD", POSTGRES.getPassword(), "RC_SERVICE_URL", registry.baseUrl(), "KEYCLOAK_URL", keycloak.baseUrl(),
                "KEYCLOAK_REALM", "r", "KEYCLOAK_ADMIN_CLIENT_ID", "client", "KEYCLOAK_ADMIN_CLIENT_SECRET", "secret");
        Path out = tmp.resolve("reports");

        int dry = org.sunbird.serve.identity.tool.MappingMigrationTool.run(
                new String[]{"--mode", "dry-run", "--issuer", ISS, "--out", out.toString()}, env::get);

        assertEquals(0, dry);
        assertEquals(0, mappings());
        Path template;
        try (var files = Files.list(out)) {
            template = files.filter(p -> p.getFileName().toString().startsWith("approvals-template-")).findFirst().orElseThrow();
        }
        String approved = Files.readString(template).replace("\"approvedBy\" : \"\"", "\"approvedBy\" : \"carol\"")
                .replaceFirst("\"approved\" : false", "\"approved\" : true");
        Path approvals = tmp.resolve("approvals.json");
        Files.writeString(approvals, approved);

        int apply = org.sunbird.serve.identity.tool.MappingMigrationTool.run(
                new String[]{"--mode", "apply", "--issuer", ISS, "--out", out.toString(), "--approvals", approvals.toString()}, env::get);

        assertEquals(0, apply);
        assertEquals(1, mappings(), "only the one approved pair is applied");
        assertEquals(2, org.sunbird.serve.identity.tool.MappingMigrationTool.run(new String[]{"--mode", "apply"}, env::get));
        assertThrows(IllegalStateException.class, () -> org.sunbird.serve.identity.tool.MappingMigrationTool.run(
                new String[]{"--mode", "dry-run", "--issuer", ISS, "--out", out.toString()}, k -> null));
    }
    // ---- helpers ----

    private Map<String, ObjectNode> snapshotRegistry() {
        return registry.users.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().deepCopy()));
    }

    private static final class Item4 {
        final String fingerprint;

        Item4(MigrationReport dry) {
            this.fingerprint = dry.items().stream().filter(i -> "kc-4".equals(i.keycloakId())).findFirst().orElseThrow().fingerprint();
        }
    }

    /** Lets a test replace single operations of the real store. */
    private static class DelegatingAdmin implements IdentityMappingAdmin {
        private final IdentityMappingAdmin d;

        DelegatingAdmin(IdentityMappingAdmin d) {
            this.d = d;
        }

        public MappingChange establish(ExternalIdentity i, String u, MappingActor a) { return d.establish(i, u, a); }
        public MappingChange revoke(ExternalIdentity i, MappingActor a) { return d.revoke(i, a); }
        public MappingChange replace(String u, ExternalIdentity i, MappingActor a) { return d.replace(u, i, a); }
        public java.util.Optional<org.sunbird.serve.identity.api.IdentityMapping> find(ExternalIdentity i) { return d.find(i); }
        public java.util.Optional<org.sunbird.serve.identity.api.IdentityMapping> findActiveForUser(String u) { return d.findActiveForUser(u); }
        public List<org.sunbird.serve.identity.api.MappingEvent> history(ExternalIdentity i) { return d.history(i); }
        public List<org.sunbird.serve.identity.api.MappingEvent> historyForUser(String u) { return d.historyForUser(u); }
    }
}
