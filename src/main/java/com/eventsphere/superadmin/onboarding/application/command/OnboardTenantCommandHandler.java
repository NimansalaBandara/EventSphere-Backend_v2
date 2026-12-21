package com.eventsphere.superadmin.onboarding.application.command;

import com.eventsphere.identity.entity.Role;
import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.entity.TenantAllowedDomain;
import com.eventsphere.identity.entity.User;
import com.eventsphere.identity.entity.UserStatus;
import com.eventsphere.identity.repository.TenantAllowedDomainRepository;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.identity.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.eventsphere.integration.cloudinary.CloudinaryService;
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
import java.util.Locale;
import java.util.UUID;

@Service
public class OnboardTenantCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(OnboardTenantCommandHandler.class);

    private final TenantRepository tenantRepository;
    private final CloudinaryService cloudinaryService;
    private final TenantAllowedDomainRepository tenantAllowedDomainRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${eventsphere.supabase.url}")
    private String supabaseUrl;

    @Value("${eventsphere.supabase.service-role-key}")
    private String supabaseServiceKey;

    public OnboardTenantCommandHandler(TenantRepository tenantRepository, CloudinaryService cloudinaryService,
                                       TenantAllowedDomainRepository tenantAllowedDomainRepository,
                                       UserRepository userRepository) {
        this.tenantRepository = tenantRepository;
        this.cloudinaryService = cloudinaryService;
        this.tenantAllowedDomainRepository = tenantAllowedDomainRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public Tenant handle(OnboardTenantCommand command) {
        String logoUrl = null;
        if (command.logo() != null && !command.logo().isEmpty()) {
            try {
                logoUrl = cloudinaryService.uploadFile(command.logo());
            } catch (Exception e) {
                log.error("Failed to upload logo to Cloudinary", e);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to upload logo");
            }
        }

        Tenant tenant = new Tenant();
        tenant.setName(command.universityName());
        tenant.setDomain(command.domain());
        tenant.setPrimaryColor(command.primaryColor());
        tenant.setLogoUrl(logoUrl);
        tenant.setActive(true);
        Tenant saved = tenantRepository.save(tenant);

        if (saved.getDomain() != null && !saved.getDomain().trim().isEmpty()) {
            TenantAllowedDomain allowedDomain = new TenantAllowedDomain();
            allowedDomain.setTenantId(saved.getId());
            allowedDomain.setDomain(saved.getDomain().trim().toLowerCase());
            tenantAllowedDomainRepository.save(allowedDomain);
            log.info("Successfully added '{}' to allowed domains for tenant: {}", allowedDomain.getDomain(), saved.getName());
        }

        // Securely trigger Supabase authentication via email invitation
        UUID invitedUserId = inviteSupabaseUser(command, saved);
        recordPendingTenantAdmin(invitedUserId, command, saved);
        return saved;
    }

    /**
     * Policy 2.1 statement 3: the server keeps the invitation. The invited admin's first call to
     * /api/identity/users/register then takes the pending-completion branch, which rejects any other
     * role or tenant, so TENANT_ADMIN never has to be accepted from a self-service request.
     */
    private void recordPendingTenantAdmin(UUID userId, OnboardTenantCommand command, Tenant tenant) {
        if (userRepository.existsById(userId)) {
            return;
        }
        User invited = new User();
        invited.setId(userId);
        invited.setEmail(command.adminEmail().trim().toLowerCase(Locale.ROOT));
        invited.setFullName(command.adminFullName());
        invited.setRole(Role.TENANT_ADMIN);
        invited.setTenant(tenant);
        invited.setStatus(UserStatus.PENDING);
        userRepository.save(invited);
    }

    private UUID inviteSupabaseUser(OnboardTenantCommand command, Tenant tenant) {
        String url = supabaseUrl + "/auth/v1/invite";
        try {
            HttpClient client = HttpClient.newHttpClient();
            // Built with Jackson so user input cannot break out of the JSON body.
            com.fasterxml.jackson.databind.node.ObjectNode payload = objectMapper.createObjectNode();
            payload.put("email", command.adminEmail());
            com.fasterxml.jackson.databind.node.ObjectNode data = payload.putObject("data");
            data.put("tenant_id", String.valueOf(tenant.getId()));
            data.put("role", "TENANT_ADMIN");
            data.put("full_name", command.adminFullName());
            data.put("designation", command.adminDesignation());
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
                // Depending on requirements, we can throw an exception to rollback the Tenant creation,
                // or just log it. We throw an exception to ensure consistency.
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to send Supabase invitation");
            }
            log.info("Successfully invited Tenant Admin via Supabase for tenant: {}", tenant.getName());
            JsonNode body = objectMapper.readTree(response.body());
            String id = body.path("id").asText(body.path("user").path("id").asText(""));
            if (id.isBlank()) {
                throw new ResponseStatusException(
                        HttpStatus.INTERNAL_SERVER_ERROR, "Supabase invitation returned no user id");
            }
            return UUID.fromString(id);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            log.error("Exception during Supabase invitation for tenant.", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to connect to authentication service");
        }
    }
}
