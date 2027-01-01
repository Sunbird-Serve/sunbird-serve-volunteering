package com.sunbird.serve.volunteering.usermanagement.identity;

import com.sunbird.serve.volunteering.models.response.UserProfileResponse.UserProfile;
import com.sunbird.serve.volunteering.usermanagement.repositories.VolunteerManagementRepository;
import com.sunbird.serve.volunteering.usermanagement.services.RcService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.sunbird.serve.identity.api.IdentityDeletionRefusedException;
import org.sunbird.serve.identity.api.UserDeletionParticipant;

import java.util.List;

/**
 * Volunteering's part in deleting a User. Identity does not know about volunteering data, so this hook
 * refuses the deletion when the User has volunteering hours (they would point at nobody) and
 * removes the User's profiles otherwise.
 */
@Component
@Slf4j
public class VolunteeringUserDeletionParticipant implements UserDeletionParticipant {

    private final VolunteerManagementRepository volunteerManagementRepository;
    private final RcService rcService;

    public VolunteeringUserDeletionParticipant(VolunteerManagementRepository volunteerManagementRepository,
                                               RcService rcService) {
        this.volunteerManagementRepository = volunteerManagementRepository;
        this.rcService = rcService;
    }

    @Override
    public void beforeDelete(String userId) {
        if (volunteerManagementRepository.existsByUserId(userId)) {
            throw new IdentityDeletionRefusedException("User '" + userId
                    + "' has volunteering hours and cannot be deleted. Set the user to Inactive instead.");
        }
        List<UserProfile> profiles = rcService.getUserProfiles(userId);
        if (profiles != null) {
            for (UserProfile profile : profiles) {
                if (userId.equals(profile.getUserId()) && profile.getOsid() != null) {
                    rcService.deleteUserProfile(profile.getOsid());
                    log.info("Deleted profile {} of user {}", profile.getOsid(), userId);
                }
            }
        }
    }
}
