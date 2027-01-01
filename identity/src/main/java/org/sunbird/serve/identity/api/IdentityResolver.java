package org.sunbird.serve.identity.api;

/**
 * Trusted resolution of an authenticated identity to a canonical User ID, through an active mapping only.
 * It never falls back to email or mobile matching.
 */
public interface IdentityResolver {

    /**
     * @param identity issuer and subject of a token the caller has already validated
     * @throws IdentityUnavailableException the registry could not be asked to confirm the User exists
     */
    Resolution resolve(ExternalIdentity identity);
}