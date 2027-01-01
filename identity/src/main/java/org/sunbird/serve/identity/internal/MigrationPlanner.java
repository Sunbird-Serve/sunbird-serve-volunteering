package org.sunbird.serve.identity.internal;

import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMapping;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.MappingStatus;
import org.sunbird.serve.identity.internal.MigrationReport.Classification;
import org.sunbird.serve.identity.internal.MigrationReport.Item;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Decides, for every Keycloak account and every canonical User, whether a mapping is a candidate.
 * Reads only. Email finds candidates; it never proves that the account owner is the User.
 *
 * <p>Evidence that exists today: the shared email, Keycloak's emailVerified flag, whether the account is
 * enabled, and whether the account was created before the User. Neither the registry record nor Keycloak
 * stores the other system's identifier, so none of this establishes ownership. Every candidate therefore
 * needs an explicit approval.
 */
public final class MigrationPlanner {

    private MigrationPlanner() {
    }

    public static MigrationReport plan(String runId, String mode, String issuer, List<KeycloakAccount> accounts,
                                       List<IdentityUser> users, MappingReader mappings) {
        Map<String, List<KeycloakAccount>> kcByEmail = accounts.stream().filter(a -> email(a.email()) != null)
                .collect(Collectors.groupingBy(a -> email(a.email())));
        Map<String, List<IdentityUser>> rcByEmail = users.stream().filter(u -> email(emailOf(u)) != null)
                .collect(Collectors.groupingBy(u -> email(emailOf(u))));
        Map<String, IdentityUser> rcById = new LinkedHashMap<>();
        users.stream().filter(u -> u.userId() != null).forEach(u -> rcById.putIfAbsent(u.userId(), u));

        List<Item> items = new ArrayList<>();
        Set<String> reportedUsers = new HashSet<>();

        List<KeycloakAccount> sorted = accounts.stream().sorted(Comparator.comparing(a -> String.valueOf(a.id()))).toList();
        for (KeycloakAccount kc : sorted) {
            String email = email(kc.email());
            if (kc.id() == null || email == null) {
                items.add(item(Classification.INVALID_RECORD, kc.id(), null, kc.email(), null, List.of(), "Keycloak account without id or email"));
                continue;
            }
            ExternalIdentity identity = new ExternalIdentity(issuer, kc.id());
            Optional<IdentityMapping> mapped = mappings.find(identity);
            List<IdentityUser> matches = rcByEmail.getOrDefault(email, List.of());
            IdentityUser match = matches.size() == 1 ? matches.get(0) : null;

            if (mapped.isPresent()) {
                IdentityMapping m = mapped.get();
                reportedUsers.add(m.userId());
                if (m.status() == MappingStatus.REVOKED) {
                    items.add(item(Classification.CONFLICT_REVOKED_MAPPING, kc.id(), m.userId(), email, null, List.of(), "Mapping was revoked; needs an explicit replacement"));
                } else if (match != null && !m.userId().equals(match.userId())) {
                    items.add(item(Classification.CONFLICT_IDENTITY_MAPPED_TO_OTHER_USER, kc.id(), m.userId(), email, null,
                            List.of("email-matches-a-different-user"), "Existing mapping differs from the email match"));
                } else {
                    items.add(item(Classification.ALREADY_MAPPED, kc.id(), m.userId(), email, null, List.of(), null));
                }
                continue;
            }
            if (kcByEmail.get(email).size() > 1) {
                items.add(item(Classification.DUPLICATE_EMAIL_KEYCLOAK, kc.id(), null, email, null, List.of(), "Several Keycloak accounts share this email"));
                continue;
            }
            if (matches.isEmpty()) {
                items.add(item(Classification.KEYCLOAK_WITHOUT_USER, kc.id(), null, email, null, List.of(), null));
                continue;
            }
            if (matches.size() > 1) {
                matches.forEach(u -> reportedUsers.add(u.userId()));
                items.add(item(Classification.DUPLICATE_EMAIL_REGISTRY, kc.id(), null, email, null, List.of(), "Several registry Users share this email"));
                continue;
            }
            reportedUsers.add(match.userId());
            Optional<IdentityMapping> other = match.userId() == null ? Optional.empty() : mappings.findActiveForUser(match.userId());
            if (other.isPresent()) {
                items.add(item(Classification.CONFLICT_USER_HAS_OTHER_IDENTITY, kc.id(), match.userId(), email, null, List.of(), "The User already has a different active identity"));
                continue;
            }
            List<String> evidence = evidence(kc, match);
            Classification c = !kc.enabled() ? Classification.CANDIDATE_DISABLED_ACCOUNT
                    : kc.emailVerified() ? Classification.CANDIDATE_VERIFIED_EMAIL : Classification.CANDIDATE_UNVERIFIED_EMAIL;
            items.add(item(c, kc.id(), match.userId(), email, fingerprint(issuer, kc, match), evidence,
                    "Email match only. Requires explicit approval."));
        }

        for (IdentityUser u : users) {
            String email = email(emailOf(u));
            if (u.userId() == null || email == null) {
                items.add(item(Classification.INVALID_RECORD, null, u.userId(), emailOf(u), null, List.of(), "Registry User without id or email"));
            } else if (!kcByEmail.containsKey(email) && !reportedUsers.contains(u.userId())) {
                Optional<IdentityMapping> active = mappings.findActiveForUser(u.userId());
                if (active.isPresent()) {
                    items.add(item(Classification.ALREADY_MAPPED, active.get().identity().subject(), u.userId(), email, null, List.of(), "Mapped; the Keycloak email has changed"));
                } else {
                    items.add(item(Classification.USER_WITHOUT_KEYCLOAK, null, u.userId(), email, null, List.of(), null));
                }
            }
        }

        Map<String, Long> summary = new TreeMap<>();
        items.forEach(i -> summary.merge(i.classification(), 1L, Long::sum));
        return new MigrationReport(runId, mode, issuer, Instant.now().toString(), summary, items);
    }

    /** What a reviewer can rely on. It is deliberately honest about what it is not. */
    static List<String> evidence(KeycloakAccount kc, IdentityUser user) {
        List<String> e = new ArrayList<>();
        e.add("email-match(unique on both sides)");
        e.add("keycloak-email-verified=" + kc.emailVerified());
        e.add("keycloak-enabled=" + kc.enabled());
        e.add("keycloak-username-equals-email=" + (kc.username() != null && kc.username().equalsIgnoreCase(kc.email())));
        Object created = user.attributes().get("osCreatedAt");
        if (kc.createdTimestamp() != null && created != null) {
            try {
                e.add("keycloak-account-created-" + (Instant.ofEpochMilli(kc.createdTimestamp()).isBefore(Instant.parse(created.toString()))
                        ? "before" : "after") + "-registry-user");
            } catch (RuntimeException ignored) {
                // unparsable timestamp: no evidence
            }
        }
        e.add("no-stored-link(registry and keycloak hold no reference to each other)");
        return e;
    }

    /** Changes when anything that was approved changes: the pair, the email, or the account state. */
    public static String fingerprint(String issuer, KeycloakAccount kc, IdentityUser user) {
        String raw = String.join("|", issuer, kc.id(), String.valueOf(user.userId()), String.valueOf(email(kc.email())),
                String.valueOf(email(emailOf(user))), String.valueOf(kc.emailVerified()), String.valueOf(kc.enabled()));
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String emailOf(IdentityUser u) {
        return u.contact() == null ? null : u.contact().email();
    }

    static String email(String raw) {
        if (raw == null) {
            return null;
        }
        String e = raw.trim().toLowerCase(Locale.ROOT);
        return e.isEmpty() || !e.contains("@") ? null : e;
    }

    static String mask(String raw) {
        String e = email(raw);
        if (e == null) {
            return raw == null ? null : "***";
        }
        int at = e.indexOf('@');
        return e.charAt(0) + "***" + e.substring(at);
    }

    private static Item item(Classification c, String kcId, String userId, String email, String fingerprint,
                             List<String> evidence, String note) {
        return new Item(c.name(), kcId, userId, mask(email), fingerprint, evidence, note);
    }
}