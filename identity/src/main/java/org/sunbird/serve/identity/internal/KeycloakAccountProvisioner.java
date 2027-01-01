package org.sunbird.serve.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.sunbird.serve.identity.api.AccountProvisioner;
import org.sunbird.serve.identity.api.AccountSpec;
import org.sunbird.serve.identity.api.IdentityAccountException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Creates and removes login accounts through the Keycloak Admin REST API, using a service account
 * (client credentials grant).
 */
public class KeycloakAccountProvisioner implements AccountProvisioner {

    private static final Logger log = LoggerFactory.getLogger(KeycloakAccountProvisioner.class);

    private final WebClient webClient = WebClient.builder().build();
    private final String keycloakUrl;
    private final String realm;
    private final String clientId;
    private final String clientSecret;

    public KeycloakAccountProvisioner(String keycloakUrl, String realm, String clientId, String clientSecret) {
        this.keycloakUrl = keycloakUrl;
        this.realm = realm;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    @Override
    public String createAccount(String email, AccountSpec spec) {
        try {
            log.info("Creating Keycloak user with email '{}'", email);
            if (spec == null || spec.initialPassword() == null) {
                throw new IdentityAccountException("An initial password is required to create an account");
            }

            String accessToken = getServiceAccountToken();
            if (accessToken == null) {
                throw new IdentityAccountException("Could not get a service account token");
            }

            Map<String, Object> credential = Map.of(
                    "type", "password",
                    "value", spec.initialPassword(),
                    "temporary", spec.temporaryPassword());

            Map<String, Object> userRepresentation = new HashMap<>();
            userRepresentation.put("username", email);
            userRepresentation.put("email", email);
            userRepresentation.put("firstName", spec.firstName() != null ? spec.firstName() : "");
            userRepresentation.put("lastName", spec.lastName() != null ? spec.lastName() : "");
            userRepresentation.put("enabled", true);
            userRepresentation.put("credentials", List.of(credential));

            // Keycloak returns 201 with Location: .../users/{newUserId}
            var response = webClient.post()
                    .uri(keycloakUrl + "/admin/realms/" + realm + "/users")
                    .headers(h -> h.setBearerAuth(accessToken))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(userRepresentation)
                    .retrieve()
                    .toBodilessEntity()
                    .block();

            if (response == null || response.getHeaders().getLocation() == null) {
                throw new IdentityAccountException("Keycloak user creation response has no Location header");
            }

            String location = response.getHeaders().getLocation().toString();
            String accountId = location.substring(location.lastIndexOf('/') + 1);
            log.info("Created Keycloak user '{}' with ID '{}'", email, accountId);
            return accountId;
        } catch (IdentityAccountException e) {
            log.error("Failed to create Keycloak user '{}': {}", email, e.getMessage());
            throw e;
        } catch (WebClientResponseException e) {
            log.error("Failed to create Keycloak user '{}': {} - {}", email, e.getStatusCode(), e.getResponseBodyAsString());
            throw new IdentityAccountException("Keycloak user creation failed: " + e.getStatusCode(), e);
        } catch (Exception e) {
            log.error("Unexpected error creating Keycloak user '{}': {}", email, e.getMessage());
            throw new IdentityAccountException("Keycloak user creation failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void deleteAccount(String accountId) {
        try {
            log.warn("Rolling back: deleting Keycloak user '{}'", accountId);
            String accessToken = getServiceAccountToken();
            if (accessToken == null) {
                log.error("Failed to get service account token, cannot delete Keycloak user '{}'", accountId);
                return;
            }
            webClient.delete()
                    .uri(keycloakUrl + "/admin/realms/" + realm + "/users/" + accountId)
                    .headers(h -> h.setBearerAuth(accessToken))
                    .retrieve()
                    .toBodilessEntity()
                    .block();
            log.warn("Deleted Keycloak user '{}' during rollback", accountId);
        } catch (Exception e) {
            log.error("Failed to delete Keycloak user '{}' during rollback: {}", accountId, e.getMessage());
        }
    }

    private String getServiceAccountToken() {
        try {
            String tokenUrl = keycloakUrl + "/realms/" + realm + "/protocol/openid-connect/token";

            @SuppressWarnings("unchecked")
            Map<String, Object> tokenResponse = webClient.post()
                    .uri(tokenUrl)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(BodyInserters.fromFormData("grant_type", "client_credentials")
                            .with("client_id", clientId)
                            .with("client_secret", clientSecret))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .block();

            if (tokenResponse != null && tokenResponse.containsKey("access_token")) {
                return (String) tokenResponse.get("access_token");
            }
            log.error("Token response did not contain access_token");
            return null;
        } catch (WebClientResponseException e) {
            log.error("Failed to get service account token: {} - {}", e.getStatusCode(), e.getResponseBodyAsString());
            return null;
        } catch (Exception e) {
            log.error("Failed to get service account token: {}", e.getMessage());
            return null;
        }
    }
}
