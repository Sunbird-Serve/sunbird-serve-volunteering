package org.sunbird.serve.identity.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sunbird.serve.identity.api.ExternalIdentity;
import org.sunbird.serve.identity.api.IdentityMapping;
import org.sunbird.serve.identity.api.IdentityMappingAdmin;
import org.sunbird.serve.identity.api.IdentityMappingException;
import org.sunbird.serve.identity.api.IdentityMappingException.Reason;
import org.sunbird.serve.identity.api.MappingActor;
import org.sunbird.serve.identity.api.MappingChange;
import org.sunbird.serve.identity.api.MappingEvent;
import org.sunbird.serve.identity.api.MappingEventType;
import org.sunbird.serve.identity.api.MappingOutcome;
import org.sunbird.serve.identity.api.MappingStatus;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * PostgreSQL store of identity mappings, in the module-owned {@code identity} schema.
 * The database enforces uniqueness, valid state changes and the audit trail (see V2__identity_mapping.sql);
 * this class decides which changes to attempt and reports refusals as {@link IdentityMappingException}.
 */
public class JdbcIdentityMappingStore implements IdentityMappingAdmin, MappingReader {

    private static final Logger log = LoggerFactory.getLogger(JdbcIdentityMappingStore.class);

    private static final String COLUMNS = "id, issuer, subject, user_id, status, created_at, updated_at, revoked_at";

    private static final RowMapper<IdentityMapping> MAPPING = (rs, i) -> new IdentityMapping(
            rs.getObject("id", UUID.class),
            new ExternalIdentity(rs.getString("issuer"), rs.getString("subject")),
            rs.getString("user_id"),
            MappingStatus.valueOf(rs.getString("status")),
            instant(rs.getTimestamp("created_at")),
            instant(rs.getTimestamp("updated_at")),
            instant(rs.getTimestamp("revoked_at")));

    private static final RowMapper<MappingEvent> EVENT = (rs, i) -> new MappingEvent(
            rs.getLong("id"),
            rs.getObject("mapping_id", UUID.class),
            MappingEventType.valueOf(rs.getString("event_type")),
            new ExternalIdentity(rs.getString("issuer"), rs.getString("subject")),
            rs.getString("previous_user_id"),
            rs.getString("user_id"),
            rs.getString("actor"),
            rs.getString("reason"),
            instant(rs.getTimestamp("occurred_at")));

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Predicate<String> userExists;

    public JdbcIdentityMappingStore(DataSource dataSource, Predicate<String> userExists) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.userExists = userExists;
    }

    // ---- reads ----

    @Override
    public Optional<IdentityMapping> find(ExternalIdentity identity) {
        return first(jdbc.query("SELECT " + COLUMNS + " FROM identity.identity_mapping WHERE issuer = ? AND subject = ?",
                MAPPING, identity.issuer(), identity.subject()));
    }

    @Override
    public Optional<IdentityMapping> findActiveForUser(String userId) {
        return first(jdbc.query("SELECT " + COLUMNS + " FROM identity.identity_mapping WHERE user_id = ? AND status = 'ACTIVE'",
                MAPPING, userId));
    }

    @Override
    public List<MappingEvent> history(ExternalIdentity identity) {
        return jdbc.query("SELECT * FROM identity.identity_mapping_event WHERE issuer = ? AND subject = ? ORDER BY id",
                EVENT, identity.issuer(), identity.subject());
    }

    @Override
    public List<MappingEvent> historyForUser(String userId) {
        return jdbc.query("SELECT * FROM identity.identity_mapping_event WHERE user_id = ? OR previous_user_id = ? ORDER BY id",
                EVENT, userId, userId);
    }

    // ---- writes ----

    @Override
    public MappingChange establish(ExternalIdentity identity, String userId, MappingActor actor) {
        requireUser(userId);
        try {
            return tx.execute(status -> {
                declare(actor);
                Optional<IdentityMapping> existing = lock(identity);
                if (existing.isPresent()) {
                    IdentityMapping m = existing.get();
                    if (m.status() == MappingStatus.REVOKED) {
                        throw new IdentityMappingException(Reason.IDENTITY_REVOKED,
                                "This identity was mapped before and revoked. Use an explicit replacement.");
                    }
                    if (m.userId().equals(userId)) {
                        return new MappingChange(MappingOutcome.ALREADY_ESTABLISHED, m);
                    }
                    throw new IdentityMappingException(Reason.IDENTITY_MAPPED_TO_OTHER_USER,
                            "This identity is already mapped to a different user.");
                }
                Optional<IdentityMapping> active = findActiveForUser(userId);
                if (active.isPresent()) {
                    if (active.get().identity().equals(identity)) {
                        // a concurrent request for the same mapping committed first
                        return new MappingChange(MappingOutcome.ALREADY_ESTABLISHED, active.get());
                    }
                    throw new IdentityMappingException(Reason.USER_HAS_ACTIVE_IDENTITY,
                            "The user already has an active authenticated identity.");
                }
                return new MappingChange(MappingOutcome.CREATED, insert(identity, userId));
            });
        } catch (DuplicateKeyException e) {
            return afterRace(identity, userId, e);
        } catch (ConcurrencyFailureException e) {
            throw new IdentityMappingException(Reason.CONCURRENT_CHANGE, "A concurrent change was in progress. Retry.");
        }
    }

    @Override
    public MappingChange revoke(ExternalIdentity identity, MappingActor actor) {
        try {
            return tx.execute(status -> {
                declare(actor);
                IdentityMapping m = lock(identity).orElseThrow(() ->
                        new IdentityMappingException(Reason.NOT_FOUND, "No mapping exists for this identity."));
                if (m.status() == MappingStatus.REVOKED) {
                    return new MappingChange(MappingOutcome.ALREADY_REVOKED, m);
                }
                jdbc.update("UPDATE identity.identity_mapping SET status = 'REVOKED' WHERE id = ?", m.id());
                return new MappingChange(MappingOutcome.REVOKED, reread(m.id()));
            });
        } catch (ConcurrencyFailureException e) {
            throw new IdentityMappingException(Reason.CONCURRENT_CHANGE, "A concurrent change was in progress. Retry.");
        }
    }

    @Override
    public MappingChange replace(String userId, ExternalIdentity newIdentity, MappingActor actor) {
        requireUser(userId);
        try {
            return tx.execute(status -> {
                declare(actor);
                Optional<IdentityMapping> current = first(jdbc.query("SELECT " + COLUMNS
                        + " FROM identity.identity_mapping WHERE user_id = ? AND status = 'ACTIVE' FOR UPDATE", MAPPING, userId));
                Optional<IdentityMapping> target = lock(newIdentity);

                if (target.isPresent() && target.get().status() == MappingStatus.ACTIVE) {
                    if (target.get().userId().equals(userId)) {
                        return new MappingChange(MappingOutcome.ALREADY_ESTABLISHED, target.get());
                    }
                    throw new IdentityMappingException(Reason.IDENTITY_MAPPED_TO_OTHER_USER,
                            "This identity is actively mapped to a different user. Revoke that mapping first.");
                }
                if (current.isPresent()) {
                    jdbc.update("UPDATE identity.identity_mapping SET status = 'REVOKED' WHERE id = ?", current.get().id());
                }
                if (target.isPresent()) {
                    jdbc.update("UPDATE identity.identity_mapping SET status = 'ACTIVE', user_id = ? WHERE id = ?",
                            userId, target.get().id());
                    return new MappingChange(MappingOutcome.REPLACED, reread(target.get().id()));
                }
                return new MappingChange(MappingOutcome.REPLACED, insert(newIdentity, userId));
            });
        } catch (DuplicateKeyException | ConcurrencyFailureException e) {
            throw new IdentityMappingException(Reason.CONCURRENT_CHANGE, "A concurrent change won. Re-read and decide again.");
        }
    }

    /** Used when a User is deleted from the registry: its active mapping must stop resolving. */
    public void revokeActiveForUser(String userId, MappingActor actor) {
        tx.executeWithoutResult(status -> {
            declare(actor);
            first(jdbc.query("SELECT " + COLUMNS
                    + " FROM identity.identity_mapping WHERE user_id = ? AND status = 'ACTIVE' FOR UPDATE", MAPPING, userId))
                    .ifPresent(m -> jdbc.update("UPDATE identity.identity_mapping SET status = 'REVOKED' WHERE id = ?", m.id()));
        });
    }

    // ---- helpers ----

    private void requireUser(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId is required");
        }
        if (!userExists.test(userId)) {
            throw new IdentityMappingException(Reason.USER_NOT_FOUND, "The user does not exist in the registry.");
        }
    }

    /** Transaction-local actor and reason, read by the audit trigger. */
    private void declare(MappingActor actor) {
        jdbc.queryForList("SELECT set_config('identity.actor', ?, true), set_config('identity.reason', ?, true)",
                actor.actor(), actor.reason());
    }

    private Optional<IdentityMapping> lock(ExternalIdentity identity) {
        return first(jdbc.query("SELECT " + COLUMNS + " FROM identity.identity_mapping WHERE issuer = ? AND subject = ? FOR UPDATE",
                MAPPING, identity.issuer(), identity.subject()));
    }

    private IdentityMapping insert(ExternalIdentity identity, String userId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO identity.identity_mapping (id, issuer, subject, user_id, status) VALUES (?, ?, ?, ?, 'ACTIVE')",
                id, identity.issuer(), identity.subject(), userId);
        return reread(id);
    }

    private IdentityMapping reread(UUID id) {
        return jdbc.queryForObject("SELECT " + COLUMNS + " FROM identity.identity_mapping WHERE id = ?", MAPPING, id);
    }

    /** A unique constraint fired: decide from the committed data which rule it was. */
    private MappingChange afterRace(ExternalIdentity identity, String userId, DuplicateKeyException cause) {
        Optional<IdentityMapping> now = find(identity);
        if (now.isPresent()) {
            IdentityMapping m = now.get();
            if (m.status() == MappingStatus.ACTIVE && m.userId().equals(userId)) {
                return new MappingChange(MappingOutcome.ALREADY_ESTABLISHED, m);
            }
            if (m.status() == MappingStatus.ACTIVE) {
                throw new IdentityMappingException(Reason.IDENTITY_MAPPED_TO_OTHER_USER,
                        "This identity is already mapped to a different user.");
            }
            throw new IdentityMappingException(Reason.IDENTITY_REVOKED,
                    "This identity was mapped before and revoked. Use an explicit replacement.");
        }
        if (findActiveForUser(userId).isPresent()) {
            throw new IdentityMappingException(Reason.USER_HAS_ACTIVE_IDENTITY,
                    "The user already has an active authenticated identity.");
        }
        log.warn("Unexpected unique violation while establishing a mapping: {}", cause.getMostSpecificCause().getClass().getSimpleName());
        throw new IdentityMappingException(Reason.CONCURRENT_CHANGE, "A concurrent change won. Retry.");
    }

    private static <T> Optional<T> first(List<T> list) {
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}