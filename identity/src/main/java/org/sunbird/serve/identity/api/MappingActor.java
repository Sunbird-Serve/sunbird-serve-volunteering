package org.sunbird.serve.identity.api;

/**
 * Who makes a mapping change and why. Recorded in the history. Required for every write.
 *
 * @param actor  a stable name of the trusted workflow or person, for example {@code migration:alice}
 * @param reason free text, for example a ticket or run reference. Must not contain personal data.
 */
public record MappingActor(String actor, String reason) {

    public MappingActor {
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("actor is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        actor = actor.trim();
        reason = reason.trim();
    }
}