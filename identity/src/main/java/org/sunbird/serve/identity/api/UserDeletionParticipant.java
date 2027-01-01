package org.sunbird.serve.identity.api;

/**
 * Lets a host module take part in deleting a User without the Identity module knowing about the host's data.
 * Implementations are Spring beans; the Identity module calls them in bean order before it deletes the User.
 * A participant may remove data it owns, or refuse by throwing {@link IdentityDeletionRefusedException}.
 */
public interface UserDeletionParticipant {

    /**
     * Called before the User is removed.
     *
     * @throws IdentityDeletionRefusedException to stop the deletion
     */
    void beforeDelete(String userId);
}
