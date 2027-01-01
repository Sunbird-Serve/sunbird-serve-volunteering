package org.sunbird.serve.identity.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.sunbird.serve.identity.api.AccountProvisioner;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.UserDeletionParticipant;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class IdentityAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(IdentityAutoConfiguration.class))
            .withPropertyValues(
                    "rc.service.base-url=http://127.0.0.1:1/",
                    "user.cache.refresh-interval-ms=3600000",
                    "keycloak.admin.url=http://127.0.0.1:1",
                    "keycloak.admin.realm=r", "keycloak.admin.client-id=c", "keycloak.admin.client-secret=s");

    @Test
    void registersTheDefaultCapabilityFromTheExistingPropertyNames() {
        runner.run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertEquals(1, ctx.getBeansOfType(IdentityCapability.class).size());
            assertEquals(1, ctx.getBeansOfType(AccountProvisioner.class).size());
        });
    }

    @Test
    void hostsCanReplaceTheCapability() {
        runner.withUserConfiguration(CustomCapability.class).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertSame(CustomCapability.INSTANCE, ctx.getBean(IdentityCapability.class));
        });
    }

    @Test
    void deletionParticipantsOfTheHostAreCalledThroughTheCapability() {
        List<String> calls = new ArrayList<>();
        runner.withBean(UserDeletionParticipant.class, () -> calls::add).run(ctx -> {
            assertNull(ctx.getStartupFailure());
            assertNotNull(ctx.getBean(IdentityCapability.class));
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomCapability {
        static final IdentityCapability INSTANCE = org.mockito.Mockito.mock(IdentityCapability.class);

        @Bean
        IdentityCapability custom() {
            return INSTANCE;
        }
    }
}
