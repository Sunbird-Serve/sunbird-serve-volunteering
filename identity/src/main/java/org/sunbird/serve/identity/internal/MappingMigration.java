package org.sunbird.serve.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMappingAdmin;
import org.sunbird.serve.identity.api.IdentityMappingException;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.MappingActor;
import org.sunbird.serve.identity.internal.MigrationReport.Classification;
import org.sunbird.serve.identity.internal.MigrationReport.Item;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Controlled, repeatable migration of existing Users to IdentityMappings.
 *
 * <p>Dry run reads Keycloak, the registry and existing mappings and writes nothing.
 * Apply creates only mappings that a reviewer approved, and only while the approved facts still hold.
 * It never creates, changes or deletes a Keycloak account or a registry User, and it is safe to run again:
 * a pair that is already mapped is reported, not changed. Each pair is its own transaction, so an
 * interrupted run leaves complete mappings only and can simply be started again.
 */
public class MappingMigration {

    private static final Logger log = LoggerFactory.getLogger(MappingMigration.class);

    public enum Outcome {
        APPLIED, ALREADY_APPLIED, REJECTED_CHANGED, REJECTED_NOT_A_CANDIDATE, REJECTED_DISABLED,
        REJECTED_CONFLICT, REJECTED_DUPLICATE_APPROVAL, FAILED
    }

    private final KeycloakAccounts accounts;
    private final RegistryUsers registry;
    private final MappingReader reader;
    private final IdentityMappingAdmin admin;
    private final String issuer;

    /** @param admin null for a dry run */
    public MappingMigration(String issuer, KeycloakAccounts accounts, RegistryUsers registry, MappingReader reader,
                            IdentityMappingAdmin admin) {
        this.issuer = issuer;
        this.accounts = accounts;
        this.registry = registry;
        this.reader = reader;
        this.admin = admin;
    }

    public MigrationReport dryRun() {
        String runId = runId();
        return MigrationPlanner.plan(runId, "dry-run", issuer, accounts.listAll(), registry.listAll(), reader);
    }

    /** A blank approvals file for a reviewer: every candidate, none approved. */
    public static MigrationApprovals template(MigrationReport report) {
        List<MigrationApprovals.Approval> list = report.items().stream()
                .filter(i -> Classification.valueOf(i.classification()).isCandidate())
                .map(i -> new MigrationApprovals.Approval(i.keycloakId(), i.userId(), i.fingerprint(), false, false))
                .toList();
        return new MigrationApprovals(report.issuer(), "", list);
    }

    public MigrationReport apply(MigrationApprovals approvals) {
        if (admin == null) {
            throw new IllegalStateException("Apply needs write access to the mapping store");
        }
        if (approvals == null || !issuer.equals(approvals.issuer())) {
            throw new IllegalArgumentException("The approvals are for a different issuer");
        }
        if (approvals.approvedBy() == null || approvals.approvedBy().isBlank()) {
            throw new IllegalArgumentException("approvedBy is required");
        }
        String runId = runId();
        MappingActor actor = new MappingActor("migration:" + approvals.approvedBy().trim(), "Approved migration run " + runId);

        MigrationReport current = MigrationPlanner.plan(runId, "apply-check", issuer, accounts.listAll(), registry.listAll(), reader);
        Map<String, Item> byKeycloakId = current.items().stream().filter(i -> i.keycloakId() != null)
                .collect(Collectors.toMap(Item::keycloakId, i -> i, (a, b) -> a));

        List<Item> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MigrationApprovals.Approval a : approvals.approvals()) {
            if (!a.approved()) {
                continue;
            }
            if (!seen.add(a.keycloakId())) {
                results.add(result(Outcome.REJECTED_DUPLICATE_APPROVAL, a, null, "Approved more than once"));
                continue;
            }
            results.add(applyOne(a, byKeycloakId.get(a.keycloakId()), actor));
        }
        Map<String, Long> summary = new TreeMap<>();
        results.forEach(i -> summary.merge(i.classification(), 1L, Long::sum));
        return new MigrationReport(runId, "apply", issuer, java.time.Instant.now().toString(), summary, results);
    }

    private Item applyOne(MigrationApprovals.Approval a, Item now, MappingActor actor) {
        try {
            if (now == null) {
                return result(Outcome.REJECTED_CHANGED, a, null, "The account is no longer present");
            }
            Classification c = Classification.valueOf(now.classification());
            if (c == Classification.ALREADY_MAPPED && a.userId().equals(now.userId())) {
                return result(Outcome.ALREADY_APPLIED, a, now, null);
            }
            if (!c.isCandidate()) {
                return result(Outcome.REJECTED_NOT_A_CANDIDATE, a, now, "Now classified " + c);
            }
            if (!a.userId().equals(now.userId()) || !a.fingerprint().equals(now.fingerprint())) {
                return result(Outcome.REJECTED_CHANGED, a, now, "The account or the User changed after approval");
            }
            if (c == Classification.CANDIDATE_DISABLED_ACCOUNT && !a.allowDisabled()) {
                return result(Outcome.REJECTED_DISABLED, a, now, "The account is disabled and the approval does not allow that");
            }
            // Last look at the two records, right before the write
            Optional<KeycloakAccount> kc = accounts.findById(a.keycloakId());
            Optional<IdentityUser> user = registry.find(a.userId());
            if (kc.isEmpty() || user.isEmpty()
                    || !a.fingerprint().equals(MigrationPlanner.fingerprint(issuer, kc.get(), user.get()))) {
                return result(Outcome.REJECTED_CHANGED, a, now, "The account or the User changed just before applying");
            }
            admin.establish(new ExternalIdentity(issuer, a.keycloakId()), a.userId(), actor);
            return result(Outcome.APPLIED, a, now, null);
        } catch (IdentityMappingException e) {
            return result(e.getReason() == IdentityMappingException.Reason.CONCURRENT_CHANGE ? Outcome.FAILED : Outcome.REJECTED_CONFLICT,
                    a, now, e.getReason().name());
        } catch (RuntimeException e) {
            log.error("Migration of one approved pair failed: {}", e.getClass().getSimpleName());
            return result(Outcome.FAILED, a, now, e.getClass().getSimpleName());
        }
    }

    private static Item result(Outcome o, MigrationApprovals.Approval a, Item now, String note) {
        return new Item(o.name(), a.keycloakId(), a.userId(), now == null ? null : now.maskedEmail(), a.fingerprint(), List.of(), note);
    }

    private static String runId() {
        return java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss").withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }
}