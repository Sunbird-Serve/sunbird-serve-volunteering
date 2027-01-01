package org.sunbird.serve.identity.internal;

import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMapping;

import java.util.Optional;

/** Read-only view of the mapping store. The migration dry run receives only this. */
public interface MappingReader {

    Optional<IdentityMapping> find(ExternalIdentity identity);

    Optional<IdentityMapping> findActiveForUser(String userId);
}