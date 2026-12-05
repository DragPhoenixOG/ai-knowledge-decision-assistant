package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.pipeline.UsageService;
import com.assistant.pipeline.UsageService.QuestionFilter;
import com.assistant.pipeline.UsageService.Usage;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Usage page: question counts, a 14-day series, and the latest questions, optionally only the
 * answered or only the unanswered ones ({@code ?questions=UNANSWERED&limit=40}). Org from the JWT only.
 */
@RestController
@RequestMapping("/api/dashboard/usage")
public class UsageController {

    private final UsageService usage;

    public UsageController(UsageService usage) {
        this.usage = usage;
    }

    @GetMapping
    public Usage get(@AuthenticationPrincipal OrgPrincipal principal,
                     @RequestParam(defaultValue = "ALL") QuestionFilter questions,
                     @RequestParam(defaultValue = "" + UsageService.DEFAULT_QUESTIONS) int limit) {
        return usage.forOrganization(principal.organizationId(), questions, limit);
    }
}
