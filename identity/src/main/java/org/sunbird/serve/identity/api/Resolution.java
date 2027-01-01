package org.sunbird.serve.identity.api;

import java.util.UUID;

/**
 * Result of resolving an authenticated identity to a canonical User ID.
 *
 * @param userId    set only when {@code status} is RESOLVED
 * @param mappingId the mapping involved, if any
 * @param detail    short machine-readable reason for CONFLICT, otherwise null
 */
public record Resolution(ResolutionStatus status, String userId, UUID mappingId, String detail) {

    public static Resolution resolved(String userId, UUID mappingId) {
        return new Resolution(ResolutionStatus.RESOLVED, userId, mappingId, null);
    }

    public static Resolution notMapped() {
        return new Resolution(ResolutionStatus.NOT_MAPPED, null, null, null);
    }

    public static Resolution revoked(UUID mappingId) {
        return new Resolution(ResolutionStatus.REVOKED, null, mappingId, null);
    }

    public static Resolution conflict(UUID mappingId, String detail) {
        return new Resolution(ResolutionStatus.CONFLICT, null, mappingId, detail);
    }
}