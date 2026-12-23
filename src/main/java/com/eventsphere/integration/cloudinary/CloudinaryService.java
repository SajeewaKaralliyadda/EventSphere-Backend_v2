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

    /**
     * RSK-06 (Information Disclosure) — uploads a sensitive document (e.g. a student ID card)
     * as a Cloudinary <b>authenticated</b> asset and returns its public ID (not a public URL).
     *
     * <p>Unlike {@link #uploadDocument}, an authenticated asset cannot be viewed from its bare
     * URL — delivery requires a signed URL ({@link #generateSignedAuthenticatedUrl}). Callers
     * must persist the returned public ID and mint a short-lived signed URL only when an
     * authorised reviewer (the tenant admin) needs to view the document.
     *
     * <p>Wiring the registration ID-card flow onto this method, and adding 30-day retention, is
     * tracked in {@code security/RSK-06-id-document-action-plan.md} (it also spans the frontend
     * client-side upload, so it is intentionally out of scope for this backend-only change).
     */
    public String uploadAuthenticatedDocument(MultipartFile file) throws IOException {
        uploadValidationService.validateDocument(file);
        String publicId = UUID.randomUUID().toString();
        try (InputStream input = file.getInputStream()) {
            Map<?, ?> uploadResult = cloudinary.uploader().upload(input, ObjectUtils.asMap(
                    "public_id", publicId,
                    "folder", "eventsphere_private",
                    "resource_type", "image",
                    "type", "authenticated"
            ));
            Object returnedId = uploadResult.get("public_id");
            if (!(returnedId instanceof String id) || id.isBlank()) {
                throw new IOException("Cloudinary upload returned no public ID");
            }
            return id;
        }
    }

    /**
     * RSK-06 — builds a signed delivery URL for an authenticated asset uploaded via
     * {@link #uploadAuthenticatedDocument}. Without the signature the asset returns HTTP 401,
     * so holding only the public ID is not enough to view the document.
     *
     * <p>The signature is computed locally from the API secret (no network call). Time-boxed
     * expiry (the 5-minute target in the risk report) additionally requires Cloudinary auth
     * tokens; see the action plan referenced above.
     */
    public String generateSignedAuthenticatedUrl(String publicId) {
        return cloudinary.url()
                .resourceType("image")
                .type("authenticated")
                .secure(true)
                .signed(true)
                .generate(publicId);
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
