package com.eventsphere.identity.service;

import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.identity.dto.AttendeeProfileDto;
import com.eventsphere.identity.dto.OrganizerProfileDto;
import com.eventsphere.identity.dto.UserRegistrationDto;
import com.eventsphere.identity.dto.UserResponseDto;
import com.eventsphere.identity.entity.AttendeeProfile;
import com.eventsphere.identity.entity.OrganizerProfile;
import com.eventsphere.identity.entity.Role;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.entity.UserStatus;
import com.eventsphere.identity.repository.UserRepository;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import com.eventsphere.identity.dto.UpdateProfileRequest;
import com.eventsphere.identity.dto.UpdatePasswordRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;

@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private final UserRepository userRepository;
    private final TenantRepository tenantRepository;
    private final EmailDomainValidator emailDomainValidator;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Value("${eventsphere.supabase.url}")
    private String supabaseUrl;

    @Value("${eventsphere.supabase.service-role-key}")
    private String supabaseServiceKey;

    public UserService(UserRepository userRepository, TenantRepository tenantRepository, EmailDomainValidator emailDomainValidator, org.springframework.context.ApplicationEventPublisher eventPublisher) {
        this.userRepository = userRepository;
        this.tenantRepository = tenantRepository;
        this.emailDomainValidator = emailDomainValidator;
        this.eventPublisher = eventPublisher;
    }

    @Transactional(readOnly = true)
    public UserResponseDto getCurrentUser(UUID id) {
        User user = userRepository
                .findWithDetailsById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User is not registered yet"));
        return IdentityMapper.toResponse(user);
    }

    @Transactional
    public UserResponseDto updateProfile(UUID id, UpdateProfileRequest req) {
        User user = userRepository
                .findWithDetailsById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));

        if (StringUtils.hasText(req.getFullName())) {
            user.setFullName(req.getFullName().trim());
        }
        if (StringUtils.hasText(req.getPhone())) {
            user.setPhone(req.getPhone().trim());
        }
        if (StringUtils.hasText(req.getAddress()) && user.getAttendeeProfile() != null) {
            user.getAttendeeProfile().setAddress(req.getAddress().trim());
        }

        return IdentityMapper.toResponse(userRepository.save(user));
    }

    /**
     * Delegates password change to the Supabase Admin API (service role key).
     * The actual credential is stored in Supabase Auth; we do not hold passwords locally.
     */
    public void updatePassword(UUID userId, UpdatePasswordRequest req) {
        String url = supabaseUrl + "/auth/v1/admin/users/" + userId;
        try {
            java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient();
            // Built with Jackson: the old string concatenation did not escape backslashes or control characters.
            String jsonBody = JSON.writeValueAsString(java.util.Map.of("password", req.getPassword()));
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                    .uri(java.net.URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("apikey", supabaseServiceKey)
                    .method("PUT", java.net.http.HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();
            java.net.http.HttpResponse<String> response = client.send(request,
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                log.error("Supabase password update failed for user {} with HTTP {}", userId, response.statusCode());
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Failed to update password");
            }
            log.info("Password updated via Supabase Admin API for user {}", userId);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("Password update request failed for user {}", userId);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Password update failed");
        }
    }


    /**
     * Persists the local user row (and optional {@link AttendeeProfile} / {@link OrganizerProfile}) immediately after
     * the client has created the same user in Supabase Auth. Passwords stay in Supabase; this method is the
     * application projection of that identity.
     */
    @Transactional
    public UserResponseDto registerUser(UserRegistrationDto dto) {
        AttendeeProfileDto attendee = dto.resolvedAttendeeProfile();
        OrganizerProfileDto organizer = dto.resolvedOrganizerProfile();
        validateProfilesExclusive(attendee, organizer, dto.getRole());

        String normalizedEmail = dto.getEmail().trim().toLowerCase(Locale.ROOT);

        if (userRepository.existsById(dto.getId())) {
            User existing = userRepository
                    .findWithDetailsById(dto.getId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "User id is inconsistent"));
            if (!existing.getEmail().equalsIgnoreCase(normalizedEmail)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "User id is already bound to a different email");
            }
            if (existing.getStatus() == UserStatus.PENDING) {
                validatePendingCompletion(existing, dto, attendee, organizer);
                applyPendingCompletion(existing, dto, attendee, organizer);
                User saved = userRepository.save(existing);
                if (saved.getStatus() == UserStatus.ACTIVE) {
                    eventPublisher.publishEvent(new com.eventsphere.notifications.event.UserRegisteredEvent(
                            saved.getEmail(), saved.getFullName(), saved.getRole()));
                }
                return IdentityMapper.toResponse(saved);
            }
            return IdentityMapper.toResponse(existing);
        }

        userRepository
                .findByEmailIgnoreCase(normalizedEmail)
                .ifPresent(u -> {
                    if (!u.getId().equals(dto.getId())) {
                        throw new ResponseStatusException(
                                HttpStatus.CONFLICT, "Email already linked to a different user id");
                    }
                });

        Tenant resolvedTenant = resolveTenantForNewUser(dto.getRole(), dto.getTenantId());
        validateNewUserRegistration(dto, attendee, organizer, resolvedTenant);

        User user = new User();
        user.setId(dto.getId());
        user.setEmail(normalizedEmail);
        user.setFullName(blankToNull(dto.getFullName()));
        user.setPhone(blankToNull(dto.getPhone()));
        user.setRole(dto.getRole());
        user.setInvitedBy(null);

        UserStatus effectiveStatus = resolveInitialStatus(dto.getRole());
        user.setStatus(effectiveStatus);

        user.setTenant(resolvedTenant);

        if (dto.getRole() == Role.ATTENDEE) {
            user.setAttendeeProfile(buildAttendeeProfile(attendee));
            user.setOrganizerProfile(null);
        } else if (dto.getRole() == Role.ORGANIZER) {
            user.setOrganizerProfile(buildOrganizerProfile(organizer));
            user.setAttendeeProfile(null);
        } else {
            user.setAttendeeProfile(null);
            user.setOrganizerProfile(null);
        }

        User saved = userRepository.save(user);
        if (saved.getStatus() == UserStatus.ACTIVE) {
            eventPublisher.publishEvent(new com.eventsphere.notifications.event.UserRegisteredEvent(
                    saved.getEmail(), saved.getFullName(), saved.getRole()));
        }
        return IdentityMapper.toResponse(saved);
    }

    private static void validateProfilesExclusive(
            AttendeeProfileDto attendee, OrganizerProfileDto organizer, Role role) {
        if (attendee != null && organizer != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Send either attendee data or organizer data, not both");
        }
        if (role == Role.ATTENDEE && organizer != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "organizerProfile must not be sent for ATTENDEE");
        }
        if (role == Role.ORGANIZER && attendee != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "attendeeProfile must not be sent for ORGANIZER");
        }
    }

    private void validateNewUserRegistration(
            UserRegistrationDto dto, AttendeeProfileDto attendee, OrganizerProfileDto organizer, Tenant tenant) {
        Role role = dto.getRole();

        if (role == Role.CO_ORGANIZER || role == Role.GATE_SCANNER) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "This role is provisioned through an invitation; complete signup using your invited user id");
        }

        // Policy 2.1 statement 3: self-registration creates only ATTENDEE or (PENDING) ORGANIZER accounts.
        // TENANT_ADMIN is provisioned through super-admin onboarding or invitation (a PENDING row completed
        // through the pending-completion branch); SUPER_ADMIN only through an approved database migration.
        if (role == Role.TENANT_ADMIN || role == Role.SUPER_ADMIN) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Administrator roles cannot be self-registered");
        }

        if (role == Role.ATTENDEE) {
            if (attendee == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Attendee profile is required (nested or flat fields)");
            }
            boolean student = Boolean.TRUE.equals(attendee.student());
            if (!student) {
                if (dto.getTenantId() != null) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "Outside attendees must not send tenantId");
                }
                requireText(attendee.address(), "address is required for attendees");
            } else {
                if (dto.getTenantId() == null) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "University students must select a tenant (tenantId)");
                }
                requireText(attendee.faculty(), "faculty is required for university students");
                if (attendee.batchYear() == null) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST, "batchYear is required for university students");
                }
                requireText(attendee.universityEmail(), "universityEmail is required for university students");
                
                if (tenant != null) {
                    try {
                        emailDomainValidator.validateEmailDomain(attendee.universityEmail(), tenant);
                    } catch (IllegalArgumentException e) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
                    }
                }

                requireText(attendee.idCardUrl(), "idCardPhotoUrl (idCardUrl) is required for university students");
                requireText(attendee.address(), "address is required for attendees");
            }
            return;
        }

        if (role == Role.ORGANIZER) {
            if (dto.getTenantId() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "tenantId is required for ORGANIZER registration");
            }
            if (organizer == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Organizer profile is required (nested or flat fields)");
            }
            
            if (tenant != null) {
                try {
                    emailDomainValidator.validateEmailDomain(dto.getEmail(), tenant);
                } catch (IllegalArgumentException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
                }
            }

            requireText(organizer.clubName(), "clubName is required for organizers");
            requireText(organizer.description(), "description is required for organizers");
        }
    }

    private Tenant resolveTenantForNewUser(Role role, UUID tenantId) {
        if (role == Role.SUPER_ADMIN || tenantId == null) {
            return null;
        }
        return tenantRepository
                .findById(tenantId)
                .filter(Tenant::isActive)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown or inactive tenant"));
    }

    /**
     * First-time self-service signup: organizers start {@link UserStatus#PENDING}; all other allowed roles here are
     * {@link UserStatus#ACTIVE}. Invitation placeholders are inserted by {@link TeamInvitationService} and finalized
     * through the pending completion branch.
     */
    private static UserStatus resolveInitialStatus(Role role) {
        if (role == Role.ORGANIZER) {
            return UserStatus.PENDING;
        }
        return UserStatus.ACTIVE;
    }

    private static AttendeeProfile buildAttendeeProfile(AttendeeProfileDto dto) {
        AttendeeProfile entity = new AttendeeProfile();
        applyAttendeeProfile(entity, dto);
        return entity;
    }

    private static OrganizerProfile buildOrganizerProfile(OrganizerProfileDto dto) {
        OrganizerProfile entity = new OrganizerProfile();
        applyOrganizerProfile(entity, dto);
        return entity;
    }

    private static void applyAttendeeProfile(AttendeeProfile entity, AttendeeProfileDto dto) {
        entity.setAddress(blankToNull(dto.address()));
        entity.setStudent(Boolean.TRUE.equals(dto.student()));
        entity.setFaculty(blankToNull(dto.faculty()));
        entity.setBatchYear(dto.batchYear());
        entity.setUniversityEmail(
                dto.universityEmail() != null ? dto.universityEmail().trim().toLowerCase(Locale.ROOT) : null);
        entity.setIdCardUrl(blankToNull(dto.idCardUrl()));
    }

    private static void applyOrganizerProfile(OrganizerProfile entity, OrganizerProfileDto dto) {
        entity.setClubName(blankToNull(dto.clubName()));
        entity.setDescription(blankToNull(dto.description()));
        entity.setApprovalDocumentUrl(blankToNull(dto.approvalDocumentUrl()));
    }

    private void validatePendingCompletion(
            User existing, UserRegistrationDto dto, AttendeeProfileDto attendee, OrganizerProfileDto organizer) {
        if (dto.getRole() != existing.getRole()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Cannot change role while completing a pending registration");
        }
        if (existing.getTenant() != null) {
            if (dto.getTenantId() == null || !existing.getTenant().getId().equals(dto.getTenantId())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tenantId must match the invited tenant");
            }
        } else if (dto.getTenantId() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "tenantId must not be sent for this user");
        }

        validateProfilesExclusive(attendee, organizer, existing.getRole());

        if (existing.getRole() == Role.ATTENDEE) {
            if (attendee == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Attendee profile is required to complete registration");
            }
        } else if (existing.getRole() != Role.ORGANIZER && (attendee != null || organizer != null)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Profile payloads are not applicable for this role");
        }
    }

    private void applyPendingCompletion(
            User existing, UserRegistrationDto dto, AttendeeProfileDto attendee, OrganizerProfileDto organizer) {
        if (StringUtils.hasText(dto.getFullName())) {
            existing.setFullName(dto.getFullName().trim());
        }
        if (StringUtils.hasText(dto.getPhone())) {
            existing.setPhone(dto.getPhone().trim());
        }

        if (existing.getRole() == Role.ORGANIZER) {
            if (organizer != null) {
                if (existing.getOrganizerProfile() == null) {
                    existing.setOrganizerProfile(buildOrganizerProfile(organizer));
                } else {
                    applyOrganizerProfile(existing.getOrganizerProfile(), organizer);
                }
            }
            existing.setStatus(UserStatus.PENDING);
            return;
        }

        if (existing.getRole() == Role.CO_ORGANIZER
                || existing.getRole() == Role.GATE_SCANNER
                || existing.getRole() == Role.TENANT_ADMIN) {
            existing.setStatus(UserStatus.ACTIVE);
            return;
        }

        if (existing.getRole() == Role.ATTENDEE && attendee != null) {
            if (existing.getAttendeeProfile() == null) {
                existing.setAttendeeProfile(buildAttendeeProfile(attendee));
            } else {
                applyAttendeeProfile(existing.getAttendeeProfile(), attendee);
            }
        }

        existing.setStatus(UserStatus.ACTIVE);
    }

    private static void requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
    }

    private static String blankToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
