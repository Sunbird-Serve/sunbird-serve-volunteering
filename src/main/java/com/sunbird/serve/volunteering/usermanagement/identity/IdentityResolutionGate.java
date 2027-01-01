package com.sunbird.serve.volunteering.usermanagement.identity;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityResolver;
import org.sunbird.serve.identity.api.Resolution;

import java.util.Optional;
import java.util.Set;

/**
 * The controlled cutover from email-based to mapping-based resolution of the calling user.
 * Reads issuer and subject only from the validated token in the security context.
 */
@Component
@Slf4j
public class IdentityResolutionGate {

    private static final Set<String> DIRECTORY_ROLES =
            Set.of("ROLE_sAdmin", "ROLE_nAdmin", "ROLE_nCoordinator", "ROLE_vAdmin", "ROLE_vCoordinator");

    private final IdentityResolutionMode mode;
    private final ObjectProvider<IdentityResolver> resolver;
    private final ObjectProvider<MeterRegistry> meters;

    public IdentityResolutionGate(@Value("${identity.resolution.mode:LEGACY}") String mode,
                                  ObjectProvider<IdentityResolver> resolver,
                                  ObjectProvider<MeterRegistry> meters) {
        try {
            this.mode = IdentityResolutionMode.valueOf(mode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("identity.resolution.mode must be LEGACY, SHADOW or MAPPING");
        }
        this.resolver = resolver;
        this.meters = meters;
    }

    @PostConstruct
    void checkConfiguration() {
        if (mode != IdentityResolutionMode.LEGACY && resolver.getIfAvailable() == null) {
            throw new IllegalStateException("identity.resolution.mode=" + mode
                    + " needs the Identity mapping store (identity.flyway.enabled=true and a PostgreSQL database)");
        }
        log.info("Identity resolution mode: {}", mode);
    }

    public IdentityResolutionMode mode() {
        return mode;
    }

    /** Issuer and subject of the validated token of the current request, if there is one. */
    public Optional<ExternalIdentity> callerIdentity() {
        Jwt jwt = currentJwt();
        if (jwt == null || jwt.getIssuer() == null || jwt.getSubject() == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new ExternalIdentity(jwt.getIssuer().toString(), jwt.getSubject()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** True if the lookup is for the caller's own token email. */
    public boolean isCallerEmail(String email) {
        Jwt jwt = currentJwt();
        String own = jwt == null ? null : jwt.getClaimAsString("email");
        return own != null && email != null && own.trim().equalsIgnoreCase(email.trim());
    }

    /** Administrators and coordinators may look other users up by email or mobile after cutover. */
    public boolean callerMayBrowseDirectory() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return false;
        }
        for (GrantedAuthority a : auth.getAuthorities()) {
            if (DIRECTORY_ROLES.contains(a.getAuthority())) {
                return true;
            }
        }
        return false;
    }

    public Resolution resolve(ExternalIdentity identity) {
        return resolver.getObject().resolve(identity);
    }

    /** Records how the mapping result compares with the legacy answer. Carries no personal data. */
    public void recordShadow(String legacyUserId, Resolution r) {
        String outcome = switch (r.status()) {
            case RESOLVED -> legacyUserId == null ? "mapping_only" : legacyUserId.equals(r.userId()) ? "match" : "mismatch";
            case NOT_MAPPED -> "not_mapped";
            case REVOKED -> "revoked";
            case CONFLICT -> "conflict";
        };
        MeterRegistry registry = meters.getIfAvailable();
        if (registry != null) {
            registry.counter("identity.resolution.shadow", "outcome", outcome).increment();
        }
        if (outcome.equals("mismatch")) {
            log.warn("Identity mapping resolves to a different user than the email lookup: mapping user {}, legacy user {}",
                    r.userId(), legacyUserId);
        } else {
            log.info("Identity shadow resolution: {}", outcome);
        }
    }

    private static Jwt currentJwt() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth instanceof JwtAuthenticationToken t ? t.getToken() : null;
    }
}
