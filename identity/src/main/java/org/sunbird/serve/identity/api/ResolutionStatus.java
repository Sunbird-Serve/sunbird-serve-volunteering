package org.sunbird.serve.identity.api;

/** Outcome of resolving an authenticated identity. */
public enum ResolutionStatus {
    /** An active mapping exists and its User exists. */
    RESOLVED,
    /** No mapping exists for this identity. */
    NOT_MAPPED,
    /** A mapping existed and was revoked. The identity must not be used. */
    REVOKED,
    /** A mapping exists but cannot be trusted, for example its User no longer exists in the registry. */
    CONFLICT
}