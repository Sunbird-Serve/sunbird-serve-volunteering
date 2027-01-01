package org.sunbird.serve.identity.internal;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.sunbird.serve.identity.api.IdentityUser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * In-memory snapshot of all Users, indexed by email and mobile number.
 * Refreshes periodically from the registry to avoid fetching all Users on every login.
 *
 * Future: replace the ConcurrentHashMaps with a shared cache for horizontal scaling.
 */
public class UserCache implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(UserCache.class);

    private final RcUserClient client;

    // Only one refresh runs at a time; a request made during a refresh triggers one more run afterwards
    private final AtomicBoolean refreshing = new AtomicBoolean(false);
    private final AtomicBoolean rerunRequested = new AtomicBoolean(false);

    private volatile Map<String, IdentityUser> mobileIndex = new ConcurrentHashMap<>();
    private volatile Map<String, IdentityUser> emailIndex = new ConcurrentHashMap<>();
    private volatile List<IdentityUser> allUsers = Collections.emptyList();
    private volatile java.util.Set<String> userIds = java.util.Set.of();
    // True once at least one refresh from the registry has succeeded
    private volatile boolean loaded = false;
    // Emails of users created recently that a refresh may not contain yet (email -> created time)
    private final Map<String, Long> pendingEmails = new ConcurrentHashMap<>();
    private static final long PENDING_TTL_MS = 10 * 60 * 1000L;

    public UserCache(RcUserClient client) {
        this.client = client;
    }

    @Override
    public void afterPropertiesSet() {
        // Run the initial load in the background so the application starts quickly
        new Thread(() -> {
            try {
                Thread.sleep(5000); // wait 5s for the app to fully start
                refreshCache();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "identity-cache-init").start();
    }

    /**
     * Refreshes the snapshot on a schedule (user.cache.refresh-interval-ms, default 5 minutes).
     * If a refresh is already running, this call does not start a second one; it asks the running one
     * to go once more when it finishes, so a user created mid-refresh is still picked up.
     */
    @Scheduled(fixedDelayString = "${user.cache.refresh-interval-ms:300000}", initialDelay = 10000)
    public void refreshCache() {
        if (!refreshing.compareAndSet(false, true)) {
            rerunRequested.set(true);
            return;
        }
        try {
            do {
                rerunRequested.set(false);
                doRefresh();
            } while (rerunRequested.get());
        } finally {
            refreshing.set(false);
        }
    }

    private void doRefresh() {
        try {
            log.info("Refreshing user cache...");
            List<JsonNode> nodes = client.fetchAll();

            if (nodes == null || nodes.isEmpty()) {
                log.warn("No users returned from registry, keeping existing cache");
                return;
            }

            List<IdentityUser> users = new ArrayList<>(nodes.size());
            Map<String, IdentityUser> newMobileIndex = new ConcurrentHashMap<>();
            Map<String, IdentityUser> newEmailIndex = new ConcurrentHashMap<>();

            for (JsonNode node : nodes) {
                IdentityUser user = RcUserMapper.fromJson(node);
                if (user == null) {
                    continue;
                }
                users.add(user);
                if (user.contact() != null) {
                    String mobile = user.contact().mobile();
                    String email = user.contact().email();
                    if (mobile != null && !mobile.isBlank()) {
                        newMobileIndex.put(mobile, user);
                    }
                    if (email != null && !email.isBlank()) {
                        newEmailIndex.put(email.toLowerCase(), user);
                    }
                }
            }

            // Atomic swap
            this.mobileIndex = newMobileIndex;
            this.emailIndex = newEmailIndex;
            this.allUsers = Collections.unmodifiableList(users);
            this.userIds = users.stream().map(IdentityUser::userId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toUnmodifiableSet());
            this.loaded = true;

            // Pending emails are no longer needed once the refresh contains them (or they are old enough)
            long cutoff = System.currentTimeMillis() - PENDING_TTL_MS;
            pendingEmails.entrySet().removeIf(e -> e.getValue() < cutoff || newEmailIndex.containsKey(e.getKey()));

            log.info("User cache refreshed: {} users, {} mobile entries, {} email entries",
                    users.size(), newMobileIndex.size(), newEmailIndex.size());
        } catch (Exception e) {
            log.error("Failed to refresh user cache: {}", e.getMessage(), e);
            // Keep existing cache on failure
        }
    }

    public Optional<IdentityUser> getUserByMobile(String mobile) {
        if (mobile == null) return Optional.empty();
        return Optional.ofNullable(mobileIndex.get(mobile));
    }

    /** Case-insensitive lookup by email. */
    public Optional<IdentityUser> getUserByEmail(String email) {
        if (email == null) return Optional.empty();
        return Optional.ofNullable(emailIndex.get(email.toLowerCase()));
    }

    public List<IdentityUser> getAllUsers() {
        return allUsers;
    }

    /** True if the snapshot holds a User with this ID. A miss proves nothing: the snapshot can lag. */
    public boolean containsUserId(String userId) {
        return userId != null && userIds.contains(userId);
    }

    /** True once the cache has been filled from the registry at least once. Duplicate checks need that. */
    public boolean isLoaded() {
        return loaded;
    }

    /**
     * True if a user with this email is in the cache, or was created recently and
     * has not appeared in a refresh yet. Case-insensitive.
     */
    public boolean emailExists(String email) {
        if (email == null) return false;
        String key = email.trim().toLowerCase();
        return emailIndex.containsKey(key) || pendingEmails.containsKey(key);
    }

    /** Remember an email right after a user is created, so a second request for it is rejected before the next refresh. */
    public void registerEmail(String email) {
        if (email == null || email.isBlank()) return;
        pendingEmails.put(email.trim().toLowerCase(), System.currentTimeMillis());
    }

    /** Remove a user from the cache right away (used after delete) so the email can be reused. */
    public void evict(String userId, String email) {
        if (userId != null) {
            emailIndex.values().removeIf(u -> userId.equals(u.userId()));
            mobileIndex.values().removeIf(u -> userId.equals(u.userId()));
            this.allUsers = allUsers.stream()
                    .filter(u -> !userId.equals(u.userId()))
                    .collect(Collectors.toUnmodifiableList());
        }
        if (email != null) {
            pendingEmails.remove(email.trim().toLowerCase());
        }
    }

    /** Schedule a cache refresh in the background (non-blocking). */
    public void invalidate() {
        new Thread(this::refreshCache, "identity-cache-invalidate").start();
    }
}
