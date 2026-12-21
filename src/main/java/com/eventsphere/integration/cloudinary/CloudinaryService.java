package com.eventsphere.integration.cloudinary;

import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.UUID;

@Service
public class CloudinaryService {

    private final Cloudinary cloudinary;
    private final UploadValidationService uploadValidationService;

    public CloudinaryService(Cloudinary cloudinary, UploadValidationService uploadValidationService) {
        this.cloudinary = cloudinary;
        this.uploadValidationService = uploadValidationService;
    }

    public String uploadFile(MultipartFile file) throws IOException {
        return uploadFile(file, false);
    }

    public String uploadDocument(MultipartFile file) throws IOException {
        return uploadFile(file, true);
    }

    private String uploadFile(MultipartFile file, boolean allowPdf) throws IOException {
        if (allowPdf) {
            uploadValidationService.validateDocument(file);
        } else {
            uploadValidationService.validate(file);
        }
        String publicId = UUID.randomUUID().toString();
        try (InputStream input = file.getInputStream()) {
            Map<?, ?> uploadResult = cloudinary.uploader().upload(input, ObjectUtils.asMap(
                    "public_id", publicId,
                    "folder", "eventsphere_uploads",
                    "resource_type", "auto"
            ));
            Object secureUrl = uploadResult.get("secure_url");
            if (!(secureUrl instanceof String url) || url.isBlank()) {
                throw new IOException("Cloudinary upload returned no secure URL");
            }
            return url;
        }
    }
}
