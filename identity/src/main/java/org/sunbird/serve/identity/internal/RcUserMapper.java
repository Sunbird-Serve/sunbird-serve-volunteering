package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.sunbird.serve.identity.api.Address;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Converts between the registry's User JSON and {@link IdentityUser}.
 * The registry format never leaves this package.
 */
final class RcUserMapper {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Set<String> PERSON_FIELDS = Set.of("fullname", "name", "gender", "dob", "Nationality");
    private static final Set<String> CONTACT_FIELDS = Set.of("email", "mobile", "address");
    private static final Set<String> ADDRESS_FIELDS = Set.of("city", "state", "country");
    private static final Set<String> STRUCTURAL_FIELDS = Set.of("osid", "contactDetails", "identityDetails");

    private RcUserMapper() {
    }

    static IdentityUser fromJson(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode identity = node.get("identityDetails");
        JsonNode contact = node.get("contactDetails");

        PersonDetails person = null;
        if (identity != null && identity.isObject()) {
            person = new PersonDetails(text(identity, "fullname"), text(identity, "name"), text(identity, "gender"),
                    text(identity, "dob"), text(identity, "Nationality"), rest(identity, PERSON_FIELDS));
        }

        ContactDetails contactDetails = null;
        if (contact != null && contact.isObject()) {
            JsonNode address = contact.get("address");
            Address addr = null;
            if (address != null && address.isObject()) {
                addr = new Address(text(address, "city"), text(address, "state"), text(address, "country"),
                        rest(address, ADDRESS_FIELDS));
            }
            contactDetails = new ContactDetails(text(contact, "email"), text(contact, "mobile"), addr,
                    rest(contact, CONTACT_FIELDS));
        }

        return new IdentityUser(text(node, "osid"), person, contactDetails, rest(node, STRUCTURAL_FIELDS));
    }

    /** Builds the registry request body. Null values are left out, because the registry rejects them. */
    static ObjectNode toJson(IdentityUser user) {
        ObjectNode body = JSON.createObjectNode();
        for (Map.Entry<String, Object> entry : user.attributes().entrySet()) {
            if (entry.getValue() != null) {
                body.set(entry.getKey(), JSON.valueToTree(entry.getValue()));
            }
        }
        ContactDetails contact = user.contact();
        if (contact != null) {
            ObjectNode c = body.putObject("contactDetails");
            put(c, "email", contact.email());
            put(c, "mobile", contact.mobile());
            Address a = contact.address();
            if (a != null) {
                ObjectNode address = c.putObject("address");
                put(address, "state", a.state());
                put(address, "city", a.city());
                put(address, "country", a.country());
            }
        }
        PersonDetails person = user.person();
        if (person != null) {
            ObjectNode p = body.putObject("identityDetails");
            put(p, "gender", person.gender());
            put(p, "dob", person.dateOfBirth());
            put(p, "name", person.name());
            put(p, "fullname", person.fullName());
            put(p, "Nationality", person.nationality());
        }
        return body;
    }

    private static void put(ObjectNode node, String field, String value) {
        if (value != null) {
            node.put(field, value);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static Map<String, Object> rest(JsonNode node, Set<String> exclude) {
        Map<String, Object> result = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> it = node.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!exclude.contains(e.getKey()) && !e.getValue().isNull()) {
                result.put(e.getKey(), JSON.convertValue(e.getValue(), Object.class));
            }
        }
        return result;
    }
}
