package org.sunbird.serve.identity.internal;

/** Told after a User was deleted from the registry. Internal to the module. */
public interface UserDeletionListener {

    void afterUserDeleted(String userId);
}