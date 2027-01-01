package org.sunbird.serve.identity.internal;

import java.util.List;
import java.util.Map;

/**
 * Result of a dry run or an apply run. Contains ids and masked emails only, never full emails or names.
 * Reports still describe real people's accounts: keep them out of Git and delete them when the migration is done.
 */
public record MigrationReport(String runId, String mode, String issuer, String generatedAt,
                              Map<String, Long> summary, List<Item> items) {

    /** One line of the report. {@code classification} is a {@link Classification} name or an apply outcome. */
    public record Item(String classification, String keycloakId, String userId, String maskedEmail,
                       String fingerprint, List<String> evidence, String note) {
    }

    public enum Classification {
        /** One Keycloak account and one canonical User share the email; the account is enabled and Keycloak verified the email. */
        CANDIDATE_VERIFIED_EMAIL(true),
        /** Same, but Keycloak has not verified the email. */
        CANDIDATE_UNVERIFIED_EMAIL(true),
        /** Same, but the account is disabled. Needs an explicit allowance. */
        CANDIDATE_DISABLED_ACCOUNT(true),
        ALREADY_MAPPED(false),
        CONFLICT_IDENTITY_MAPPED_TO_OTHER_USER(false),
        CONFLICT_USER_HAS_OTHER_IDENTITY(false),
        CONFLICT_REVOKED_MAPPING(false),
        DUPLICATE_EMAIL_KEYCLOAK(false),
        DUPLICATE_EMAIL_REGISTRY(false),
        KEYCLOAK_WITHOUT_USER(false),
        USER_WITHOUT_KEYCLOAK(false),
        INVALID_RECORD(false);

        private final boolean candidate;

        Classification(boolean candidate) {
            this.candidate = candidate;
        }

        public boolean isCandidate() {
            return candidate;
        }
    }
}