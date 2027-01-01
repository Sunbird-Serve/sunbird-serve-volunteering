package org.sunbird.serve.identity.api;

/** What happened to a mapping. */
public enum MappingEventType {
    /** A mapping was created. */
    ESTABLISHED,
    /** An active mapping was revoked. */
    REVOKED,
    /** A revoked mapping became active again for the same User. */
    REACTIVATED,
    /** A revoked mapping became active for a different User (explicit replacement). */
    REASSIGNED
}