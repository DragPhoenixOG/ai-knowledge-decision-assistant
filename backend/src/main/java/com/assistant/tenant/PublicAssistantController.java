package com.assistant.tenant;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Visitor-facing assistant info (no login): lets the widget and the standalone assistant
 * page show which organization they are talking to. Exposes nothing beyond the display name.
 */
@RestController
@RequestMapping("/api/public/assistants")
public class PublicAssistantController {

    private final AssistantService assistantService;

    public PublicAssistantController(AssistantService assistantService) {
        this.assistantService = assistantService;
    }

    @GetMapping("/{token}")
    public PublicAssistantInfo info(@PathVariable String token) {
        return new PublicAssistantInfo(assistantService.resolveOrThrow(token).organizationName());
    }

    public record PublicAssistantInfo(String organizationName) {
    }
}
