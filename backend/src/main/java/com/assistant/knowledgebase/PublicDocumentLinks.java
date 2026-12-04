package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Builds the public links that open a cited document at its page. They go through the
 * assistant token, as every visitor-facing call does, so replacing an assistant's link also
 * retires the document links its answers handed out.
 */
@Component
public class PublicDocumentLinks {

    private final String apiBaseUrl;

    public PublicDocumentLinks(AppProperties props) {
        this.apiBaseUrl = props.normalizedApiBaseUrl();
    }

    /** E.g. {@code http://localhost:8080/api/public/assistants/ast_…/documents/{id}#page=2}. */
    public String pageUrl(String assistantToken, UUID documentId, int page) {
        return apiBaseUrl + "/api/public/assistants/" + URLEncoder.encode(assistantToken, StandardCharsets.UTF_8)
            + "/documents/" + documentId + "#page=" + page;
    }
}
