package com.eventsphere.organizer.team.service;

import com.eventsphere.identity.entity.Role;
import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.entity.UserStatus;
import com.eventsphere.identity.repository.UserRepository;
import com.eventsphere.organizer.team.dto.InviteMemberRequest;
import com.eventsphere.organizer.team.dto.TeamMemberResponse;
import com.eventsphere.organizer.team.entity.Organizer;
import com.eventsphere.organizer.team.entity.TeamMember;
import com.eventsphere.organizer.team.entity.TeamMemberRole;
import com.eventsphere.organizer.team.repository.OrganizerRepository;
import com.eventsphere.organizer.team.repository.TeamMemberRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

@Service
@Transactional
public class TeamCommandService {

    private static final Logger log = LoggerFactory.getLogger(TeamCommandService.class);

    private final TeamMemberRepository teamMemberRepository;
    private final OrganizerRepository organizerRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    @Value("${eventsphere.supabase.url}")
    private String supabaseUrl;

    @Value("${eventsphere.supabase.service-role-key}")
    private String supabaseServiceKey;

    public TeamCommandService(TeamMemberRepository teamMemberRepository,
                              OrganizerRepository organizerRepository,
                              UserRepository userRepository,
                              ObjectMapper objectMapper) {
        this.teamMemberRepository = teamMemberRepository;
        this.organizerRepository = organizerRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
    }

    public TeamMemberResponse inviteMember(UUID organizerId, UUID currentUserId,
                                           InviteMemberRequest request) {
        Organizer organizer = organizerRepository.findByUserId(organizerId)
                .orElseThrow(() -> new IllegalArgumentException("Organizer not found: " + organizerId));

        TeamMemberRole currentUserRole = getCurrentUserRole(organizer, currentUserId);
        TeamMember currentUser = getCurrentUser(organizer, currentUserId);

        if (currentUserRole == TeamMemberRole.GATE_SCANNER) {
            throw new SecurityException("Gate scanners cannot invite members");
        }

        // Prevent non-organizers from granting ORGANIZER role
        if (request.role() == TeamMemberRole.ORGANIZER
                && currentUserRole != TeamMemberRole.ORGANIZER) {
            throw new SecurityException("Only the main ORGANIZER can grant ORGANIZER role");
        }

        User targetUser = userRepository.findByEmailIgnoreCase(request.email()).orElse(null);
        UUID targetUserId;

        if (targetUser == null) {
            targetUserId = inviteSupabaseUser(request.email(), organizer.getTenantId());

            User newUser = new User();
            newUser.setId(targetUserId);
            newUser.setEmail(request.email().toLowerCase());
            newUser.setRole(Role.valueOf(request.role().name()));
            newUser.setStatus(UserStatus.PENDING);

            Tenant proxyTenant = new Tenant();
            proxyTenant.setId(organizer.getTenantId());
            newUser.setTenant(proxyTenant);

            userRepository.save(newUser);
        } else {
            targetUserId = targetUser.getId();
        }

        TeamMember newMember = new TeamMember(organizer, targetUserId, request.role(), currentUser);
        return TeamMemberResponse.from(teamMemberRepository.save(newMember));
    }

    private UUID inviteSupabaseUser(String email, UUID tenantId) {
        String url = supabaseUrl + "/auth/v1/invite";
        try {
            HttpClient client = HttpClient.newHttpClient();
            // Built with Jackson so user input cannot break out of the JSON body.
            com.fasterxml.jackson.databind.node.ObjectNode payload = objectMapper.createObjectNode();
            payload.put("email", email);
            payload.putObject("data").put("tenant_id", String.valueOf(tenantId));
            String jsonBody = objectMapper.writeValueAsString(payload);

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .header("apikey", supabaseServiceKey)
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 400) {
                log.error("Supabase user invitation failed with HTTP {}", response.statusCode());
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to send Supabase invitation");
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode idNode = root.get("id");
            if (idNode == null || idNode.isNull() || idNode.asText().isBlank()) {
                idNode = root.path("user").path("id");
            }
            if (idNode == null || idNode.isNull() || idNode.asText().isBlank()) {
                throw new IllegalStateException("Supabase invite response missing user id: " + response.body());
            }

            log.info("Successfully invited Team Member via Supabase for email: {}", email);
            return UUID.fromString(idNode.asText());
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception during Supabase invitation.", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to connect to authentication service");
        }
    }

    public void removeMember(UUID organizerId, UUID currentUserId, UUID targetMemberId) {
        Organizer organizer = organizerRepository.findByUserId(organizerId)
                .orElseThrow(() -> new IllegalArgumentException("Organizer not found: " + organizerId));
        TeamMemberRole currentUserRole = getCurrentUserRole(organizer, currentUserId);

        TeamMember targetMember = teamMemberRepository.findById(targetMemberId)
                .orElseThrow(() -> new IllegalArgumentException("Target member not found: " + targetMemberId));

        if (!targetMember.getOrganizer().getId().equals(organizer.getId())) {
            throw new IllegalArgumentException("Target member does not belong to this organization");
        }

        // Business rule: the main ORGANIZER record cannot be deleted
        if (targetMember.getRole() == TeamMemberRole.ORGANIZER) {
            throw new SecurityException("Cannot remove the main ORGANIZER from the team");
        }

        if (currentUserRole == TeamMemberRole.GATE_SCANNER) {
            throw new SecurityException("Gate scanners cannot remove members");
        }

        teamMemberRepository.delete(targetMember);
    }

    public void resendInvite(UUID organizerId, UUID currentUserId, UUID targetMemberId) {
        Organizer organizer = organizerRepository.findByUserId(organizerId)
                .orElseThrow(() -> new IllegalArgumentException("Organizer not found: " + organizerId));
        TeamMemberRole currentUserRole = getCurrentUserRole(organizer, currentUserId);

        TeamMember targetMember = teamMemberRepository.findById(targetMemberId)
                .orElseThrow(() -> new IllegalArgumentException("Target member not found: " + targetMemberId));

        if (!targetMember.getOrganizer().getId().equals(organizer.getId())) {
            throw new IllegalArgumentException("Target member does not belong to this organization");
        }

        if (currentUserRole == TeamMemberRole.GATE_SCANNER) {
            throw new SecurityException("Gate scanners cannot resend invites");
        }

        User targetUser = userRepository.findById(targetMember.getUserId())
                .orElseThrow(() -> new IllegalArgumentException("User not found for member: " + targetMemberId));

        inviteSupabaseUser(targetUser.getEmail(), organizer.getTenantId());
    }

    /**
     * Updates the role of a team member.
     * Business rules:
     * <ul>
     *   <li>The main ORGANIZER's role cannot be changed by anyone.</li>
     *   <li>A CO_ORGANIZER cannot assign or revoke the ORGANIZER role.</li>
     *   <li>A GATE_SCANNER has no permission to change roles.</li>
     * </ul>
     */
    public TeamMemberResponse updateMemberRole(UUID organizerId, UUID currentUserId,
                                               UUID targetMemberId, TeamMemberRole newRole) {
        Organizer organizer = organizerRepository.findByUserId(organizerId)
                .orElseThrow(() -> new IllegalArgumentException("Organizer not found: " + organizerId));
        TeamMemberRole currentUserRole = getCurrentUserRole(organizer, currentUserId);

        TeamMember targetMember = teamMemberRepository.findById(targetMemberId)
                .orElseThrow(() -> new IllegalArgumentException("Target member not found: " + targetMemberId));

        if (!targetMember.getOrganizer().getId().equals(organizer.getId())) {
            throw new IllegalArgumentException("Target member does not belong to this organization");
        }

        // Rule 1: Cannot change the main ORGANIZER's role
        if (targetMember.getRole() == TeamMemberRole.ORGANIZER) {
            throw new SecurityException("The main ORGANIZER's role cannot be modified");
        }

        // Rule 2: GATE_SCANNER has no permission to change roles
        if (currentUserRole == TeamMemberRole.GATE_SCANNER) {
            throw new SecurityException("Gate scanners cannot change member roles");
        }

        // Rule 3: CO_ORGANIZER cannot grant or assign ORGANIZER role
        if (currentUserRole == TeamMemberRole.CO_ORGANIZER
                && newRole == TeamMemberRole.ORGANIZER) {
            throw new SecurityException("CO_ORGANIZERs cannot assign the ORGANIZER role");
        }

        targetMember.setRole(newRole);
        return TeamMemberResponse.from(teamMemberRepository.save(targetMember));
    }

    private TeamMemberRole getCurrentUserRole(Organizer organizer, UUID currentUserId) {
        if (organizer.getUserId().equals(currentUserId)) {
            return TeamMemberRole.ORGANIZER;
        }
        return teamMemberRepository.findByOrganizerIdAndUserId(organizer.getId(), currentUserId)
                .map(TeamMember::getRole)
                .orElseThrow(() -> new SecurityException("You are not a member of this organization"));
    }

    private TeamMember getCurrentUser(Organizer organizer, UUID currentUserId) {
        if (organizer.getUserId().equals(currentUserId)) {
            return null; // Owner doesn't have a TeamMember entity by default
        }
        return teamMemberRepository.findByOrganizerIdAndUserId(organizer.getId(), currentUserId)
                .orElseThrow(() -> new SecurityException("You are not a member of this organization"));
    }
}
