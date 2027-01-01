package org.sunbird.serve.identity.api;

/**
 * An authenticated identity: the issuer and subject of a validated token.
 * Both values must come from a token the host has already validated. Email and mobile are not part of it.
 */
public record ExternalIdentity(String issuer, String subject) {

    public ExternalIdentity {
        issuer = require(issuer, "issuer", 512);
        subject = require(subject, "subject", 255);
    }

    private static String require(String value, String name, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(name + " is longer than " + max + " characters");
        }
        return trimmed;
    }
}