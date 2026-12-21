package com.eventsphere.identity.service;

import com.eventsphere.identity.config.SupabaseAdminProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

@Service
public class SupabaseInviteClientImpl implements SupabaseInviteClient {

    private final SupabaseAdminProperties properties;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public SupabaseInviteClientImpl(
            SupabaseAdminProperties properties, RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this.properties = properties;
        this.restClient = restClientBuilder.build();
        this.objectMapper = objectMapper;
    }

    @Override
    public SupabaseInviteResult inviteUserByEmail(String email) {
        if (!properties.isConfigured()) {
            throw new IllegalStateException(
                    "Supabase Admin is not configured. Set eventsphere.supabase.url and "
                            + "eventsphere.supabase.service-role-key to enable team invitations.");
        }
        String endpoint = properties.generateLinkEndpoint();
        String key = properties.getServiceRoleKey().trim();
        try {
            String raw = restClient
                    .post()
                    .uri(endpoint)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .header("apikey", key)
                    .body(Map.of("type", "invite", "email", email))
                    .retrieve()
                    .body(String.class);
            JsonNode root = objectMapper.readTree(raw);
            JsonNode idNode = root.get("id");
            if (idNode == null || idNode.isNull() || idNode.asText().isBlank()) {
                idNode = root.path("user").path("id");
            }
            if (idNode.isNull() || idNode.asText().isBlank()) {
                throw new IllegalStateException("Supabase invite response missing user id");
            }
            
            JsonNode actionLinkNode = root.get("action_link");
            if (actionLinkNode == null || actionLinkNode.isNull() || actionLinkNode.asText().isBlank()) {
                actionLinkNode = root.path("properties").path("action_link");
            }
            if (actionLinkNode == null || actionLinkNode.isNull() || actionLinkNode.asText().isBlank()) {
                throw new IllegalStateException("Supabase invite response missing action_link");
            }
            
            return new SupabaseInviteResult(UUID.fromString(idNode.asText()), actionLinkNode.asText());
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            throw new IllegalStateException(
                    "Supabase invite failed: HTTP " + e.getStatusCode().value() + " — " + body, e);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Supabase invite failed: " + e.getMessage(), e);
        }
    }
}
