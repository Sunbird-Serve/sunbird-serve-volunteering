package com.sunbird.serve.volunteering.usermanagement.identity;

import org.springframework.stereotype.Component;
import org.sunbird.serve.identity.api.HostAttributePolicy;

import java.util.Set;

/**
 * Transitional compatibility: the only legacy attributes Volunteering may write through the Identity module.
 * {@code role}, {@code agencyId} and {@code status} (the volunteer lifecycle) still live on the registry's
 * User record. {@code send} is a flag the legacy status and agency updates have always sent along.
 *
 * <p>They are not authoritative for authorisation (that comes from the token), and new Identity workflows
 * must not use them. Remove them as roles and organisation membership move to the Hub and the volunteer
 * lifecycle moves to Volunteering's own data (#110, #112, Hub #23).
 */
@Component
public class LegacyAttributePolicy implements HostAttributePolicy {

    @Override
    public Set<String> writableKeys() {
        return Set.of(LegacyUserMapper.ROLE, LegacyUserMapper.AGENCY_ID, LegacyUserMapper.STATUS, LegacyUserMapper.SEND);
    }
}
