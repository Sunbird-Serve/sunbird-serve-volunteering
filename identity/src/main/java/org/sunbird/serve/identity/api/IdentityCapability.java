package org.sunbird.serve.identity.api;

import java.util.List;
import java.util.Optional;

/**
 * What the Identity module offers to its host. Other implementations can replace the default one.
 *
 * <p>Lookups by email, by mobile number and the user list are served from an in-memory snapshot of the
 * user registry that refreshes in the background. {@link #findById} reads the registry directly.
 */
public interface IdentityCapability {

    /** Reads a User from the registry. Empty if the User does not exist. */
    Optional<IdentityUser> findById(String userId);

    /** Case-insensitive lookup by email. */
    Optional<IdentityUser> findByEmail(String email);

    /** Lookup by mobile number. Mobile is not unique; if several Users share it, one of them is returned. */
    Optional<IdentityUser> findByMobile(String mobile);

    /** Snapshot of all Users. */
    List<IdentityUser> listUsers();

    /**
     * Creates a User, and a login account if {@code account} is given.
     * The email is trimmed and lower-cased and must not be in use by another User.
     *
     * @throws IdentityConflictException    the email is already in use
     * @throws IdentityUnavailableException the duplicate check cannot be trusted yet (snapshot not loaded)
     * @throws IdentityAccountException     the login account could not be created; no User was created
     * @throws IdentityOperationException   the registry refused or failed; a created account is removed again
     */
    CreatedUser createUser(IdentityUser user, AccountSpec account);

    /**
     * Updates a User with the non-null fields of {@code patch}, including the entries of its attributes.
     * If an email is present it must not be in use by another User.
     *
     * @throws IdentityConflictException    the email is used by another User
     * @throws IdentityUnavailableException see {@link #createUser}
     * @throws IdentityOperationException   the registry refused or failed
     */
    void updateUser(String userId, IdentityUser patch);

    /**
     * Deletes a User after every {@link UserDeletionParticipant} has agreed.
     *
     * @return false if the User does not exist
     * @throws IdentityDeletionRefusedException a participant refused; nothing was deleted
     * @throws IdentityOperationException       the registry refused or failed
     */
    boolean deleteUser(String userId);
}
