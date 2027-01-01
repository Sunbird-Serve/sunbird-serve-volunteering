package org.sunbird.serve.identity.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Contact details of a User. Email is the unique key that the Identity module enforces.
 * Mobile number is not assumed to be unique.
 *
 * @param additionalProperties opaque registry values, returned on read and ignored on write
 */
public record ContactDetails(String email, String mobile, Address address, Map<String, Object> additionalProperties) {

    public ContactDetails {
        additionalProperties = additionalProperties == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(additionalProperties));
    }

    public ContactDetails(String email, String mobile, Address address) {
        this(email, mobile, address, null);
    }
}
