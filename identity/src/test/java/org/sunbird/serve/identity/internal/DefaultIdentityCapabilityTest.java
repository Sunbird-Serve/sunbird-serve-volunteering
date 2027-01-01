package org.sunbird.serve.identity.internal;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.sunbird.serve.identity.api.AccountProvisioner;
import org.sunbird.serve.identity.api.AccountSpec;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.CreatedUser;
import org.sunbird.serve.identity.api.IdentityAccountException;
import org.sunbird.serve.identity.api.IdentityConflictException;
import org.sunbird.serve.identity.api.IdentityDeletionRefusedException;
import org.sunbird.serve.identity.api.IdentityOperationException;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;
import org.sunbird.serve.identity.api.UserDeletionParticipant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class DefaultIdentityCapabilityTest {

    private StubRegistry registry;
    private RcUserClient client;
    private UserCache cache;
    private final List<String> events = new ArrayList<>();
    private boolean accountFails;

    private final AccountProvisioner accounts = new AccountProvisioner() {
        @Override
        public String createAccount(String email, AccountSpec spec) {
            if (accountFails) {
                throw new IdentityAccountException("keycloak down");
            }
            events.add("account-created:" + email + ":" + spec.initialPassword() + ":" + spec.temporaryPassword());
            return "kc-1";
        }

        @Override
        public void deleteAccount(String accountId) {
            events.add("account-deleted:" + accountId);
        }
    };

    @BeforeEach
    void setUp() throws Exception {
        registry = new StubRegistry();
        registry.add("u1", """
                {"role":["Volunteer"],"status":"Active","agencyId":"ag-1",
                 "contactDetails":{"email":"existing@example.org","mobile":"9000000001"},
                 "identityDetails":{"fullname":"Existing User"}}""");
        client = new RcUserClient(registry.baseUrl(), "2023-08-01T00:00:00Z", 2000, 50);
        cache = new UserCache(client);
    }

    @AfterEach
    void tearDown() {
        registry.close();
    }

    private DefaultIdentityCapability identity(UserDeletionParticipant... participants) {
        return new DefaultIdentityCapability(client, cache, accounts, List.of(participants),
                () -> java.util.Set.of("role", "status", "agencyId", "send"));
    }

    @Test
    void attributesOutsideTheHostPolicyAreRejectedOnCreateAndUpdate() {
        cache.refreshCache();
        DefaultIdentityCapability identity = identity();
        int before = registry.users.size();

        IdentityOperationException create = assertThrows(IdentityOperationException.class, () -> identity.createUser(
                new IdentityUser(null, null, new ContactDetails("p@example.org", null, null), Map.of("isAdmin", true)), null));
        IdentityOperationException registryManaged = assertThrows(IdentityOperationException.class, () ->
                identity.updateUser("u1", new IdentityUser(null, null, null, Map.of("osOwner", List.of("x")))));
        IdentityOperationException osid = assertThrows(IdentityOperationException.class, () ->
                identity.updateUser("u1", new IdentityUser(null, null, null, Map.of("osid", "other"))));

        assertEquals(400, create.getHttpStatus());
        assertEquals(400, registryManaged.getHttpStatus());
        assertEquals(400, osid.getHttpStatus());
        assertEquals(before, registry.users.size());
        assertTrue(registry.requests.stream().noneMatch(r -> r.startsWith("PUT")));
    }

    @Test
    void withoutAHostPolicyNoAttributeCanBeWritten() {
        cache.refreshCache();
        DefaultIdentityCapability identity = new DefaultIdentityCapability(client, cache, accounts, List.of(), null);

        assertThrows(IdentityOperationException.class,
                () -> identity.updateUser("u1", new IdentityUser(null, null, null, Map.of("status", "Inactive"))));
    }

    @Test
    void hostStepRunsAfterTheAccountAndBeforeTheUserIsCreated() {
        cache.refreshCache();
        AccountSpec spec = new AccountSpec("New", "User", "pw", true, id -> events.add("host-step:" + id + ":users=" + registry.users.size()));

        identity().createUser(newUser("order@example.org"), spec);

        assertEquals(List.of("account-created:order@example.org:pw:true", "host-step:kc-1:users=1"), events);
        assertEquals(2, registry.users.size());
    }

    @Test
    void failingHostStepRemovesTheAccountAndCreatesNoUser() {
        cache.refreshCache();
        AccountSpec spec = new AccountSpec("New", "User", "pw", true, id -> {
            throw new IllegalStateException("boom");
        });

        assertThrows(IllegalStateException.class, () -> identity().createUser(newUser("fail@example.org"), spec));

        assertEquals(List.of("account-created:fail@example.org:pw:true", "account-deleted:kc-1"), events);
        assertEquals(1, registry.users.size());
    }

    @Test
    void normalOperationsDoNotLogUserData() {
        ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            cache.refreshCache();
            DefaultIdentityCapability identity = identity();
            identity.createUser(newUser("secret.person@example.org"), new AccountSpec("Secret", "Person", "pw-secret-123", true));
            identity.updateUser("u1", newUserWith("other.secret@example.org"));
            identity.deleteUser("u1");
        } finally {
            root.detachAppender(appender);
        }

        String all = appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertFalse(all.isEmpty());
        for (String secret : List.of("secret.person", "other.secret", "pw-secret-123", "9000000002", "9000000001", "Secret")) {
            assertFalse(all.contains(secret), "log contains " + secret);
        }
    }

    private static IdentityUser newUser(String email) {
        return new IdentityUser(null, new PersonDetails("New User", null, null, null, null),
                new ContactDetails(email, "9000000002", null), Map.of("role", List.of("Volunteer"), "status", "Active"));
    }

    @Test
    void findByIdReadsTheRegistryAndReturnsEmptyFor404() {
        DefaultIdentityCapability identity = identity();

        assertEquals("Existing User", identity.findById("u1").orElseThrow().person().fullName());
        assertTrue(identity.findById("missing").isEmpty());
    }

    @Test
    void listAndLookupsComeFromTheSnapshotAfterRefresh() {
        DefaultIdentityCapability identity = identity();
        assertTrue(identity.listUsers().isEmpty());

        cache.refreshCache();

        assertEquals(1, identity.listUsers().size());
        assertEquals("u1", identity.findByEmail("EXISTING@example.org").orElseThrow().userId());
        assertEquals("u1", identity.findByMobile("9000000001").orElseThrow().userId());
        assertTrue(identity.findByMobile("nope").isEmpty());
    }

    @Test
    void createRefusesWhileTheSnapshotHasNeverLoaded() {
        registry.users.clear(); // an empty registry leaves the snapshot unloaded, as before

        assertThrows(IdentityUnavailableException.class, () -> identity().createUser(newUser("a@b.org"), null));
        assertTrue(registry.users.isEmpty());
    }

    @Test
    void createNormalisesEmailAndRejectsDuplicates() {
        cache.refreshCache();
        DefaultIdentityCapability identity = identity();

        CreatedUser created = identity.createUser(newUser("  New.User@Example.org "), null);

        assertNotNull(created.userId());
        assertNull(created.accountId());
        assertEquals("new.user@example.org", registry.users.get(created.userId()).path("contactDetails").path("email").asText());

        IdentityConflictException e = assertThrows(IdentityConflictException.class,
                () -> identity.createUser(newUser("NEW.user@example.org"), null));
        assertEquals("A user with email 'new.user@example.org' already exists", e.getMessage());
        assertThrows(IdentityConflictException.class, () -> identity.createUser(newUser("existing@example.org"), null));
    }

    @Test
    void createWithAccountCreatesAccountFirstAndReturnsItsId() {
        cache.refreshCache();

        CreatedUser created = identity().createUser(newUser("x@example.org"), new AccountSpec("New", "User", "pw", true));

        assertEquals("kc-1", created.accountId());
        assertEquals(List.of("account-created:x@example.org:pw:true"), events);
    }

    @Test
    void accountIsRemovedAgainWhenTheRegistryRefusesTheUser() {
        cache.refreshCache();
        registry.createStatus = 400;

        IdentityOperationException e = assertThrows(IdentityOperationException.class,
                () -> identity().createUser(newUser("x@example.org"), new AccountSpec("New", "User", "pw", true)));

        assertEquals(400, e.getHttpStatus());
        assertEquals(List.of("account-created:x@example.org:pw:true", "account-deleted:kc-1"), events);
    }

    @Test
    void noUserIsCreatedWhenTheAccountFails() {
        cache.refreshCache();
        accountFails = true;

        assertThrows(IdentityAccountException.class,
                () -> identity().createUser(newUser("x@example.org"), new AccountSpec("New", "User", "pw", true)));

        assertEquals(1, registry.users.size());
    }

    @Test
    void updateSendsOnlyThePatchAndChecksEmailAgainstOtherUsers() {
        cache.refreshCache();
        DefaultIdentityCapability identity = identity();

        identity.updateUser("u1", new IdentityUser(null, null, null, patchAttributes()));

        assertEquals("Inactive", registry.users.get("u1").path("status").asText());
        assertEquals("ag-1", registry.users.get("u1").path("agencyId").asText());
        String put = registry.requests.stream().filter(r -> r.startsWith("PUT")).findFirst().orElseThrow();
        assertEquals("PUT /Users/u1 {\"status\":\"Inactive\",\"send\":true}", put);

        // own email is not a conflict
        identity.updateUser("u1", newUserWith("existing@example.org"));
        // another user's email is
        assertThrows(IdentityConflictException.class, () -> identity.updateUser("u2", newUserWith("existing@example.org")));
    }

    private static Map<String, Object> patchAttributes() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("status", "Inactive");
        m.put("send", true);
        return m;
    }

    private static IdentityUser newUserWith(String email) {
        return new IdentityUser(null, null, new ContactDetails(email, null, null), Map.of());
    }

    @Test
    void updateOfMissingUserReportsTheRegistryStatus() {
        IdentityOperationException e = assertThrows(IdentityOperationException.class,
                () -> identity().updateUser("missing", new IdentityUser(null, null, null, Map.of("status", "x"))));

        assertEquals(404, e.getHttpStatus());
    }

    @Test
    void deleteRunsParticipantsInOrderThenDeletes() {
        cache.refreshCache();
        DefaultIdentityCapability identity = identity(id -> events.add("first:" + id), id -> events.add("second:" + id));

        assertTrue(identity.deleteUser("u1"));

        assertEquals(List.of("first:u1", "second:u1"), events);
        assertFalse(registry.users.containsKey("u1"));
        assertTrue(identity.findByEmail("existing@example.org").isEmpty());
    }

    @Test
    void deleteIsStoppedByARefusingParticipantAndLeavesTheUser() {
        DefaultIdentityCapability identity = identity(id -> {
            throw new IdentityDeletionRefusedException("has hours");
        });

        IdentityDeletionRefusedException e = assertThrows(IdentityDeletionRefusedException.class, () -> identity.deleteUser("u1"));

        assertEquals("has hours", e.getMessage());
        assertTrue(registry.users.containsKey("u1"));
    }

    @Test
    void deleteOfMissingUserReturnsFalseWithoutCallingParticipants() {
        assertFalse(identity(id -> events.add("called")).deleteUser("missing"));
        assertTrue(events.isEmpty());
    }

    @Test
    void findByIdOfMissingUserIsEmptyNotAnError() {
        Optional<IdentityUser> user = identity().findById("nope");
        assertTrue(user.isEmpty());
    }
}
