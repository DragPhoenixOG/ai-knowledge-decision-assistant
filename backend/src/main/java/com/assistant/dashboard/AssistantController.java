package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.tenant.AssistantService;
import com.assistant.tenant.AssistantService.AssistantView;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The organization's assistant: token, public URL, embed code, token rotation. */
@RestController
@RequestMapping("/api/dashboard/assistant")
public class AssistantController {

    private final AssistantService assistantService;

    public AssistantController(AssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @GetMapping
    public AssistantView get(@AuthenticationPrincipal OrgPrincipal principal) {
        return assistantService.getForOrganization(principal.organizationId());
    }

    /** Issues a new token; the old one stops working immediately (embed code must be updated). */
    @PostMapping("/regenerate")
    public AssistantView regenerate(@AuthenticationPrincipal OrgPrincipal principal) {
        return assistantService.regenerate(principal.organizationId());
    }
}
