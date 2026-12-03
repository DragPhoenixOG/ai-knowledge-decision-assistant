package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.common.ApiException;
import com.assistant.tenant.Organization;
import com.assistant.tenant.OrganizationRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dashboard "Account" section. Like every dashboard endpoint, the organization comes only
 * from the authenticated principal (the JWT), never from request input.
 */
@RestController
@RequestMapping("/api/dashboard")
public class AccountController {

    private final OrganizationRepository organizations;

    public AccountController(OrganizationRepository organizations) {
        this.organizations = organizations;
    }

    @GetMapping("/me")
    public AccountResponse me(@AuthenticationPrincipal OrgPrincipal principal) {
        Organization org = organizations.findById(principal.organizationId())
            .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "This organization no longer exists."));
        return new AccountResponse(org.getId(), org.getName(), org.getEmail(), org.getCreatedAt());
    }

    public record AccountResponse(UUID id, String name, String email, Instant createdAt) {
    }
}
