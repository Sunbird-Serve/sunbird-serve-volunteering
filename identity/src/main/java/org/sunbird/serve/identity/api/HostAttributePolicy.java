package org.sunbird.serve.identity.api;

import java.util.Set;

/**
 * Transitional compatibility mechanism, not part of the long-term canonical Identity model.
 *
 * <p>A host may let legacy values that still live on the registry's User record (for example a role,
 * an organisation reference or a lifecycle status) pass through {@link IdentityUser#attributes()}.
 * The host declares here which keys it may write. Identity rejects every other key, and always rejects
 * keys that start with {@code os}, which the registry manages itself.
 *
 * <p>Rules for everyone: Identity never reads or interprets these values. They are not authoritative for
 * authorisation. New Identity workflows must not depend on them. They are to be removed as the owning
 * modules take over those concerns.
 *
 * <p>Without a bean of this type no attribute can be written.
 */
public interface HostAttributePolicy {

    /** Keys the host may write. */
    Set<String> writableKeys();
}
