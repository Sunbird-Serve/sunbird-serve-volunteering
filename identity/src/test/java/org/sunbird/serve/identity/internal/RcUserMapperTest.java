package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.sunbird.serve.identity.api.Address;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RcUserMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String RC_USER = """
            {"osUpdatedAt":"2024-02-02T00:00:00.000Z","role":["Volunteer","nCoordinator"],"osCreatedAt":"2024-01-01T00:00:00.000Z",
             "osUpdatedBy":"anonymous","osCreatedBy":"anonymous","agencyId":"ag-1","osid":"1-abc",
             "contactDetails":{"osUpdatedAt":"u1","address":{"osUpdatedAt":"u2","osCreatedAt":"c2","osUpdatedBy":"b2","osCreatedBy":"d2",
                 "osid":"1-addr","state":"KA","city":"Bengaluru","country":"India"},
               "osCreatedAt":"c1","osUpdatedBy":"b1","mobile":"9876543210","osCreatedBy":"d1","osid":"1-contact","email":"a@b.org"},
             "osOwner":["owner-1"],
             "identityDetails":{"osUpdatedAt":"u3","gender":"Female","osCreatedAt":"c3","osUpdatedBy":"b3","dob":"1990-01-01",
                 "name":"Asha","osCreatedBy":"d3","osid":"1-ident","fullname":"Asha Rao","Nationality":"Indian"},
             "status":"Active","someFutureField":{"x":1}}
            """;

    @Test
    void readsCommonFieldsIntoTypedDetails() throws Exception {
        IdentityUser user = RcUserMapper.fromJson(JSON.readTree(RC_USER));

        assertEquals("1-abc", user.userId());
        assertEquals("Asha Rao", user.person().fullName());
        assertEquals("Asha", user.person().name());
        assertEquals("Female", user.person().gender());
        assertEquals("1990-01-01", user.person().dateOfBirth());
        assertEquals("Indian", user.person().nationality());
        assertEquals("a@b.org", user.contact().email());
        assertEquals("9876543210", user.contact().mobile());
        assertEquals("Bengaluru", user.contact().address().city());
        assertEquals("KA", user.contact().address().state());
        assertEquals("India", user.contact().address().country());
    }

    @Test
    void keepsEverythingElseAsOpaqueValues() throws Exception {
        IdentityUser user = RcUserMapper.fromJson(JSON.readTree(RC_USER));

        assertEquals(List.of("Volunteer", "nCoordinator"), user.attributes().get("role"));
        assertEquals("ag-1", user.attributes().get("agencyId"));
        assertEquals("Active", user.attributes().get("status"));
        assertEquals(List.of("owner-1"), user.attributes().get("osOwner"));
        assertEquals("2024-01-01T00:00:00.000Z", user.attributes().get("osCreatedAt"));
        assertEquals(Map.of("x", 1), user.attributes().get("someFutureField"));
        assertFalse(user.attributes().containsKey("osid"));
        assertEquals("1-contact", user.contact().additionalProperties().get("osid"));
        assertEquals("1-addr", user.contact().address().additionalProperties().get("osid"));
        assertEquals("1-ident", user.person().additionalProperties().get("osid"));
    }

    @Test
    void writesAttributesAndDetailsInTheRegistryFormat() throws Exception {
        IdentityUser user = new IdentityUser(null,
                new PersonDetails("Asha Rao", "Asha", "Female", "1990-01-01", "Indian"),
                new ContactDetails("a@b.org", "9876543210", new Address("Bengaluru", "KA", "India")),
                Map.of("role", List.of("Volunteer"), "agencyId", "ag-1", "status", "Active"));

        JsonNode expected = JSON.readTree("""
                {"role":["Volunteer"],"agencyId":"ag-1","status":"Active",
                 "contactDetails":{"email":"a@b.org","mobile":"9876543210","address":{"state":"KA","city":"Bengaluru","country":"India"}},
                 "identityDetails":{"gender":"Female","dob":"1990-01-01","name":"Asha","fullname":"Asha Rao","Nationality":"Indian"}}
                """);

        assertEquals(expected, RcUserMapper.toJson(user));
    }

    @Test
    void leavesNullsOutBecauseTheRegistryRejectsThem() {
        java.util.HashMap<String, Object> attributes = new java.util.HashMap<>();
        attributes.put("status", "Inactive");
        attributes.put("agencyId", null);
        IdentityUser patch = new IdentityUser(null, null, null, attributes);

        ObjectNode json = RcUserMapper.toJson(patch);

        assertEquals("{\"status\":\"Inactive\"}", json.toString());
    }

    @Test
    void doesNotWriteRegistryManagedFields() throws Exception {
        IdentityUser read = RcUserMapper.fromJson(JSON.readTree(RC_USER));

        ObjectNode written = RcUserMapper.toJson(new IdentityUser(null, read.person(), read.contact(), Map.of()));

        assertFalse(written.toString().contains("osid"));
        assertFalse(written.toString().contains("osCreatedAt"));
    }
}
