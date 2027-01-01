package org.sunbird.serve.identity.api;

/** The user registry refused or failed a request. {@code httpStatus} is the status to report (500 if unknown). */
public class IdentityOperationException extends IdentityException {

    private final int httpStatus;

    public IdentityOperationException(int httpStatus, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
