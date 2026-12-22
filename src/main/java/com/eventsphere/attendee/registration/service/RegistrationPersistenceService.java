package com.eventsphere.attendee.registration.service;

import com.eventsphere.attendee.registration.dto.RegistrationRequest;
import com.eventsphere.attendee.registration.dto.RegistrationResponse;
import com.eventsphere.identity.entity.AttendeeProfile;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.AttendeeProfileRepository;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.identity.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class RegistrationPersistenceService {

    private final UserRepository userRepository;
    private final AttendeeProfileRepository profileRepository;
    private final TenantRepository tenantRepository;

    public RegistrationPersistenceService(UserRepository userRepository,
                                          AttendeeProfileRepository profileRepository,
                                          TenantRepository tenantRepository) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.tenantRepository = tenantRepository;
    }

    @Transactional
    public RegistrationResponse saveProfile(UUID userId, RegistrationRequest request,
                                             String uploadedIdCardUrl, String existingIdCardUrl) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        AttendeeProfile profile = profileRepository.findByUserId(userId)
                .orElseGet(() -> {
                    AttendeeProfile newProfile = new AttendeeProfile();
                    newProfile.setUser(user);
                    return newProfile;
                });

        profile.setAddress(request.address());
        profile.setStudent(request.student());
        if (request.student()) {
            tenantRepository.findById(request.tenantId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Tenant (university) not found: " + request.tenantId()));
            profile.setFaculty(request.faculty());
            profile.setBatchYear(request.batchYear());
            profile.setUniversityEmail(request.universityEmail());
            profile.setIdCardUrl(uploadedIdCardUrl != null ? uploadedIdCardUrl : existingIdCardUrl);
        } else {
            profile.setFaculty(null);
            profile.setBatchYear(null);
            profile.setUniversityEmail(null);
            profile.setIdCardUrl(null);
        }

        AttendeeProfile saved = profileRepository.save(profile);
        return new RegistrationResponse(
                saved.getId(),
                userId,
                saved.isStudent(),
                saved.getAddress(),
                saved.getFaculty(),
                saved.getBatchYear(),
                saved.getUniversityEmail(),
                saved.getIdCardUrl(),
                saved.isStudent()
                        ? "Student profile completed successfully"
                        : "Attendee profile completed successfully"
        );
    }
}
