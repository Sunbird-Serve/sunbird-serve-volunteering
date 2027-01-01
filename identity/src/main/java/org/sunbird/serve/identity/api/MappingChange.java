package org.sunbird.serve.identity.api;

/** Result of a mapping write: what happened and the mapping as it is now. */
public record MappingChange(MappingOutcome outcome, IdentityMapping mapping) {
}