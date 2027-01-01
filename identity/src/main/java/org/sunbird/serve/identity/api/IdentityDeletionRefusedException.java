package org.sunbird.serve.identity.api;

/** A {@link UserDeletionParticipant} refused the deletion. The message is the reason. */
public class IdentityDeletionRefusedException extends IdentityException {

    public IdentityDeletionRefusedException(String message) {
        super(message);
    }
}
