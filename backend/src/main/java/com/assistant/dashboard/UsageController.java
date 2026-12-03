package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.pipeline.UsageService;
import com.assistant.pipeline.UsageService.Usage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Usage page: question counts, a 14-day series, and the latest questions. Org from the JWT only. */
@RestController
@RequestMapping("/api/dashboard/usage")
public class UsageController {

    private final UsageService usage;

    public UsageController(UsageService usage) {
        this.usage = usage;
    }

    @GetMapping
    public Usage get(@AuthenticationPrincipal OrgPrincipal principal) {
        return usage.forOrganization(principal.organizationId());
    }
}
