package org.sunbird.serve.identity.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A User as the Identity module sees it.
 *
 * <p>Only common person and contact details are part of the contract. Anything else that the host stores
 * with the User record (for example roles, organisation references or a lifecycle status kept there for
 * historical reasons) travels in {@code attributes}. The Identity module never reads or interprets it; it
 * only stores it on write and returns it on read, so the host decides what the values mean.
 *
 * @param userId     canonical User ID, null before the User is created
 * @param person     person details, may be null
 * @param contact    contact details, may be null
 * @param attributes opaque host-owned values, never null
 */
public record IdentityUser(String userId, PersonDetails person, ContactDetails contact, Map<String, Object> attributes) {

    public IdentityUser {
        attributes = attributes == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }
}
