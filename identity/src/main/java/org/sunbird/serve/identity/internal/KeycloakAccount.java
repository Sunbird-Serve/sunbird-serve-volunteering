package org.sunbird.serve.identity.internal;

/** The fields of a Keycloak account the migration looks at. Nothing else is read or kept. */
public record KeycloakAccount(String id, String username, String email, boolean emailVerified, boolean enabled, Long createdTimestamp) {
}