package org.sunbird.serve.identity.internal;

import org.sunbird.serve.identity.api.IdentityUser;

import java.util.List;
import java.util.Optional;

/** Read-only access to the canonical Users. The migration cannot write through it. */
public interface RegistryUsers {

    List<IdentityUser> listAll();

    Optional<IdentityUser> find(String userId);
}