package com.assistant.dashboard;

import com.assistant.auth.OrgPrincipal;
import com.assistant.common.ApiException;
import com.assistant.config.AppProperties;
import com.assistant.knowledgebase.RetrievalResult;
import com.assistant.knowledgebase.RetrievalService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Shows what the assistant would retrieve for a question, with every score, for the
 * authenticated organization's knowledge base. For tuning the relevance threshold against
 * real documents and for demonstrating retrieval; it calls no LLM.
 */
@RestController
@RequestMapping("/api/dashboard/retrieval")
public class RetrievalPreviewController {

    private static final int EXCERPT_CHARS = 240;

    private final RetrievalService retrieval;
    private final AppProperties.Retrieval settings;

    public RetrievalPreviewController(RetrievalService retrieval, AppProperties props) {
        this.retrieval = retrieval;
        this.settings = props.retrieval();
    }

    @PostMapping("/preview")
    public Preview preview(@AuthenticationPrincipal OrgPrincipal principal, @RequestBody PreviewRequest request) {
        if (request == null || request.question() == null || request.question().isBlank()) {
            throw ApiException.badRequest("EMPTY_QUESTION", "Please type a question.");
        }
        RetrievalResult result = retrieval.search(principal.organizationId(), request.question().strip());
        List<Hit> hits = result.candidates().stream()
            .map(c -> new Hit(c.documentName(), c.pageNumber(), round(c.score()), round(c.vectorScore()),
                round(c.keywordScore()), excerpt(c.text())))
            .toList();
        return new Preview(request.question().strip(), result.relevant(), round(result.topScore()),
            result.minScore(), settings.vectorWeight(), settings.keywordWeight(), hits);
    }

    private static double round(double value) {
        return Math.round(value * 10_000) / 10_000.0;
    }

    private static String excerpt(String text) {
        String flat = text.replaceAll("\\s+", " ");
        return flat.length() <= EXCERPT_CHARS ? flat : flat.substring(0, EXCERPT_CHARS) + "…";
    }

    public record PreviewRequest(String question) {
    }

    public record Preview(String question, boolean relevant, double topScore, double minScore,
                          double vectorWeight, double keywordWeight, List<Hit> results) {
    }

    public record Hit(String document, int page, double score, double vectorScore, double keywordScore,
                      String excerpt) {
    }
}
