package com.sunbird.serve.volunteering;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.IdentityResolver;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;
import org.sunbird.serve.identity.api.Resolution;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** {@code GET /user/me} and the cutover of {@code GET /user/email}, through the full security filter chain. */
@SpringBootTest(properties = "identity.resolution.mode=MAPPING")
@ActiveProfiles("test")
class IdentityResolutionIntegrationTest {

    private static final String CTX = "/api/v1/serve-volunteering";
    private static final String ISS = "https://keycloak.example.test/realms/serve";

    @Autowired
    private WebApplicationContext context;

    @MockBean
    private JavaMailSender mail;

    @MockBean
    private IdentityCapability identity;

    @MockBean
    private IdentityResolver resolver;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void meResolvesTheCallerThroughTheMappingOnly() throws Exception {
        when(resolver.resolve(new ExternalIdentity(ISS, "kc-1"))).thenReturn(Resolution.resolved("u-1", UUID.randomUUID()));
        when(identity.findById("u-1")).thenReturn(Optional.of(new IdentityUser("u-1", new PersonDetails("Asha", null, null, null, null),
                new ContactDetails("asha@example.org", null, null), Map.of("status", "Active"))));

        mvc.perform(get(CTX + "/user/me").contextPath(CTX).with(jwt().jwt(j -> j.issuer(ISS).subject("kc-1").claim("email", "asha@example.org"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.osid").value("u-1"))
                .andExpect(jsonPath("$.status").value("Active"));

        verify(identity, never()).findByEmail(anyString());
    }

    @Test
    void meFailsSafelyForUnmappedAndRevokedIdentitiesAndRequiresAToken() throws Exception {
        when(resolver.resolve(new ExternalIdentity(ISS, "unmapped"))).thenReturn(Resolution.notMapped());
        when(resolver.resolve(new ExternalIdentity(ISS, "revoked"))).thenReturn(Resolution.revoked(UUID.randomUUID()));

        mvc.perform(get(CTX + "/user/me").contextPath(CTX).with(jwt().jwt(j -> j.issuer(ISS).subject("unmapped").claim("email", "x@example.org"))))
                .andExpect(status().isNotFound());
        mvc.perform(get(CTX + "/user/me").contextPath(CTX).with(jwt().jwt(j -> j.issuer(ISS).subject("revoked").claim("email", "y@example.org"))))
                .andExpect(status().isForbidden());
        mvc.perform(get(CTX + "/user/me").contextPath(CTX)).andExpect(status().isUnauthorized());
        verify(identity, never()).findByEmail(anyString());
    }

    @Test
    void emailLookupOfTheCallersOwnEmailGoesThroughTheMappingAndDoesNotFallBackToEmail() throws Exception {
        when(resolver.resolve(new ExternalIdentity(ISS, "unmapped"))).thenReturn(Resolution.notMapped());

        mvc.perform(get(CTX + "/user/email").contextPath(CTX).param("email", "x@example.org")
                        .with(jwt().jwt(j -> j.issuer(ISS).subject("unmapped").claim("email", "x@example.org"))))
                .andExpect(status().isNotFound());

        verify(identity, never()).findByEmail(anyString());
    }
}
