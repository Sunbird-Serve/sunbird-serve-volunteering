package org.sunbird.serve.identity.api;

/** A mapping write was refused. The reason says why. Nothing was changed. */
public class IdentityMappingException extends IdentityException {

    public enum Reason {
        /** The authenticated identity is already mapped to a different User. */
        IDENTITY_MAPPED_TO_OTHER_USER,
        /** The User already has a different active authenticated identity. */
        USER_HAS_ACTIVE_IDENTITY,
        /** The identity was mapped before and revoked. Reuse needs an explicit replacement. */
        IDENTITY_REVOKED,
        /** The User does not exist in the user registry. */
        USER_NOT_FOUND,
        /** There is no mapping for this identity. */
        NOT_FOUND,
        /** A concurrent change won. Re-read and decide again. */
        CONCURRENT_CHANGE
    }

    private final Reason reason;

    public IdentityMappingException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }
}