package org.sunbird.serve.identity.api;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Person details of a User.
 *
 * @param additionalProperties opaque values stored next to these fields by the user registry that the
 *                             Identity module does not interpret. They are returned on read and ignored on write.
 */
public record PersonDetails(String fullName, String name, String gender, String dateOfBirth, String nationality,
                            Map<String, Object> additionalProperties) {

    public PersonDetails {
        additionalProperties = additionalProperties == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(additionalProperties));
    }

    public PersonDetails(String fullName, String name, String gender, String dateOfBirth, String nationality) {
        this(fullName, name, gender, dateOfBirth, nationality, null);
    }
}
