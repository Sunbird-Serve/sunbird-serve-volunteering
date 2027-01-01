package com.sunbird.serve.volunteering.usermanagement.identity;

/**
 * How Volunteering resolves the calling user, set with {@code identity.resolution.mode}.
 * The default is LEGACY, so nothing changes until the mode is set explicitly.
 */
public enum IdentityResolutionMode {

    /** Existing behaviour: callers look themselves up by email. {@code GET /user/me} is not available. */
    LEGACY,

    /**
     * Existing behaviour, plus a comparison with the mapping result whenever a caller looks up their own email.
     * Counts match, mismatch, not-mapped, revoked and conflict outcomes. Used to check migration coverage
     * before cutover. The answer returned to the caller is still the legacy one.
     */
    SHADOW,

    /**
     * Cutover. The caller is identified only by issuer and subject of the validated token, through an active
     * mapping. A lookup of the caller's own email uses the mapping, never the email. Looking up other users by
     * email or mobile is a directory lookup, open to administrator and coordinator roles only.
     */
    MAPPING
}
