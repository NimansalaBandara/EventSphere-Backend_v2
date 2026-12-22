package com.eventsphere.integration.cloudinary;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UploadValidationServiceTest {

    private final UploadValidationService validationService = new UploadValidationService();

    @Test
    void acceptsPngBasedOnContentRatherThanDeclaredType() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
                "file", "banner.bin", "application/octet-stream",
                new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});

        assertEquals("image/png", validationService.validate(file));
    }

    @Test
    void rejectsSvgEvenWhenNamedAsPng() {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MockMultipartFile file = new MockMultipartFile("file", "banner.png", "image/png", svg);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class, () -> validationService.validate(file));

        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, exception.getStatusCode());
    }

    @Test
    void onlyAllowsPdfForDocumentUploads() throws IOException {
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "id.pdf", "application/pdf",
                "%PDF-1.7\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertEquals("application/pdf", validationService.validateDocument(pdf));
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class, () -> validationService.validate(pdf));
        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, exception.getStatusCode());
    }

    @Test
    void rejectsImagesOverFiveMegabytes() {
        byte[] image = new byte[5 * 1024 * 1024 + 1];
        byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        System.arraycopy(signature, 0, image, 0, signature.length);
        MockMultipartFile file = new MockMultipartFile("file", "large.png", "image/png", image);

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class, () -> validationService.validate(file));

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatusCode());
    }

    @Test
    void acceptsPdfAndRejectsFilesLargerThanTenMegabytes() throws IOException {
        byte[] signature = "%PDF-1.7\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        MockMultipartFile validPdf = new MockMultipartFile("file", "id.pdf", "application/pdf", signature);
        assertEquals("application/pdf", validationService.validateDocument(validPdf));

        byte[] largePdf = Arrays.copyOf(signature, 10 * 1024 * 1024 + 1);
        MockMultipartFile oversizedPdf = new MockMultipartFile("file", "id.pdf", "application/pdf", largePdf);
        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class, () -> validationService.validateDocument(oversizedPdf));
        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatusCode());
    }
}
