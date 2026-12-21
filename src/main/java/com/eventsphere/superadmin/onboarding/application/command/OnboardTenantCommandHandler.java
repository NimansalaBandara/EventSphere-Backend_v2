package com.eventsphere.superadmin.onboarding.application.command;

import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.integration.cloudinary.CloudinaryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@Service
public class OnboardTenantCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(OnboardTenantCommandHandler.class);

    private final CloudinaryService cloudinaryService;
    private final TenantOnboardingPersistenceService persistenceService;

    public OnboardTenantCommandHandler(CloudinaryService cloudinaryService,
                                       TenantOnboardingPersistenceService persistenceService) {
        this.cloudinaryService = cloudinaryService;
        this.persistenceService = persistenceService;
    }

    public Tenant handle(OnboardTenantCommand command) {
        String logoUrl = null;
        if (command.logo() != null && !command.logo().isEmpty()) {
            try {
                logoUrl = cloudinaryService.uploadFile(command.logo());
            } catch (ResponseStatusException e) {
                throw e;
            } catch (IOException e) {
                log.error("Failed to upload logo to Cloudinary", e);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to upload logo");
            }
        }

        return persistenceService.handle(command, logoUrl);
    }
}
