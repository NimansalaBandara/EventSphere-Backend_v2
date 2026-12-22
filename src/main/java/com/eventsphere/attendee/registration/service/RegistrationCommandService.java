package com.eventsphere.attendee.registration.service;

import com.eventsphere.attendee.registration.dto.RegistrationRequest;
import com.eventsphere.attendee.registration.dto.RegistrationResponse;
import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.identity.entity.AttendeeProfile;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.repository.AttendeeProfileRepository;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.integration.cloudinary.CloudinaryService;
import com.eventsphere.identity.service.EmailDomainValidator;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

/**
 * Handles the two-tier attendee registration flow.
 * <ol>
 *   <li><b>Outside Attendee</b> — minimal profile, no domain validation.</li>
 *   <li><b>University Student</b> — email validated against tenant domain,
 *       University ID photo uploaded to Cloudinary.</li>
 * </ol>
 */
@Service
public class RegistrationCommandService {

    private final UserRepository userRepository;
    private final AttendeeProfileRepository profileRepository;
    private final TenantRepository tenantRepository;
    private final CloudinaryService cloudinaryService;
    private final EmailDomainValidator emailDomainValidator;
    private final RegistrationPersistenceService persistenceService;

    public RegistrationCommandService(UserRepository userRepository,
                                      AttendeeProfileRepository profileRepository,
                                      TenantRepository tenantRepository,
                                      CloudinaryService cloudinaryService,
                                      EmailDomainValidator emailDomainValidator,
                                      RegistrationPersistenceService persistenceService) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.tenantRepository = tenantRepository;
        this.cloudinaryService = cloudinaryService;
        this.emailDomainValidator = emailDomainValidator;
        this.persistenceService = persistenceService;
    }

    /**
     * Completes the attendee profile. Idempotent — updates the profile if it already exists.
     *
     * @param userId  the Supabase UID (from JWT {@code sub} claim)
     * @param request the registration form data
     * @param idCard  optional; required only when {@code request.student() == true}
     */
    public RegistrationResponse completeProfile(UUID userId,
                                                RegistrationRequest request,
                                                MultipartFile idCard) throws IOException {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found: " + userId));

        AttendeeProfile profile = profileRepository.findByUserId(userId).orElse(null);
        String existingIdCardUrl = profile == null ? null : profile.getIdCardUrl();
        String uploadedIdCardUrl = null;

        if (request.student()) {
            if (request.tenantId() == null) {
                throw new IllegalArgumentException("tenantId is required for university students");
            }
            if (request.universityEmail() == null || request.universityEmail().isBlank()) {
                throw new IllegalArgumentException("universityEmail is required for university students");
            }
            if (request.faculty() == null || request.faculty().isBlank()) {
                throw new IllegalArgumentException("faculty is required for university students");
            }
            if (request.batchYear() == null) {
                throw new IllegalArgumentException("batchYear is required for university students");
            }

            Tenant tenant = tenantRepository.findById(request.tenantId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "Tenant (university) not found: " + request.tenantId()));

            emailDomainValidator.validateEmailDomain(request.universityEmail(), tenant);

            if (idCard != null && !idCard.isEmpty()) {
                uploadedIdCardUrl = cloudinaryService.uploadDocument(idCard);
            } else if (existingIdCardUrl == null) {
                throw new IllegalArgumentException(
                        "University ID card photo is required for student registration");
            }
        }

        return persistenceService.saveProfile(userId, request, uploadedIdCardUrl, existingIdCardUrl);
    }
}
