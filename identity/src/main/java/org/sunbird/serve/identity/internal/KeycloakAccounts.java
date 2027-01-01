package org.sunbird.serve.identity.internal;

import java.util.List;
import java.util.Optional;

/** Read-only access to Keycloak accounts. */
public interface KeycloakAccounts {

    List<KeycloakAccount> listAll();

    Optional<KeycloakAccount> findById(String id);
}