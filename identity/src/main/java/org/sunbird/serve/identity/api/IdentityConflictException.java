package org.sunbird.serve.identity.api;

/** The email is already used by another User. */
public class IdentityConflictException extends IdentityException {

    public IdentityConflictException(String message) {
        super(message);
    }
}
