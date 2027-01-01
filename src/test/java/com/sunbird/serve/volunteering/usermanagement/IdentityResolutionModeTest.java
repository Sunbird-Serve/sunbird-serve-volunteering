package com.sunbird.serve.volunteering.usermanagement;

import com.sunbird.serve.volunteering.config.ServiceUnavailableException;
import com.sunbird.serve.volunteering.models.response.User;
import com.sunbird.serve.volunteering.usermanagement.identity.IdentityResolutionGate;
import com.sunbird.serve.volunteering.usermanagement.services.KeycloakAdminService;
import com.sunbird.serve.volunteering.usermanagement.services.RcService;
import com.sunbird.serve.volunteering.usermanagement.services.UserManagementService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.util.ReflectionTestUtils;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.IdentityResolver;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;
import org.sunbird.serve.identity.api.Resolution;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Runtime resolution before and after the controlled cutover. */
class IdentityResolutionModeTest {

    private static final String ISS = "https://keycloak.example.test/realms/serve";
    private static final String MY_EMAIL = "me@example.org";

    private IdentityCapability identity;
    private IdentityResolver resolver;
    private SimpleMeterRegistry meters;

    @BeforeEach
    void setUp() {
        identity = mock(IdentityCapability.class);
        resolver = mock(IdentityResolver.class);
        meters = new SimpleMeterRegistry();
        when(identity.findByEmail(anyString())).thenReturn(Optional.of(user("legacy-user", MY_EMAIL)));
        when(identity.findById("mapped-user")).thenReturn(Optional.of(user("mapped-user", MY_EMAIL)));
        signIn(MY_EMAIL);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private UserManagementService service(String mode) {
        UserManagementService service = new UserManagementService(mock(RcService.class), identity, mock(KeycloakAdminService.class));
        ReflectionTestUtils.setField(service, "resolutionGate", gate(mode, resolver));
        return service;
    }

    @SuppressWarnings("unchecked")
    private IdentityResolutionGate gate(String mode, IdentityResolver r) {
        ObjectProvider<IdentityResolver> resolvers = mock(ObjectProvider.class);
        when(resolvers.getIfAvailable()).thenReturn(r);
        when(resolvers.getObject()).thenReturn(r);
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> registry = mock(ObjectProvider.class);
        when(registry.getIfAvailable()).thenReturn(meters);
        return new IdentityResolutionGate(mode, resolvers, registry);
    }

    private void signIn(String email, String... roles) {
        Jwt.Builder jwt = Jwt.withTokenValue("t").header("alg", "none").issuer(ISS).subject("kc-1")
                .issuedAt(java.time.Instant.now()).expiresAt(java.time.Instant.now().plusSeconds(60));
        if (email != null) {
            jwt.claim("email", email);
        }
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build(),
                java.util.Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList()));
    }

    private static IdentityUser user(String id, String email) {
        return new IdentityUser(id, new PersonDetails("Someone", null, null, null, null), new ContactDetails(email, "9000000000", null), Map.of());
    }

    private double count(String outcome) {
        var c = meters.find("identity.resolution.shadow").tag("outcome", outcome).counter();
        return c == null ? 0 : c.count();
    }

    // ---- LEGACY (default) ----

    @Test
    void legacyModeKeepsEmailLookupAndNeverTouchesTheMappingStore() {
        ResponseEntity<User> r = service("LEGACY").getUserByEmail(MY_EMAIL, Map.of());

        assertEquals(HttpStatus.OK, r.getStatusCode());
        assertEquals("legacy-user", r.getBody().getOsid());
        verifyNoInteractions(resolver);
    }

    @Test
    void legacyModeHasNoCurrentUserEndpoint() {
        assertEquals(HttpStatus.NOT_FOUND, service("LEGACY").getCurrentUser(Map.of()).getStatusCode());
        verifyNoInteractions(resolver);
    }

    @Test
    void withoutAGateTheServiceBehavesAsBefore() {
        UserManagementService plain = new UserManagementService(mock(RcService.class), identity, mock(KeycloakAdminService.class));

        assertEquals("legacy-user", plain.getUserByEmail(MY_EMAIL, Map.of()).getBody().getOsid());
        assertEquals(HttpStatus.NOT_FOUND, plain.getCurrentUser(Map.of()).getStatusCode());
    }

    // ---- SHADOW ----

    @Test
    void shadowModeReturnsTheLegacyAnswerAndCountsTheComparison() {
        when(resolver.resolve(new ExternalIdentity(ISS, "kc-1"))).thenReturn(Resolution.resolved("legacy-user", UUID.randomUUID()));

        ResponseEntity<User> r = service("SHADOW").getUserByEmail(MY_EMAIL, Map.of());

        assertEquals("legacy-user", r.getBody().getOsid());
        assertEquals(1, count("match"));
    }

    @Test
    void shadowModeCountsMismatchUnmappedRevokedAndConflict() {
        UserManagementService s = service("SHADOW");
        when(resolver.resolve(any())).thenReturn(Resolution.resolved("another-user", UUID.randomUUID()));
        assertEquals("legacy-user", s.getUserByEmail(MY_EMAIL, Map.of()).getBody().getOsid());
        when(resolver.resolve(any())).thenReturn(Resolution.notMapped());
        s.getUserByEmail(MY_EMAIL, Map.of());
        when(resolver.resolve(any())).thenReturn(Resolution.revoked(UUID.randomUUID()));
        s.getUserByEmail(MY_EMAIL, Map.of());
        when(resolver.resolve(any())).thenReturn(Resolution.conflict(UUID.randomUUID(), "USER_MISSING"));
        s.getUserByEmail(MY_EMAIL, Map.of());

        assertEquals(1, count("mismatch"));
        assertEquals(1, count("not_mapped"));
        assertEquals(1, count("revoked"));
        assertEquals(1, count("conflict"));
    }

    @Test
    void shadowModeOnlyComparesLookupsOfTheCallersOwnEmailAndSurvivesResolverFailure() {
        UserManagementService s = service("SHADOW");

        s.getUserByEmail("someone.else@example.org", Map.of());
        verifyNoInteractions(resolver);

        when(resolver.resolve(any())).thenThrow(new IdentityUnavailableException("down"));
        assertEquals(HttpStatus.OK, s.getUserByEmail(MY_EMAIL, Map.of()).getStatusCode());
    }

    // ---- MAPPING (after cutover) ----

    @Test
    void afterCutoverTheCallerIsResolvedByIssuerAndSubjectNotByEmail() {
        when(resolver.resolve(new ExternalIdentity(ISS, "kc-1"))).thenReturn(Resolution.resolved("mapped-user", UUID.randomUUID()));

        ResponseEntity<User> viaEmail = service("MAPPING").getUserByEmail(MY_EMAIL, Map.of());
        ResponseEntity<User> viaMe = service("MAPPING").getCurrentUser(Map.of());

        assertEquals("mapped-user", viaEmail.getBody().getOsid());
        assertEquals("mapped-user", viaMe.getBody().getOsid());
        verify(identity, never()).findByEmail(anyString());
        verify(identity, never()).findByMobile(anyString());
    }

    @Test
    void afterCutoverMissingRevokedAndConflictingMappingsFailSafelyWithoutEmailFallback() {
        UserManagementService s = service("MAPPING");

        when(resolver.resolve(any())).thenReturn(Resolution.notMapped());
        assertEquals(HttpStatus.NOT_FOUND, s.getUserByEmail(MY_EMAIL, Map.of()).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, s.getCurrentUser(Map.of()).getStatusCode());
        when(resolver.resolve(any())).thenReturn(Resolution.revoked(UUID.randomUUID()));
        assertEquals(HttpStatus.FORBIDDEN, s.getUserByEmail(MY_EMAIL, Map.of()).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, s.getCurrentUser(Map.of()).getStatusCode());
        when(resolver.resolve(any())).thenReturn(Resolution.conflict(UUID.randomUUID(), "USER_MISSING"));
        assertEquals(HttpStatus.CONFLICT, s.getUserByEmail(MY_EMAIL, Map.of()).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, s.getCurrentUser(Map.of()).getStatusCode());

        verify(identity, never()).findByEmail(anyString());
    }

    @Test
    void afterCutoverAnUnavailableDirectoryIsReportedAs503NotAsAnAnswer() {
        when(resolver.resolve(any())).thenThrow(new IdentityUnavailableException("The user directory could not confirm the mapped user."));

        assertThrows(ServiceUnavailableException.class, () -> service("MAPPING").getCurrentUser(Map.of()));
        verify(identity, never()).findByEmail(anyString());
    }

    @Test
    void afterCutoverLookingUpOtherUsersByEmailOrMobileIsForStaffOnly() {
        UserManagementService s = service("MAPPING");

        assertEquals(HttpStatus.FORBIDDEN, s.getUserByEmail("someone.else@example.org", Map.of()).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, s.getUserByMobile("9000000001", Map.of()).getStatusCode());
        verify(identity, never()).findByEmail(anyString());
        verify(identity, never()).findByMobile(anyString());

        signIn(MY_EMAIL, "vCoordinator");
        assertEquals(HttpStatus.OK, s.getUserByEmail("someone.else@example.org", Map.of()).getStatusCode());
        verify(identity).findByEmail("someone.else@example.org");
    }

    @Test
    void aCallerWithoutAValidatedTokenIsNotResolved() {
        SecurityContextHolder.clearContext();

        assertEquals(HttpStatus.UNAUTHORIZED, service("MAPPING").getCurrentUser(Map.of()).getStatusCode());
        verifyNoInteractions(resolver);
    }

    @Test
    void aMappedUserThatDisappearedIsAConflictNotAnEmailLookup() {
        when(resolver.resolve(any())).thenReturn(Resolution.resolved("gone-user", UUID.randomUUID()));
        when(identity.findById("gone-user")).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, service("MAPPING").getCurrentUser(Map.of()).getStatusCode());
        verify(identity, never()).findByEmail(anyString());
    }

    // ---- configuration ----

    @Test
    void cutoverModesNeedTheMappingStoreAndTheModeMustBeValid() {
        IdentityResolutionGate noStore = gate("MAPPING", null);
        assertThrows(IllegalStateException.class, () -> ReflectionTestUtils.invokeMethod(noStore, "checkConfiguration"));
        assertThrows(IllegalStateException.class, () -> gate("SOMETIMES", resolver));
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(gate("LEGACY", null), "checkConfiguration"));
        assertEquals(List.of("LEGACY", "SHADOW", "MAPPING"),
                java.util.Arrays.stream(com.sunbird.serve.volunteering.usermanagement.identity.IdentityResolutionMode.values()).map(Enum::name).toList());
    }
}
