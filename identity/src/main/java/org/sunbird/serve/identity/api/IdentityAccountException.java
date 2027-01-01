package org.sunbird.serve.identity.api;

/** The login account could not be created. */
public class IdentityAccountException extends IdentityException {

    public IdentityAccountException(String message) {
        super(message);
    }

    public IdentityAccountException(String message, Throwable cause) {
        super(message, cause);
    }
}
