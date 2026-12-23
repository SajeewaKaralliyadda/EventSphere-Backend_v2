package com.eventsphere.integration.cloudinary;

import static org.assertj.core.api.Assertions.assertThat;

import com.cloudinary.Cloudinary;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * RSK-06 verification — a signed URL for an authenticated asset is built offline from the API
 * secret and carries both the "authenticated" delivery type and a signature token, so the asset
 * cannot be viewed from the bare public ID.
 */
class CloudinaryServiceSignedUrlTest {

    private final CloudinaryService service = new CloudinaryService(
            new Cloudinary(Map.of(
                    "cloud_name", "demo-cloud",
                    "api_key", "123456789012345",
                    "api_secret", "test-secret-value-abcdefghijklmnop")),
            new UploadValidationService());

    @Test
    void signedUrlIsAuthenticatedAndSigned() {
        String url = service.generateSignedAuthenticatedUrl("eventsphere_private/sample-id");

        assertThat(url)
                .startsWith("https://res.cloudinary.com/demo-cloud/")
                .contains("/image/authenticated/")
                .contains("/s--")                      // Cloudinary signature marker
                .contains("eventsphere_private/sample-id");
    }
}
