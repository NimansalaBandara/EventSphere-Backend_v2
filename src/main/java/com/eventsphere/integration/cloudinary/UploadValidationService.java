package com.eventsphere.integration.cloudinary;

import org.apache.tika.Tika;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

@Service
public class UploadValidationService {

    private static final long IMAGE_MAX_BYTES = 5L * 1024 * 1024;
    private static final long DOCUMENT_MAX_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_IMAGE_TYPES = Set.of(
            "image/jpeg",
            "image/png",
            "image/webp"
    );

    private final Tika tika = new Tika();

    public String validate(MultipartFile file) throws IOException {
        return validate(file, false);
    }

    public String validateDocument(MultipartFile file) throws IOException {
        return validate(file, true);
    }

    private String validate(MultipartFile file, boolean allowPdf) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An upload file is required");
        }

        if (file.getSize() > DOCUMENT_MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Upload exceeds the 10 MB limit");
        }

        String detectedType;
        try (InputStream input = file.getInputStream()) {
            detectedType = tika.detect(input);
        }

        long limit;
        if (ALLOWED_IMAGE_TYPES.contains(detectedType)) {
            limit = IMAGE_MAX_BYTES;
        } else if (allowPdf && "application/pdf".equals(detectedType)) {
            limit = DOCUMENT_MAX_BYTES;
        } else {
            String allowedTypes = allowPdf
                    ? "Only JPEG, PNG, WebP, and PDF files are allowed"
                    : "Only JPEG, PNG, and WebP files are allowed";
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, allowedTypes);
        }

        if (file.getSize() > limit) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    detectedType.equals("application/pdf")
                            ? "PDF uploads must not exceed 10 MB"
                            : "Image uploads must not exceed 5 MB");
        }

        return detectedType;
    }
}
