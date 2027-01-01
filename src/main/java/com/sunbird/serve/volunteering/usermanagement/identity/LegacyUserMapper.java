package com.sunbird.serve.volunteering.usermanagement.identity;

import com.sunbird.serve.volunteering.models.request.UserRequest;
import com.sunbird.serve.volunteering.models.response.IdentityDetails;
import com.sunbird.serve.volunteering.models.response.User;
import com.sunbird.serve.volunteering.models.response.UserAddress;
import com.sunbird.serve.volunteering.models.response.UserContactDetails;
import org.sunbird.serve.identity.api.Address;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.PersonDetails;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compatibility layer between the legacy /user API shapes and the Identity module.
 *
 * <p>The legacy API mixes common identity data with volunteering data (roles, agency, lifecycle status).
 * Identity does not know those fields. They travel through {@link IdentityUser#attributes()} under their
 * legacy names and this class is the only place that names them.
 */
public final class LegacyUserMapper {

    public static final String ROLE = "role";
    public static final String AGENCY_ID = "agencyId";
    public static final String STATUS = "status";
    public static final String SEND = "send";

    private LegacyUserMapper() {
    }

    /** Legacy create/update request to an Identity user. Null fields stay null. */
    public static IdentityUser toIdentity(UserRequest request) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        putIfNotNull(attributes, ROLE, request.getRole());
        putIfNotNull(attributes, AGENCY_ID, request.getAgencyId());
        putIfNotNull(attributes, STATUS, request.getStatus());

        PersonDetails person = null;
        com.sunbird.serve.volunteering.models.request.IdentityDetails i = request.getIdentityDetails();
        if (i != null) {
            person = new PersonDetails(i.getFullname(), i.getName(), i.getGender(), i.getDob(), i.getNationality());
        }

        ContactDetails contact = null;
        com.sunbird.serve.volunteering.models.request.ContactDetails c = request.getContactDetails();
        if (c != null) {
            Address address = null;
            if (c.getAddress() != null) {
                address = new Address(c.getAddress().getCity(), c.getAddress().getState(), c.getAddress().getCountry());
            }
            contact = new ContactDetails(c.getEmail(), c.getMobile(), address);
        }
        return new IdentityUser(null, person, contact, attributes);
    }

    /** A partial update that carries only attributes. */
    public static IdentityUser attributePatch(Map<String, Object> attributes) {
        return new IdentityUser(null, null, null, attributes);
    }

    /** Identity user to the legacy User response, including the registry's os* fields. */
    public static User toLegacy(IdentityUser user) {
        Map<String, Object> a = user.attributes();
        User result = new User();
        result.setOsid(user.userId());
        result.setRole(stringList(a.get(ROLE)));
        result.setAgencyId(string(a.get(AGENCY_ID)));
        result.setStatus(string(a.get(STATUS)));
        result.setOsOwner(stringList(a.get("osOwner")));
        result.setOsCreatedAt(string(a.get("osCreatedAt")));
        result.setOsUpdatedAt(string(a.get("osUpdatedAt")));
        result.setOsCreatedBy(string(a.get("osCreatedBy")));
        result.setOsUpdatedBy(string(a.get("osUpdatedBy")));

        ContactDetails c = user.contact();
        if (c != null) {
            UserContactDetails contact = new UserContactDetails();
            contact.setEmail(c.email());
            contact.setMobile(c.mobile());
            copyOsFields(c.additionalProperties(), contact::setOsid, contact::setOsCreatedAt, contact::setOsUpdatedAt,
                    contact::setOsCreatedBy, contact::setOsUpdatedBy);
            Address ad = c.address();
            if (ad != null) {
                UserAddress address = new UserAddress();
                address.setCity(ad.city());
                address.setState(ad.state());
                address.setCountry(ad.country());
                copyOsFields(ad.additionalProperties(), address::setOsid, address::setOsCreatedAt, address::setOsUpdatedAt,
                        address::setOsCreatedBy, address::setOsUpdatedBy);
                contact.setAddress(address);
            }
            result.setContactDetails(contact);
        }

        PersonDetails p = user.person();
        if (p != null) {
            IdentityDetails identity = new IdentityDetails();
            identity.setFullname(p.fullName());
            identity.setName(p.name());
            identity.setGender(p.gender());
            identity.setDob(p.dateOfBirth());
            identity.setNationality(p.nationality());
            copyOsFields(p.additionalProperties(), identity::setOsid, identity::setOsCreatedAt, identity::setOsUpdatedAt,
                    identity::setOsCreatedBy, identity::setOsUpdatedBy);
            result.setIdentityDetails(identity);
        }
        return result;
    }

    private static void copyOsFields(Map<String, Object> extra,
                                     java.util.function.Consumer<String> osid,
                                     java.util.function.Consumer<String> createdAt,
                                     java.util.function.Consumer<String> updatedAt,
                                     java.util.function.Consumer<String> createdBy,
                                     java.util.function.Consumer<String> updatedBy) {
        osid.accept(string(extra.get("osid")));
        createdAt.accept(string(extra.get("osCreatedAt")));
        updatedAt.accept(string(extra.get("osUpdatedAt")));
        createdBy.accept(string(extra.get("osCreatedBy")));
        updatedBy.accept(string(extra.get("osUpdatedBy")));
    }

    private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(LegacyUserMapper::string).toList();
        }
        return null;
    }
}
