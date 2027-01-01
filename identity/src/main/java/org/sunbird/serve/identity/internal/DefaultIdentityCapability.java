package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sunbird.serve.identity.api.AccountProvisioner;
import org.sunbird.serve.identity.api.AccountSpec;
import org.sunbird.serve.identity.api.ContactDetails;
import org.sunbird.serve.identity.api.CreatedUser;
import org.sunbird.serve.identity.api.HostAttributePolicy;
import org.sunbird.serve.identity.api.IdentityCapability;
import org.sunbird.serve.identity.api.IdentityConflictException;
import org.sunbird.serve.identity.api.IdentityOperationException;
import org.sunbird.serve.identity.api.IdentityUnavailableException;
import org.sunbird.serve.identity.api.IdentityUser;
import org.sunbird.serve.identity.api.UserDeletionParticipant;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Default {@link IdentityCapability}: Users live in Serve RC, accounts in Keycloak. */
public class DefaultIdentityCapability implements IdentityCapability {

    private static final Logger log = LoggerFactory.getLogger(DefaultIdentityCapability.class);

    // Serialises create/update calls for the same email within this instance
    private static final int LOCK_STRIPES = 64;
    private final Object[] keyLocks = new Object[LOCK_STRIPES];

    private final RcUserClient client;
    private final UserCache cache;
    private final AccountProvisioner accounts;
    private final List<UserDeletionParticipant> deletionParticipants;
    private final Set<String> writableAttributes;
    private final UserDeletionListener deletionListener;

    public DefaultIdentityCapability(RcUserClient client, UserCache cache, AccountProvisioner accounts,
                                     List<UserDeletionParticipant> deletionParticipants, HostAttributePolicy attributePolicy) {
        this(client, cache, accounts, deletionParticipants, attributePolicy, null);
    }

    public DefaultIdentityCapability(RcUserClient client, UserCache cache, AccountProvisioner accounts,
                                     List<UserDeletionParticipant> deletionParticipants, HostAttributePolicy attributePolicy,
                                     UserDeletionListener deletionListener) {
        this.deletionListener = deletionListener;
        this.writableAttributes = attributePolicy == null ? Set.of() : Set.copyOf(attributePolicy.writableKeys());
        this.client = client;
        this.cache = cache;
        this.accounts = accounts;
        this.deletionParticipants = List.copyOf(deletionParticipants);
        for (int i = 0; i < LOCK_STRIPES; i++) {
            keyLocks[i] = new Object();
        }
    }

    private Object lockFor(String key) {
        return keyLocks[(key.hashCode() & 0x7fffffff) % LOCK_STRIPES];
    }

    @Override
    public Optional<IdentityUser> findById(String userId) {
        return client.get(userId).map(RcUserMapper::fromJson);
    }

    @Override
    public Optional<IdentityUser> findByEmail(String email) {
        return cache.getUserByEmail(email);
    }

    @Override
    public Optional<IdentityUser> findByMobile(String mobile) {
        return cache.getUserByMobile(mobile);
    }

    @Override
    public List<IdentityUser> listUsers() {
        return cache.getAllUsers();
    }

    @Override
    public CreatedUser createUser(IdentityUser user, AccountSpec account) {
        checkAttributes(user);
        String email = normalizedEmail(user);
        if (email == null) {
            return doCreate(user, account);
        }
        ensureCacheLoaded();
        synchronized (lockFor(email)) {
            assertEmailAvailable(email, null);
            return doCreate(withEmail(user, email), account);
        }
    }

    private CreatedUser doCreate(IdentityUser user, AccountSpec account) {
        String accountId = null;
        if (account != null) {
            // The email is the account's user name; it is required
            String email = user.contact() == null ? null : user.contact().email();
            accountId = accounts.createAccount(email, account);
            if (account.afterAccountCreated() != null) {
                try {
                    account.afterAccountCreated().accept(accountId);
                } catch (RuntimeException e) {
                    accounts.deleteAccount(accountId);
                    throw e;
                }
            }
        }
        String userId;
        try {
            userId = client.create(RcUserMapper.toJson(user));
        } catch (RuntimeException e) {
            if (accountId != null) {
                // avoid an orphaned account
                accounts.deleteAccount(accountId);
            }
            throw e;
        }
        String email = user.contact() == null ? null : user.contact().email();
        // Remember the email right away so a second request for it is rejected, then refresh the cache
        cache.registerEmail(email);
        cache.invalidate();
        log.info("Created user {}", userId);
        return new CreatedUser(userId, accountId);
    }

    @Override
    public void updateUser(String userId, IdentityUser patch) {
        checkAttributes(patch);
        String email = normalizedEmail(patch);
        if (email == null) {
            doUpdate(userId, patch, null);
            return;
        }
        ensureCacheLoaded();
        synchronized (lockFor(email)) {
            assertEmailAvailable(email, userId);
            doUpdate(userId, withEmail(patch, email), email);
        }
    }

    private void doUpdate(String userId, IdentityUser patch, String email) {
        client.update(userId, RcUserMapper.toJson(patch));
        if (email != null) {
            // the email may have changed, so keep it reserved and refresh the cache
            cache.registerEmail(email);
            cache.invalidate();
        }
    }

    @Override
    public boolean deleteUser(String userId) {
        Optional<JsonNode> existing = client.get(userId);
        if (existing.isEmpty()) {
            return false;
        }
        for (UserDeletionParticipant participant : deletionParticipants) {
            participant.beforeDelete(userId);
        }
        client.delete(userId);
        IdentityUser user = RcUserMapper.fromJson(existing.get());
        String email = user != null && user.contact() != null ? user.contact().email() : null;
        cache.evict(userId, email);
        cache.invalidate();
        if (deletionListener != null) {
            deletionListener.afterUserDeleted(userId);
        }
        log.info("Deleted user {}", userId);
        return true;
    }

    /** Only keys the host declared may be written, and never registry-managed (os*) keys. */
    private void checkAttributes(IdentityUser user) {
        if (user == null) {
            return;
        }
        for (String key : user.attributes().keySet()) {
            if (key.startsWith("os") || !writableAttributes.contains(key)) {
                throw new IdentityOperationException(400, "Attribute not allowed: " + key, null);
            }
        }
    }

    /** Trimmed, lower-cased email of the user, or null if there is none. */
    private static String normalizedEmail(IdentityUser user) {
        if (user == null || user.contact() == null || user.contact().email() == null) {
            return null;
        }
        String email = user.contact().email().trim().toLowerCase();
        return email.isEmpty() ? null : email;
    }

    private static IdentityUser withEmail(IdentityUser user, String email) {
        ContactDetails c = user.contact();
        ContactDetails changed = new ContactDetails(email, c.mobile(), c.address(), c.additionalProperties());
        return new IdentityUser(user.userId(), user.person(), changed, user.attributes());
    }

    /** Duplicate checks read the cache, so it must have loaded at least once. */
    private void ensureCacheLoaded() {
        if (!cache.isLoaded()) {
            cache.refreshCache();
            if (!cache.isLoaded()) {
                throw new IdentityUnavailableException("The user directory is not ready yet. Please retry in a few seconds.");
            }
        }
    }

    /** exceptUserId is the user being updated (their own email is not a conflict); null when creating. */
    private void assertEmailAvailable(String email, String exceptUserId) {
        Optional<IdentityUser> existing = cache.getUserByEmail(email);
        if (existing.isPresent()) {
            if (exceptUserId == null || !exceptUserId.equals(existing.get().userId())) {
                throw new IdentityConflictException("A user with email '" + email + "' already exists");
            }
        } else if (cache.emailExists(email)) {
            // created moments ago and not in the cache snapshot yet
            throw new IdentityConflictException("A user with email '" + email + "' already exists");
        }
    }
}
