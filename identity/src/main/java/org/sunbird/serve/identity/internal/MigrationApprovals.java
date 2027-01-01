package org.sunbird.serve.identity.internal;

import java.util.List;

/**
 * The approved pairs, written by a reviewer. Apply mode reads nothing else, so there is no "approve all".
 * The fingerprint ties an approval to exactly what was reviewed: if the email, the pair or the account state
 * changes afterwards, the approval no longer matches and is rejected.
 */
public record MigrationApprovals(String issuer, String approvedBy, List<Approval> approvals) {

    public record Approval(String keycloakId, String userId, String fingerprint, boolean approved, boolean allowDisabled) {
    }
}