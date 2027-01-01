package com.sunbird.serve.volunteering;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sunbird.serve.volunteering.models.request.UserRequest;
import com.sunbird.serve.volunteering.models.request.ContactDetails;
import com.sunbird.serve.volunteering.models.request.IdentityDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.sunbird.serve.identity.api.CreatedUser;
import org.sunbird.serve.identity.api.IdentityCapability;

import java.util.Arrays;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full application context with the security filter chain. The registry and the mail server are never
 * contacted: the Identity capability and the mail sender are mocks.
 * The application is served under a context path, which MockMvc only applies when it is given explicitly.
 */
@SpringBootTest
@ActiveProfiles("test")
class VolunteeringApplicationIntegrationTest {

    private static final String CONTEXT_PATH = "/api/v1/serve-volunteering";

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private JavaMailSender javaMailSender;

    @MockBean
    private IdentityCapability identity;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
    }

    @Test
    void contextLoads() {
        // This test ensures the application context loads successfully
    }

    @Test
    void healthCheck_ShouldReturnOk() throws Exception {
        mockMvc.perform(get(CONTEXT_PATH + "/actuator/health").contextPath(CONTEXT_PATH)
                .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
    }

    @Test
    void createUser_WithoutAuthentication_ShouldBeRejected() throws Exception {
        mockMvc.perform(post(CONTEXT_PATH + "/user/").contextPath(CONTEXT_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createValidUserRequest())))
                .andExpect(status().isUnauthorized());
    }

    /**
     * The endpoint returns the status of the registry's answer, which is 200. It has never returned 201;
     * the 201 in the OpenAPI annotation and in the previous version of this test was wrong.
     */
    @Test
    void createUser_WithValidRequest_ShouldReturnRegistryStyleResponse() throws Exception {
        when(identity.createUser(any(), any())).thenReturn(new CreatedUser("new-user-id", null));

        mockMvc.perform(post(CONTEXT_PATH + "/user/").contextPath(CONTEXT_PATH)
                .with(jwt())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(createValidUserRequest())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.Users.osid").value("new-user-id"))
                .andExpect(jsonPath("$.params.status").value("SUCCESSFUL"));

        verifyNoInteractions(javaMailSender);
    }

    @Test
    void createUser_WithInvalidRequest_ShouldReturnBadRequest() throws Exception {
        UserRequest invalidRequest = createInvalidUserRequest();

        mockMvc.perform(post(CONTEXT_PATH + "/user/").contextPath(CONTEXT_PATH)
                .with(jwt())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(invalidRequest)))
                .andExpect(status().isBadRequest());
    }

    private UserRequest createValidUserRequest() {
        UserRequest request = new UserRequest();
        request.setRole(Arrays.asList("Volunteer"));
        request.setAgencyId("test-agency");
        request.setStatus("Active");

        ContactDetails contactDetails = new ContactDetails();
        contactDetails.setEmail("test@example.com");
        contactDetails.setMobile("1234567890");
        request.setContactDetails(contactDetails);

        IdentityDetails identityDetails = new IdentityDetails();
        identityDetails.setFullname("Test User");
        identityDetails.setGender("Male");
        request.setIdentityDetails(identityDetails);

        return request;
    }

    private UserRequest createInvalidUserRequest() {
        UserRequest request = new UserRequest();
        // Missing required fields
        return request;
    }
}
