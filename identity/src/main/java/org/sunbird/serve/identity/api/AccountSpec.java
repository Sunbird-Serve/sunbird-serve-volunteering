package org.sunbird.serve.identity.api;

/**
 * Details for the login account that is created together with a User.
 * The account user name is the User's email. The caller chooses the initial password, so the
 * Identity module holds no credential policy of its own.
 *
 * @param initialPassword   required
 * @param temporaryPassword true if the account owner must change the password at first sign-in
 */
public record AccountSpec(String firstName, String lastName, String initialPassword, boolean temporaryPassword) {

    @Override
    public String toString() {
        return "AccountSpec[firstName=" + firstName + ", lastName=" + lastName + ", initialPassword=***, temporaryPassword="
                + temporaryPassword + "]";
    }
}
