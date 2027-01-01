package com.sunbird.serve.volunteering.usermanagement.services;

import com.sunbird.serve.volunteering.config.ConflictException;
import com.sunbird.serve.volunteering.config.ServiceUnavailableException;
import com.sunbird.serve.volunteering.models.request.AgencyUpdateRequest;
import com.sunbird.serve.volunteering.models.request.UserRequest;
import com.sunbird.serve.volunteering.models.request.ContactDetails;
import com.sunbird.serve.volunteering.models.request.IdentityDetails;
import com.sunbird.serve.volunteering.models.request.UserStatusRequest;
import com.sunbird.serve.volunteering.models.response.User;
import com.sunbird.serve.volunteering.models.response.RcUserResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mail.javamail.JavaMailSender;
import org.sunbird.serve.identity.api.AccountSpec;
import org.sunbird.serve.identity.api.Address;
import org.sunbird.serve.identity.api.CreatedUser;
import org.sunbird.serve.identity.api.IdentityAccountException;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.IdentityConflictException;
import org.sunbird.serve.identity.api.IdentityDeletionRefusedException;
import org.sunbird.serve.identity.api.IdentityOperationException;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserManagementServiceTest {

    @Mock
    private RcService rcService;

    @Mock
    private IdentityCapability identity;

    @Mock
    private KeycloakAdminService keycloakAdminService;

    @Mock
    private JavaMailSender javaMailSender;

    @InjectMocks
    private UserManagementService userManagementService;

    private Map<String, String> headers;

    @BeforeEach
    void setUp() {
        headers = new HashMap<>();
        headers.put("Authorization", "Bearer test-token");
    }

    @Test
    void getUserById_ShouldReturnUser() {
        when(identity.findById("test-user-id")).thenReturn(Optional.of(identityUser("Active")));

        ResponseEntity<User> response = userManagementService.getUserById("test-user-id", headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("test-osid", response.getBody().getOsid());
        assertEquals("Active", response.getBody().getStatus());
        assertEquals(List.of("Volunteer"), response.getBody().getRole());
        assertEquals("test-agency", response.getBody().getAgencyId());
    }

    @Test
    void getUserById_MissingUser_Returns404() {
        when(identity.findById("x")).thenReturn(Optional.empty());

        assertEquals(HttpStatus.NOT_FOUND, userManagementService.getUserById("x", headers).getStatusCode());
    }

    @Test
    void getUserById_RegistryFailure_KeepsRegistryStatus() {
        when(identity.findById("x")).thenThrow(new IdentityOperationException(503, "down", null));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, userManagementService.getUserById("x", headers).getStatusCode());
    }

    @Test
    void getUserByEmail_ShouldReturnUser() {
        String email = "test@example.com";
        when(identity.findByEmail(email)).thenReturn(Optional.of(identityUser("Active")));

        ResponseEntity<User> response = userManagementService.getUserByEmail(email, headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(email, response.getBody().getContactDetails().getEmail());
    }

    @Test
    void getUserByStatus_ShouldReturnFilteredUsers() {
        when(identity.listUsers()).thenReturn(List.of(identityUser("Active"), identityUser("Inactive")));

        ResponseEntity<List<User>> response = userManagementService.getUserByStatus("active", headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().size());
        assertEquals("Active", response.getBody().get(0).getStatus());
    }

    @Test
    void getUserByAgencyId_ShouldFilterOnAgency() {
        when(identity.listUsers()).thenReturn(List.of(identityUser("Active"), identityUser("Inactive")));

        assertEquals(2, userManagementService.getUserByAgencyId("TEST-AGENCY", headers).getBody().size());
        assertEquals(0, userManagementService.getUserByAgencyId("other", headers).getBody().size());
    }

    @Test
    void getAllUsers_ReturnsOnlyActiveUsers() {
        when(identity.listUsers()).thenReturn(List.of(identityUser("Active"), identityUser("Inactive"), identityUser("Active")));

        ResponseEntity<List<User>> response = userManagementService.getAllUsers(headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(2, response.getBody().size());
    }

    @Test
    void createUser_ShouldReturnRegistryStyleResponse() {
        when(identity.createUser(any(), isNull())).thenReturn(new CreatedUser("new-id", null));

        ResponseEntity<RcUserResponse> response = userManagementService.createUser(createValidUserRequest(), headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("new-id", response.getBody().getResult().getUsers().getOsid());
        assertEquals("SUCCESSFUL", response.getBody().getParams().getStatus());
        assertEquals("OK", response.getBody().getResponseCode());

        // legacy fields travel as opaque attributes, common fields as typed details
        ArgumentCaptor<IdentityUser> sent = ArgumentCaptor.forClass(IdentityUser.class);
        verify(identity).createUser(sent.capture(), isNull());
        assertEquals(List.of("Volunteer"), sent.getValue().attributes().get("role"));
        assertEquals("test-agency", sent.getValue().attributes().get("agencyId"));
        assertEquals("Active", sent.getValue().attributes().get("status"));
        assertEquals("test@example.com", sent.getValue().contact().email());
        assertEquals("Test User", sent.getValue().person().fullName());
    }

    @Test
    void createUser_DoesNotSendWelcomeEmail() {
        when(identity.createUser(any(), isNull())).thenReturn(new CreatedUser("new-id", null));

        userManagementService.createUser(createValidUserRequest(), headers);

        verifyNoInteractions(javaMailSender);
    }

    @Test
    void createUser_DuplicateEmail_KeepsConflictMessage() {
        when(identity.createUser(any(), any()))
                .thenThrow(new IdentityConflictException("A user with email 'test@example.com' already exists"));

        ConflictException e = assertThrows(ConflictException.class,
                () -> userManagementService.createUser(createValidUserRequest(), headers));

        assertEquals("A user with email 'test@example.com' already exists", e.getMessage());
    }

    @Test
    void createUser_DirectoryNotReady_KeepsUnavailableMessage() {
        when(identity.createUser(any(), any()))
                .thenThrow(new IdentityUnavailableException("The user directory is not ready yet. Please retry in a few seconds."));

        ServiceUnavailableException e = assertThrows(ServiceUnavailableException.class,
                () -> userManagementService.createUser(createValidUserRequest(), headers));

        assertEquals("The user directory is not ready yet. Please retry in a few seconds.", e.getMessage());
    }

    @Test
    void createUser_RegistryRefusal_KeepsRegistryStatus() {
        when(identity.createUser(any(), any())).thenThrow(new IdentityOperationException(400, "bad", null));

        assertEquals(HttpStatus.BAD_REQUEST,
                userManagementService.createUser(createValidUserRequest(), headers).getStatusCode());
    }

    @Test
    void onboardUser_CreatesAccountWithMobileAsTemporaryPasswordAndAssignsRoles() {
        // the Identity module runs the host step once the account exists, before the registry User is created
        when(identity.createUser(any(), any())).thenAnswer(inv -> {
            AccountSpec spec = inv.getArgument(1);
            spec.afterAccountCreated().accept("kc-1");
            return new CreatedUser("new-id", "kc-1");
        });
        UserRequest request = createValidUserRequest();

        ResponseEntity<RcUserResponse> response = userManagementService.onboardUser(request, headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        ArgumentCaptor<AccountSpec> spec = ArgumentCaptor.forClass(AccountSpec.class);
        verify(identity).createUser(any(), spec.capture());
        assertEquals("1234567890", spec.getValue().initialPassword());
        assertTrue(spec.getValue().temporaryPassword());
        assertEquals("Test", spec.getValue().firstName());
        assertEquals("User", spec.getValue().lastName());
        verify(keycloakAdminService).assignRealmRole("kc-1", "Volunteer");
        verify(keycloakAdminService).setUserAttributes(eq("kc-1"), eq("test-agency"), any());
    }

    @Test
    void onboardUser_RegistryFailure_ReportsRegistryStatus() {
        when(identity.createUser(any(), any())).thenThrow(new IdentityOperationException(500, "rc down", null));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
                userManagementService.onboardUser(createValidUserRequest(), headers).getStatusCode());
    }

    @Test
    void onboardUser_AccountFailure_Returns500WithoutRoleAssignment() {
        when(identity.createUser(any(), any())).thenThrow(new IdentityAccountException("no token"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR,
                userManagementService.onboardUser(createValidUserRequest(), headers).getStatusCode());
        verifyNoInteractions(keycloakAdminService);
    }

    @Test
    void updateUser_ShouldReturnSuccessResponse() {
        ResponseEntity<RcUserResponse> response = userManagementService.updateUser("test-user-id", createValidUserRequest(), headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNull(response.getBody().getResult());
        verify(identity).updateUser(eq("test-user-id"), any());
    }

    @Test
    void updateUserStatus_SendsOnlyStatusAndSend() {
        ResponseEntity<User> response = userManagementService.updateUserStatus("u1",
                UserStatusRequest.builder().status("Recommended").send(true).build(), headers);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        ArgumentCaptor<IdentityUser> patch = ArgumentCaptor.forClass(IdentityUser.class);
        verify(identity).updateUser(eq("u1"), patch.capture());
        assertEquals(Map.of("status", "Recommended", "send", true), patch.getValue().attributes());
        assertNull(patch.getValue().contact());
        assertNull(patch.getValue().person());
    }

    @Test
    void updateUserAgency_SendsOnlyAgencyAndSend() {
        userManagementService.updateUserAgency("u1", AgencyUpdateRequest.builder().agencyId("a1").build(), headers);

        ArgumentCaptor<IdentityUser> patch = ArgumentCaptor.forClass(IdentityUser.class);
        verify(identity).updateUser(eq("u1"), patch.capture());
        assertEquals(Map.of("agencyId", "a1"), patch.getValue().attributes());
    }

    @Test
    void deleteUser_Success_Returns204() {
        when(identity.deleteUser("u1")).thenReturn(true);

        assertEquals(HttpStatus.NO_CONTENT, userManagementService.deleteUser("u1", headers).getStatusCode());
    }

    @Test
    void deleteUser_Missing_Returns404() {
        when(identity.deleteUser("u1")).thenReturn(false);

        assertEquals(HttpStatus.NOT_FOUND, userManagementService.deleteUser("u1", headers).getStatusCode());
    }

    @Test
    void deleteUser_WithVolunteeringHours_KeepsConflictMessage() {
        String message = "User 'u1' has volunteering hours and cannot be deleted. Set the user to Inactive instead.";
        when(identity.deleteUser("u1")).thenThrow(new IdentityDeletionRefusedException(message));

        ConflictException e = assertThrows(ConflictException.class, () -> userManagementService.deleteUser("u1", headers));

        assertEquals(message, e.getMessage());
    }

    @Test
    void normalOperationsDoNotLogEmailOrMobile() {
        ch.qos.logback.classic.Logger root = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        root.addAppender(appender);
        try {
            when(identity.findByEmail(anyString())).thenReturn(Optional.empty());
            when(identity.findByMobile(anyString())).thenReturn(Optional.empty());
            when(identity.createUser(any(), any())).thenReturn(new CreatedUser("new-id", "kc-1"));
            userManagementService.getUserByEmail("test@example.com", headers);
            userManagementService.getUserByMobile("1234567890", headers);
            userManagementService.createUser(createValidUserRequest(), headers);
            userManagementService.onboardUser(createValidUserRequest(), headers);
        } finally {
            root.detachAppender(appender);
        }

        String all = appender.list.stream().map(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .collect(Collectors.joining("\n"));
        assertFalse(all.isEmpty());
        assertFalse(all.contains("test@example.com"));
        assertFalse(all.contains("1234567890"));
    }

    private IdentityUser identityUser(String status) {
        Map<String, Object> attributes = new HashMap<>();
        attributes.put("status", status);
        attributes.put("role", List.of("Volunteer"));
        attributes.put("agencyId", "test-agency");
        return new IdentityUser("test-osid",
                new PersonDetails("Test User", null, "Male", null, null),
                new org.sunbird.serve.identity.api.ContactDetails("test@example.com", "1234567890", new Address("Pune", null, null)),
                attributes);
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
}
