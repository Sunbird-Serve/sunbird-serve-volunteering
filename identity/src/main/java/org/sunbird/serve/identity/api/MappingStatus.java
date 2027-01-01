package org.sunbird.serve.identity.api;

/** State of an IdentityMapping. Only ACTIVE mappings resolve. */
public enum MappingStatus {
    ACTIVE,
    REVOKED
}