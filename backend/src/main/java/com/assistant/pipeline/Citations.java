package com.assistant.pipeline;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.AskDtos.Reference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Builds an answer's references from the citations it actually contains.
 *
 * <p>Only pages that were retrieved for this question can become references, so a citation
 * the model invented never reaches the visitor as a source chip. Matching tolerates the usual
 * variations ({@code —}, {@code –} or {@code -}; "Page" or "p.").
 */
final class Citations {

    /** Used when the model cited nothing recognisable: the best-ranked pages it was given. */
    private static final int FALLBACK_REFERENCES = 3;

    private Citations() {
    }

    static List<Reference> referencesFor(String answer, List<RetrievedChunk> chunks) {
        Map<Reference, Integer> firstMention = new LinkedHashMap<>();
        for (Reference page : distinctPages(chunks)) {
            Matcher m = pattern(page).matcher(answer);
            if (m.find()) {
                firstMention.put(page, m.start());
            }
        }
        if (firstMention.isEmpty()) {
            return distinctPages(chunks).stream().limit(FALLBACK_REFERENCES).toList();
        }
        List<Map.Entry<Reference, Integer>> cited = new ArrayList<>(firstMention.entrySet());
        cited.sort(Map.Entry.comparingByValue(Comparator.naturalOrder()));
        return cited.stream().map(Map.Entry::getKey).toList();
    }

    private static List<Reference> distinctPages(List<RetrievedChunk> chunks) {
        return chunks.stream().map(c -> new Reference(c.documentName(), c.pageNumber())).distinct().toList();
    }

    private static Pattern pattern(Reference page) {
        return Pattern.compile(Pattern.quote(page.document()) + "\\s*[—–,-]?\\s*(?:page|p\\.)\\s*"
            + page.page() + "(?!\\d)", Pattern.CASE_INSENSITIVE);
    }
}
