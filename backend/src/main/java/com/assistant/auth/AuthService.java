package com.assistant.auth;

import com.assistant.auth.AuthDtos.AuthResponse;
import com.assistant.auth.AuthDtos.LoginRequest;
import com.assistant.auth.AuthDtos.OrganizationSummary;
import com.assistant.auth.AuthDtos.RegisterRequest;
import com.assistant.common.ApiException;
import com.assistant.tenant.Assistant;
import com.assistant.tenant.AssistantRepository;
import com.assistant.tenant.AssistantTokenGenerator;
import com.assistant.tenant.Organization;
import com.assistant.tenant.OrganizationRepository;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Organization sign-up and login. */
@Service
public class AuthService {

    private final OrganizationRepository organizations;
    private final AssistantRepository assistants;
    private final AssistantTokenGenerator tokenGenerator;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    /** Compared against when the email is unknown, so both failure paths cost one bcrypt check. */
    private final String timingDummyHash;

    public AuthService(OrganizationRepository organizations, AssistantRepository assistants,
                       AssistantTokenGenerator tokenGenerator, PasswordEncoder passwordEncoder,
                       JwtService jwtService) {
        this.organizations = organizations;
        this.assistants = assistants;
        this.tokenGenerator = tokenGenerator;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.timingDummyHash = passwordEncoder.encode("timing-equalisation-dummy-password");
    }

    /** Creates the organization and its default assistant (with a fresh random token) atomically. */
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String email = normalizeEmail(request.email());
        if (organizations.existsByEmail(email)) {
            throw emailTaken();
        }
        Organization organization;
        try {
            organization = organizations.saveAndFlush(new Organization(
                request.organizationName().trim(), email, passwordEncoder.encode(request.password())));
        } catch (DataIntegrityViolationException e) {
            throw emailTaken(); // lost a race with a concurrent sign-up for the same email
        }
        assistants.save(new Assistant(organization.getId(), tokenGenerator.newToken()));
        return toResponse(organization);
    }

    @Transactional(readOnly = true)
    public AuthResponse login(LoginRequest request) {
        Optional<Organization> organization = organizations.findByEmail(normalizeEmail(request.email()));
        if (organization.isEmpty()) {
            passwordEncoder.matches(request.password(), timingDummyHash);
            throw invalidCredentials();
        }
        if (!passwordEncoder.matches(request.password(), organization.get().getPasswordHash())) {
            throw invalidCredentials();
        }
        return toResponse(organization.get());
    }

    private AuthResponse toResponse(Organization organization) {
        JwtService.IssuedToken token = jwtService.issue(organization);
        return new AuthResponse(token.value(), "Bearer", token.expiresAt(),
            new OrganizationSummary(organization.getId(), organization.getName(), organization.getEmail()));
    }

    static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException emailTaken() {
        return ApiException.conflict("EMAIL_ALREADY_REGISTERED",
            "An organization with this email is already registered.");
    }

    /** Same response for unknown email and wrong password: don't reveal which accounts exist. */
    private static ApiException invalidCredentials() {
        return ApiException.unauthorized("INVALID_CREDENTIALS", "Email or password is incorrect.");
    }
}
