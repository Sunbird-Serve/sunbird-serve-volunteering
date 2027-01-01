package org.sunbird.serve.identity.api;

/** The module cannot answer reliably yet, for example before the first registry snapshot has loaded. */
public class IdentityUnavailableException extends IdentityException {

    public IdentityUnavailableException(String message) {
        super(message);
    }
}
