package org.sunbird.serve.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityException;
import org.sunbird.serve.identity.api.IdentityMapping;
import org.sunbird.serve.identity.api.IdentityResolver;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.MappingStatus;
import org.sunbird.serve.identity.api.Resolution;

import java.util.Optional;
import java.util.function.Predicate;

/** Resolves through the mapping store only. No email or mobile lookup happens here. */
public class DefaultIdentityResolver implements IdentityResolver {

    private static final Logger log = LoggerFactory.getLogger(DefaultIdentityResolver.class);

    private final MappingReader mappings;
    private final Predicate<String> userExists;

    public DefaultIdentityResolver(MappingReader mappings, Predicate<String> userExists) {
        this.mappings = mappings;
        this.userExists = userExists;
    }

    @Override
    public Resolution resolve(ExternalIdentity identity) {
        Optional<IdentityMapping> found = mappings.find(identity);
        if (found.isEmpty()) {
            return Resolution.notMapped();
        }
        IdentityMapping mapping = found.get();
        if (mapping.status() == MappingStatus.REVOKED) {
            return Resolution.revoked(mapping.id());
        }
        boolean exists;
        try {
            exists = userExists.test(mapping.userId());
        } catch (IdentityException e) {
            throw new IdentityUnavailableException("The user directory could not confirm the mapped user. Please retry.");
        }
        if (!exists) {
            log.warn("Active identity mapping {} points to user {} which does not exist in the registry", mapping.id(), mapping.userId());
            return Resolution.conflict(mapping.id(), "USER_MISSING");
        }
        return Resolution.resolved(mapping.userId(), mapping.id());
    }
}