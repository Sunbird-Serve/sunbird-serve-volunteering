package org.sunbird.serve.identity.api;

/**
 * Creates and removes login accounts. The default implementation talks to Keycloak; other
 * implementations can be supplied as a bean.
 */
public interface AccountProvisioner {

    /**
     * Creates an enabled account whose user name and email are {@code email}.
     *
     * @return the account ID
     * @throws IdentityAccountException if the account cannot be created
     */
    String createAccount(String email, AccountSpec spec);

    /** Removes an account. Best effort: failures are logged and not thrown. */
    void deleteAccount(String accountId);
}
