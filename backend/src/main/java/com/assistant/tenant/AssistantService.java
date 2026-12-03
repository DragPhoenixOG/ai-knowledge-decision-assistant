package com.assistant.tenant;

import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.util.HtmlUtils;

/**
 * Organization assistants: the public token, the links/embed code built from it, rotation,
 * and resolving a visitor's token back to its organization.
 */
@Service
public class AssistantService {

    /** Same response for "never existed" and "rotated away": nothing to learn by probing. */
    public static final String INVALID_TOKEN_MESSAGE =
        "This assistant link is not valid. It may have been replaced; ask the site owner for the current link.";

    private final AssistantRepository assistants;
    private final OrganizationRepository organizations;
    private final AssistantTokenGenerator tokenGenerator;
    private final AppProperties props;

    public AssistantService(AssistantRepository assistants, OrganizationRepository organizations,
                            AssistantTokenGenerator tokenGenerator, AppProperties props) {
        this.assistants = assistants;
        this.organizations = organizations;
        this.tokenGenerator = tokenGenerator;
        this.props = props;
    }

    @Transactional(readOnly = true)
    public AssistantView getForOrganization(UUID organizationId) {
        return toView(findOwn(organizationId), organizationName(organizationId));
    }

    /**
     * Replaces the token in place. The old token stops resolving as soon as this commits:
     * every visitor request looks the token up afresh (no caching).
     */
    @Transactional
    public AssistantView regenerate(UUID organizationId) {
        Assistant assistant = findOwn(organizationId);
        assistant.rotateToken(tokenGenerator.newToken());
        assistants.flush();
        return toView(assistant, organizationName(organizationId));
    }

    /** Looks up a visitor-supplied token; empty if it is missing, unknown or rotated away. */
    @Transactional(readOnly = true)
    public Optional<ResolvedAssistant> resolve(String token) {
        if (!StringUtils.hasText(token) || token.length() > 64) {
            return Optional.empty();
        }
        return assistants.findByToken(token.strip())
            .map(a -> new ResolvedAssistant(a.getId(), a.getOrganizationId(), organizationName(a.getOrganizationId())));
    }

    /** Like {@link #resolve} but throws the generic 401 used by every public endpoint. */
    public ResolvedAssistant resolveOrThrow(String token) {
        return resolve(token).orElseThrow(() -> ApiException.unauthorized("INVALID_ASSISTANT_TOKEN", INVALID_TOKEN_MESSAGE));
    }

    private Assistant findOwn(UUID organizationId) {
        return assistants.findByOrganizationId(organizationId)
            .orElseThrow(() -> ApiException.notFound("ASSISTANT_NOT_FOUND", "This organization has no assistant."));
    }

    private String organizationName(UUID organizationId) {
        return organizations.findById(organizationId).map(Organization::getName).orElse("");
    }

    private AssistantView toView(Assistant assistant, String organizationName) {
        String token = assistant.getToken();
        String publicUrl = props.normalizedBaseUrl() + "/assistant/" + token;
        String widgetUrl = props.normalizedApiBaseUrl() + "/widget.js";
        String scriptEmbed = "<script src=\"" + HtmlUtils.htmlEscape(widgetUrl) + "\" data-assistant-token=\""
            + HtmlUtils.htmlEscape(token) + "\" async></script>";
        String iframeEmbed = "<iframe src=\"" + HtmlUtils.htmlEscape(publicUrl) + "\" title=\""
            + HtmlUtils.htmlEscape(organizationName + " assistant") + "\" width=\"400\" height=\"600\""
            + " style=\"border:0;border-radius:12px\" loading=\"lazy\"></iframe>";
        return new AssistantView(token, publicUrl, widgetUrl, new Embed(scriptEmbed, iframeEmbed),
            assistant.getCreatedAt(), assistant.getRegeneratedAt());
    }

    public record AssistantView(String token, String publicUrl, String widgetScriptUrl, Embed embed,
                                Instant createdAt, Instant regeneratedAt) {
    }

    /** Ready-to-paste snippets: a floating chat widget, or the standalone page in an iframe. */
    public record Embed(String script, String iframe) {
    }
}
