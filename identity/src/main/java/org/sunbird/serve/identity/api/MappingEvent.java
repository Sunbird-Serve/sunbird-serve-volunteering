package org.sunbird.serve.identity.api;

import java.time.Instant;
import java.util.UUID;

/** One entry of the append-only history of a mapping. */
public record MappingEvent(long id, UUID mappingId, MappingEventType type, ExternalIdentity identity,
                           String previousUserId, String userId, String actor, String reason, Instant occurredAt) {
}