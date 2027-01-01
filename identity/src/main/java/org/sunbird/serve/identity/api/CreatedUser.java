package org.sunbird.serve.identity.api;

/**
 * Result of creating a User.
 *
 * @param userId    canonical User ID, null if the registry did not return one
 * @param accountId ID of the login account created together with the User, null if none was requested
 */
public record CreatedUser(String userId, String accountId) {
}
