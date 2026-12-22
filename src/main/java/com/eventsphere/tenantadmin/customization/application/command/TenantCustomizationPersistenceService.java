package com.eventsphere.tenantadmin.customization.application.command;

import com.eventsphere.identity.entity.Tenant;
import com.eventsphere.identity.repository.TenantRepository;
import com.eventsphere.tenantadmin.customization.dto.TenantCustomizationDto;
import com.eventsphere.tenantadmin.customization.dto.UpdateCustomizationRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
public class TenantCustomizationPersistenceService {

    private final TenantRepository tenantRepository;

    public TenantCustomizationPersistenceService(TenantRepository tenantRepository) {
        this.tenantRepository = tenantRepository;
    }

    @Transactional
    public TenantCustomizationDto update(UUID tenantId, UpdateCustomizationRequest request, String uploadedBannerUrl) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));

        if (request.welcomeMessage() != null) tenant.setWelcomeMessage(request.welcomeMessage());
        if (request.primaryColor() != null) tenant.setPrimaryColor(request.primaryColor());
        if (request.secondaryColor() != null) tenant.setSecondaryColor(request.secondaryColor());

        if (uploadedBannerUrl != null) {
            tenant.setBannerImageUrl(uploadedBannerUrl);
        } else if (request.bannerImageUrl() != null) {
            tenant.setBannerImageUrl(request.bannerImageUrl());
        }

        tenantRepository.save(tenant);
        return new TenantCustomizationDto(
                tenant.getWelcomeMessage(),
                tenant.getPrimaryColor(),
                tenant.getSecondaryColor(),
                tenant.getBannerImageUrl(),
                tenant.getLogoUrl()
        );
    }
}
