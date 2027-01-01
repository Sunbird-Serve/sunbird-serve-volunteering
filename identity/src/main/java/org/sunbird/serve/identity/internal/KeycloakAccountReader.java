package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads Keycloak accounts through the Admin REST API. It only sends GET requests, plus the token request
 * of the client credentials grant. It cannot create, change or delete an account.
 */
public class KeycloakAccountReader implements KeycloakAccounts {

    private static final int PAGE = 200;

    private final WebClient web;
    private final String baseUrl;
    private final String realm;
    private final String clientId;
    private final String clientSecret;

    public KeycloakAccountReader(String baseUrl, String realm, String clientId, String clientSecret) {
        this.web = WebClient.builder().codecs(c -> c.defaultCodecs().maxInMemorySize(8 * 1024 * 1024)).build();
        this.baseUrl = baseUrl;
        this.realm = realm;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
    }

    /** All accounts, read page by page. */
    @Override
    public List<KeycloakAccount> listAll() {
        String token = token();
        List<KeycloakAccount> all = new ArrayList<>();
        int first = 0;
        while (true) {
            final int from = first;
            JsonNode page = web.get()
                    .uri(baseUrl + "/admin/realms/" + realm + "/users?first=" + from + "&max=" + PAGE)
                    .headers(h -> h.setBearerAuth(token))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve().bodyToMono(JsonNode.class).block();
            if (page == null || !page.isArray() || page.isEmpty()) {
                break;
            }
            page.forEach(n -> all.add(parse(n)));
            if (page.size() < PAGE) {
                break;
            }
            first += PAGE;
        }
        return all;
    }

    public Optional<KeycloakAccount> findById(String id) {
        try {
            JsonNode n = web.get()
                    .uri(baseUrl + "/admin/realms/" + realm + "/users/" + id)
                    .headers(h -> h.setBearerAuth(token()))
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve().bodyToMono(JsonNode.class).block();
            return n == null ? Optional.empty() : Optional.of(parse(n));
        } catch (WebClientResponseException.NotFound e) {
            return Optional.empty();
        }
    }

    private String token() {
        JsonNode t = web.post()
                .uri(baseUrl + "/realms/" + realm + "/protocol/openid-connect/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("grant_type", "client_credentials")
                        .with("client_id", clientId).with("client_secret", clientSecret))
                .retrieve().bodyToMono(JsonNode.class).block();
        if (t == null || !t.hasNonNull("access_token")) {
            throw new IllegalStateException("Keycloak did not return an access token");
        }
        return t.get("access_token").asText();
    }

    private static KeycloakAccount parse(JsonNode n) {
        return new KeycloakAccount(text(n, "id"), text(n, "username"), text(n, "email"),
                n.path("emailVerified").asBoolean(false), n.path("enabled").asBoolean(false),
                n.hasNonNull("createdTimestamp") ? n.get("createdTimestamp").asLong() : null);
    }

    private static String text(JsonNode n, String f) {
        return n.hasNonNull(f) ? n.get(f).asText() : null;
    }
}