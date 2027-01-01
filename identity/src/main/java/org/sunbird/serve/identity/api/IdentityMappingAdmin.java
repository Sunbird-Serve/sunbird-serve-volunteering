package org.sunbird.serve.identity.api;

import java.util.List;
import java.util.Optional;

/**
 * Trusted mapping writes and reads. For internal workflows and authorised migration only:
 * no controller may use it, and the module exposes no endpoint for it.
 *
 * <p>Every write needs a {@link MappingActor} and is recorded in the history in the same transaction.
 * Writes check that the User exists in the registry.
 */
public interface IdentityMappingAdmin {

    /**
     * Creates the mapping if none exists. Idempotent for the same identity and User.
     *
     * @throws IdentityMappingException IDENTITY_MAPPED_TO_OTHER_USER, USER_HAS_ACTIVE_IDENTITY,
     *                                  IDENTITY_REVOKED, USER_NOT_FOUND, CONCURRENT_CHANGE
     */
    MappingChange establish(ExternalIdentity identity, String userId, MappingActor actor);

    /**
     * Revokes the active mapping of the identity. Idempotent.
     *
     * @throws IdentityMappingException NOT_FOUND
     */
    MappingChange revoke(ExternalIdentity identity, MappingActor actor);

    /**
     * Makes {@code newIdentity} the User's one active identity in a single transaction: the User's current
     * active mapping, if any, is revoked and the new one is created (or a revoked one for that identity is
     * reactivated). An identity that is actively mapped to another User is never taken over.
     *
     * @throws IdentityMappingException IDENTITY_MAPPED_TO_OTHER_USER, USER_NOT_FOUND, CONCURRENT_CHANGE
     */
    MappingChange replace(String userId, ExternalIdentity newIdentity, MappingActor actor);

    Optional<IdentityMapping> find(ExternalIdentity identity);

    Optional<IdentityMapping> findActiveForUser(String userId);

    /** History of one identity, oldest first. */
    List<MappingEvent> history(ExternalIdentity identity);

    /** History of every mapping the User was part of, oldest first. */
    List<MappingEvent> historyForUser(String userId);
}