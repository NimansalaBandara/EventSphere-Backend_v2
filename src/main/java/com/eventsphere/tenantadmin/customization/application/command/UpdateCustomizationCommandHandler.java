package com.eventsphere.tenantadmin.customization.application.command;

import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.integration.cloudinary.CloudinaryService;
import com.eventsphere.tenantadmin.customization.dto.TenantCustomizationDto;
import com.eventsphere.tenantadmin.customization.dto.UpdateCustomizationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.UUID;

/**
 * CQRS Command: Updates the portal customization settings for a tenant.
 * If a banner image file is provided, it is uploaded to Cloudinary first.
 */
@Service
public class UpdateCustomizationCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(UpdateCustomizationCommandHandler.class);

    private final CloudinaryService cloudinaryService;
    private final TenantCustomizationPersistenceService persistenceService;

    public UpdateCustomizationCommandHandler(CloudinaryService cloudinaryService,
                                             TenantCustomizationPersistenceService persistenceService) {
        this.cloudinaryService = cloudinaryService;
        this.persistenceService = persistenceService;
    }

    public TenantCustomizationDto handle(UUID tenantId,
                                         UpdateCustomizationRequest request,
                                         MultipartFile bannerFile) {
        String bannerUrl = null;
        if (bannerFile != null && !bannerFile.isEmpty()) {
            try {
                bannerUrl = cloudinaryService.uploadFile(bannerFile);
            } catch (ResponseStatusException ex) {
                throw ex;
            } catch (IOException ex) {
                log.error("Cloudinary upload failed for tenant {}", tenantId, ex);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Failed to upload banner image");
            }
        }

        return persistenceService.update(tenantId, request, bannerUrl);
    }
}
