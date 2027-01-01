package org.sunbird.serve.identity.api;

/** What a mapping write did. */
public enum MappingOutcome {
    CREATED,
    /** The requested state already existed; nothing was changed. */
    ALREADY_ESTABLISHED,
    REPLACED,
    REVOKED,
    ALREADY_REVOKED
}