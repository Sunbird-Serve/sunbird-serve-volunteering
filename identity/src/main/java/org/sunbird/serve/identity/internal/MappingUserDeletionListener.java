package org.sunbird.serve.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sunbird.serve.identity.api.MappingActor;

/** Revokes the active mapping of a deleted User, so the identity stops resolving to a User that no longer exists. */
public class MappingUserDeletionListener implements UserDeletionListener {

    private static final Logger log = LoggerFactory.getLogger(MappingUserDeletionListener.class);
    private static final MappingActor ACTOR = new MappingActor("identity-module", "USER_DELETED");

    private final JdbcIdentityMappingStore store;
    private final UserExistence existence;

    public MappingUserDeletionListener(JdbcIdentityMappingStore store, UserExistence existence) {
        this.store = store;
        this.existence = existence;
    }

    @Override
    public void afterUserDeleted(String userId) {
        existence.forget(userId);
        try {
            store.revokeActiveForUser(userId, ACTOR);
        } catch (RuntimeException e) {
            // The resolver reports CONFLICT (USER_MISSING) for such a mapping, so it is not trusted in the meantime
            log.error("Could not revoke the identity mapping of deleted user {}: {}", userId, e.getClass().getSimpleName());
        }
    }
}