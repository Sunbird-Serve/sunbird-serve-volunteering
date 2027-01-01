package org.sunbird.serve.identity.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Postal location of a User.
 *
 * @param additionalProperties opaque registry values, returned on read and ignored on write
 */
public record Address(String city, String state, String country, Map<String, Object> additionalProperties) {

    public Address {
        additionalProperties = additionalProperties == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(additionalProperties));
    }

    public Address(String city, String state, String country) {
        this(city, state, country, null);
    }
}
