package com.sunbird.serve.volunteering.usermanagement;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.sunbird.serve.volunteering.models.response.User;
import com.sunbird.serve.volunteering.usermanagement.identity.LegacyUserMapper;
import com.sunbird.serve.volunteering.usermanagement.services.KeycloakAdminService;
import com.sunbird.serve.volunteering.usermanagement.services.RcService;
import com.sunbird.serve.volunteering.usermanagement.services.UserManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.sunbird.serve.identity.config.IdentityAutoConfiguration;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * The legacy /user responses must equal what the previous implementation produced: the registry JSON read
 * straight into the legacy User class. The test runs the real Identity module against a stub registry.
 */
class LegacyUserApiCompatibilityTest {

    private static final String RC_USER = """
            {"osUpdatedAt":"2024-02-02T00:00:00.000Z","role":["Volunteer","nCoordinator"],"osCreatedAt":"2024-01-01T00:00:00.000Z",
             "osUpdatedBy":"anonymous","osCreatedBy":"anonymous","agencyId":"ag-1","osid":"1-abc",
             "contactDetails":{"osUpdatedAt":"u1","address":{"osUpdatedAt":"u2","osCreatedAt":"c2","osUpdatedBy":"b2","osCreatedBy":"d2",
                 "osid":"1-addr","state":"KA","city":"Bengaluru","country":"India"},
               "osCreatedAt":"c1","osUpdatedBy":"b1","mobile":"9876543210","osCreatedBy":"d1","osid":"1-contact","email":"a@b.org"},
             "osOwner":["owner-1"],
             "identityDetails":{"osUpdatedAt":"u3","gender":"Female","osCreatedAt":"c3","osUpdatedBy":"b3","dob":"1990-01-01",
                 "name":"Asha","osCreatedBy":"d3","osid":"1-ident","fullname":"Asha Rao","Nationality":"Indian"},
             "status":"Active","someFutureField":{"x":1}}
            """;

    private static final String RC_SPARSE_USER = """
            {"osid":"2-def","role":["Volunteer"],"status":"Inactive","osCreatedAt":"2024-01-01T00:00:00.000Z",
             "contactDetails":{"email":"c@d.org"},"identityDetails":{"fullname":"Sparse"}}
            """;

    private HttpServer registry;
    private final ObjectMapper legacyMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @BeforeEach
    void startRegistry() throws IOException {
        registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        registry.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String reply;
            int status = 200;
            if (path.equals("/Users/search")) {
                reply = body.contains("\"offset\":0") ? "[" + RC_USER + "," + RC_SPARSE_USER + "]" : "[]";
            } else if (path.equals("/Users/1-abc")) {
                reply = RC_USER;
            } else if (path.equals("/Users/2-def")) {
                reply = RC_SPARSE_USER;
            } else {
                status = 404;
                reply = "{}";
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        registry.start();
    }

    @AfterEach
    void stopRegistry() {
        registry.stop(0);
    }

    private void withService(java.util.function.Consumer<UserManagementService> test) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(IdentityAutoConfiguration.class))
                .withPropertyValues("rc.service.base-url=http://127.0.0.1:" + registry.getAddress().getPort() + "/",
                        "user.cache.refresh-interval-ms=3600000",
                        "keycloak.admin.url=http://127.0.0.1:1", "keycloak.admin.realm=r",
                        "keycloak.admin.client-id=c", "keycloak.admin.client-secret=s")
                .run(ctx -> {
                    assertNull(ctx.getStartupFailure());
                    UserManagementService service = new UserManagementService(mock(RcService.class),
                            ctx.getBean(org.sunbird.serve.identity.api.IdentityCapability.class), mock(KeycloakAdminService.class));
                    test.accept(service);
                });
    }

    @Test
    void getUserById_equalsTheRegistryJsonReadIntoTheLegacyClass() throws Exception {
        User expected = legacyMapper.readValue(RC_USER, User.class);

        withService(service -> {
            ResponseEntity<User> response = service.getUserById("1-abc", null);

            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals(expected, response.getBody());
            assertEquals(serialise(expected), serialise(response.getBody()));
        });
    }

    @Test
    void sparseUserKeepsAbsentFieldsNull() throws Exception {
        User expected = legacyMapper.readValue(RC_SPARSE_USER, User.class);

        withService(service -> assertEquals(expected, service.getUserById("2-def", null).getBody()));
    }

    @Test
    void unknownUserIs404() {
        withService(service -> assertEquals(HttpStatus.NOT_FOUND, service.getUserById("nope", null).getStatusCode()));
    }

    @Test
    void listStatusAndEmailLookupsMatchTheLegacyShape() throws Exception {
        User full = legacyMapper.readValue(RC_USER, User.class);
        User sparse = legacyMapper.readValue(RC_SPARSE_USER, User.class);

        withService(service -> {
            // the snapshot loads in the background; load it now
            service.getUsers(null);
            org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> !service.getUsers(null).getBody().isEmpty());

            List<User> all = service.getUsers(null).getBody();
            assertEquals(2, all.size());
            assertTrue(all.contains(full));
            assertTrue(all.contains(sparse));
            assertEquals(List.of(full), service.getAllUsers(null).getBody());
            assertEquals(List.of(sparse), service.getUserByStatus("inactive", null).getBody());
            assertEquals(List.of(full), service.getUserByAgencyId("AG-1", null).getBody());
            assertEquals(full, service.getUserByEmail("A@B.org", null).getBody());
            assertEquals(full, service.getUserByMobile("9876543210", null).getBody());
            assertEquals(HttpStatus.NOT_FOUND, service.getUserByEmail("none@x.org", null).getStatusCode());
        });
    }

    @Test
    void mapperRoundTripKeepsLegacyRequestFields() throws Exception {
        com.sunbird.serve.volunteering.models.request.UserRequest request = legacyMapper.readValue("""
                {"role":["Volunteer"],"agencyId":"ag-1","status":"Active",
                 "contactDetails":{"email":"a@b.org","mobile":"9876543210","address":{"state":"KA","city":"Bengaluru","country":"India"}},
                 "identityDetails":{"gender":"Female","dob":"1990-01-01","name":"Asha","fullname":"Asha Rao","Nationality":"Indian"}}
                """, com.sunbird.serve.volunteering.models.request.UserRequest.class);

        var identityUser = LegacyUserMapper.toIdentity(request);

        assertEquals(List.of("Volunteer"), identityUser.attributes().get("role"));
        assertEquals("Indian", identityUser.person().nationality());
        assertEquals("Bengaluru", identityUser.contact().address().city());
    }

    private String serialise(Object o) {
        try {
            return legacyMapper.writeValueAsString(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
