package org.sunbird.serve.identity.api;

import java.util.function.Consumer;

/**
 * Details for the login account that is created together with a User.
 * The account user name is the User's email. The caller chooses the initial password, so the
 * Identity module holds no credential policy of its own.
 *
 * <p>{@code afterAccountCreated} lets the host finish setting up the new account (for example roles)
 * before the User is created in the registry, which keeps the order account, host setup, User.
 * It receives the account ID. If it throws, the account is removed again and nothing else is created.
 *
 * @param initialPassword     required
 * @param temporaryPassword   true if the account owner must change the password at first sign-in
 * @param afterAccountCreated optional host step, runs once the account exists
 */
public record AccountSpec(String firstName, String lastName, String initialPassword, boolean temporaryPassword,
                          Consumer<String> afterAccountCreated) {

    public AccountSpec(String firstName, String lastName, String initialPassword, boolean temporaryPassword) {
        this(firstName, lastName, initialPassword, temporaryPassword, null);
    }

    @Override
    public String toString() {
        return "AccountSpec[temporaryPassword=" + temporaryPassword + "]";
    }
}
