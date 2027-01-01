package org.sunbird.serve.identity.internal;

import org.sunbird.serve.identity.api.IdentityUser;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** {@link RegistryUsers} on top of the registry client, using only its read operations. */
public class RcRegistryUsers implements RegistryUsers {

    private final RcUserClient client;

    public RcRegistryUsers(RcUserClient client) {
        this.client = client;
    }

    @Override
    public List<IdentityUser> listAll() {
        return client.fetchAll().stream().map(RcUserMapper::fromJson).filter(Objects::nonNull).toList();
    }

    @Override
    public Optional<IdentityUser> find(String userId) {
        return client.get(userId).map(RcUserMapper::fromJson);
    }
}