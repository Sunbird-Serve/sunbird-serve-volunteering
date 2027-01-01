package org.sunbird.serve.identity.api;

import java.time.Instant;
import java.util.UUID;

/** The link between an authenticated identity and a canonical User. Contains nothing else about the User. */
public record IdentityMapping(UUID id, ExternalIdentity identity, String userId, MappingStatus status,
                              Instant createdAt, Instant updatedAt, Instant revokedAt) {
}