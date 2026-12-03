package com.assistant.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

/** Request and response bodies for /api/auth. */
public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
        @NotBlank @Size(max = 200) String organizationName,
        @NotBlank @Email @Size(max = 320) String email,
        // bcrypt only uses the first 72 bytes of a password
        @NotBlank @Size(min = 8, max = 72) String password) {
    }

    public record LoginRequest(
        @NotBlank @Email String email,
        @NotBlank String password) {
    }

    public record AuthResponse(
        String accessToken,
        String tokenType,
        Instant expiresAt,
        OrganizationSummary organization) {
    }

    public record OrganizationSummary(UUID id, String name, String email) {
    }
}
