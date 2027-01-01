package org.sunbird.serve.identity.internal;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Confirms that a canonical User exists in the registry. Uses the user snapshot first and falls back to a
 * direct registry read, because the snapshot can lag behind a just-created User. Positive answers are
 * remembered for a few minutes. A registry failure is not an answer and is thrown to the caller.
 */
public class UserExistence implements Predicate<String> {

    private static final long TTL_MS = 5 * 60 * 1000L;

    private final RcUserClient client;
    private final UserCache cache;
    private final Map<String, Long> confirmed = new ConcurrentHashMap<>();

    public UserExistence(RcUserClient client, UserCache cache) {
        this.client = client;
        this.cache = cache;
    }

    @Override
    public boolean test(String userId) {
        long now = System.currentTimeMillis();
        Long until = confirmed.get(userId);
        if (until != null && until > now) {
            return true;
        }
        boolean exists = cache.containsUserId(userId) || client.get(userId).isPresent();
        if (exists) {
            if (confirmed.size() > 10_000) {
                confirmed.clear();
            }
            confirmed.put(userId, now + TTL_MS);
        } else {
            confirmed.remove(userId);
        }
        return exists;
    }

    /** Forget a User, for example after it was deleted. */
    public void forget(String userId) {
        confirmed.remove(userId);
    }
}