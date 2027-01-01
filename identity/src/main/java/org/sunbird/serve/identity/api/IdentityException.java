package org.sunbird.serve.identity.api;

/** Base class of the failures the Identity module reports to its host. */
public abstract class IdentityException extends RuntimeException {

    protected IdentityException(String message) {
        super(message);
    }

    protected IdentityException(String message, Throwable cause) {
        super(message, cause);
    }
}
