package org.sunbird.serve.identity.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.sunbird.serve.identity.api.AccountProvisioner;
import org.sunbird.serve.identity.api.HostAttributePolicy;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.UserDeletionParticipant;
import org.sunbird.serve.identity.internal.DefaultIdentityCapability;
import org.sunbird.serve.identity.internal.KeycloakAccountProvisioner;
import org.sunbird.serve.identity.internal.RcUserClient;
import org.sunbird.serve.identity.internal.UserCache;

/**
 * Registers the default Identity capability. Every bean can be replaced by defining one of the same type.
 * Property names are unchanged from the time this code lived in Volunteering.
 */
@AutoConfiguration
@EnableScheduling
public class IdentityAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public RcUserClient identityRcUserClient(
            @Value("${rc.service.base-url}") String baseUrl,
            @Value("${rc.fetch.start:2023-08-01T00:00:00Z}") String fetchStart,
            @Value("${rc.fetch.window-size:2000}") int windowSize,
            @Value("${rc.fetch.max-requests:200}") int maxRequests,
            @Value("${identity.registry.wiretap:false}") boolean wiretap) {
        return new RcUserClient(baseUrl, fetchStart, windowSize, maxRequests, wiretap);
    }

    @Bean
    @ConditionalOnMissingBean
    public UserCache identityUserCache(RcUserClient client) {
        return new UserCache(client);
    }

    @Bean
    @ConditionalOnMissingBean
    public AccountProvisioner identityAccountProvisioner(
            @Value("${keycloak.admin.url}") String url,
            @Value("${keycloak.admin.realm}") String realm,
            @Value("${keycloak.admin.client-id}") String clientId,
            @Value("${keycloak.admin.client-secret}") String clientSecret) {
        return new KeycloakAccountProvisioner(url, realm, clientId, clientSecret);
    }

    @Bean
    @ConditionalOnMissingBean(IdentityCapability.class)
    public IdentityCapability identityCapability(RcUserClient client, UserCache cache, AccountProvisioner accounts,
                                                 ObjectProvider<UserDeletionParticipant> participants,
                                                 ObjectProvider<HostAttributePolicy> attributePolicy,
                                                 ObjectProvider<org.sunbird.serve.identity.internal.UserDeletionListener> deletionListener) {
        return new DefaultIdentityCapability(client, cache, accounts, participants.orderedStream().toList(),
                attributePolicy.getIfAvailable(), deletionListener.getIfAvailable());
    }
}
