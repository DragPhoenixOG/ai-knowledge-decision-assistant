package com.assistant.pipeline;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.pipeline.AskDtos.Reference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the citations in a model's answer into numbered references.
 *
 * <p>The model cites each statement with the full source label, e.g.
 * {@code (Booking_and_Cancellation_Policy.pdf — Page 2)}: an exact, checkable format. Each label
 * is replaced by a short marker such as {@code [1]}, numbered in order of first mention, and the
 * references list says which page each number stands for and where to open it.
 *
 * <p>Only pages that were retrieved for this question can become references, so a citation the
 * model invented never reaches the visitor as a source. Matching tolerates the usual variations
 * ({@code —}, {@code –} or {@code -}; "Page", "Pages" or "p.").
 */
final class Citations {

    /** Used when the model cited nothing recognisable: the best-ranked pages it was given. */
    private static final int FALLBACK_REFERENCES = 3;

    /** A group of markers in parentheses, e.g. "([1], [2])", which becomes "[1][2]". */
    private static final Pattern MARKER_GROUP =
        Pattern.compile("\\(\\s*((?:\\[\\d+]\\s*(?:[,;&]|\\band\\b)?\\s*)+)\\)");
    private static final Pattern MARKER = Pattern.compile("\\[\\d+]");
    private static final Pattern MARKER_SEPARATOR = Pattern.compile("(\\[\\d+])\\s*[,;]\\s*(?=\\[\\d+])");
    private static final Pattern REPEATED_MARKER = Pattern.compile("(\\[\\d+])(?:\\s*\\1)+");

    /** One retrieved page that an answer may cite. */
    record Page(UUID documentId, String document, int page) {
    }

    /** The answer with numbered markers, and what each number refers to. */
    record Cited(String answer, List<Reference> references) {
    }

    private Citations() {
    }

    /**
     * @param link the URL that opens a page, e.g. the PDF at {@code #page=N}
     */
    static Cited cite(String answer, List<RetrievedChunk> chunks, Function<Page, String> link) {
        return cite(answer, chunks, link, true);
    }

    /**
     * For an answer still being written: the same markers and numbers as {@link #cite} gives the
     * finished answer, but only the pages cited so far, and no fallback list before the first one.
     */
    static Cited citeSoFar(String answer, List<RetrievedChunk> chunks, Function<Page, String> link) {
        return cite(answer, chunks, link, false);
    }

    private static Cited cite(String answer, List<RetrievedChunk> chunks, Function<Page, String> link,
                              boolean fallback) {
        List<Page> pages = distinctPages(chunks);
        List<Match> matches = new ArrayList<>();
        for (Page page : pages) {
            Matcher m = pattern(page).matcher(answer);
            while (m.find()) {
                matches.add(new Match(m.start(), m.end(), page));
            }
        }
        if (matches.isEmpty()) {
            List<Reference> best = new ArrayList<>();
            if (fallback) {
                for (Page page : pages.subList(0, Math.min(FALLBACK_REFERENCES, pages.size()))) {
                    best.add(reference(best.size() + 1, page, link));
                }
            }
            return new Cited(answer, List.copyOf(best));
        }

        matches.sort(Comparator.comparingInt(Match::start).thenComparing(Comparator.comparingInt(Match::end).reversed()));
        Map<Page, Integer> numbers = new LinkedHashMap<>();
        StringBuilder text = new StringBuilder(answer.length());
        int position = 0;
        for (Match match : matches) {
            if (match.start() < position) {
                continue;
            }
            int number = numbers.computeIfAbsent(match.page(), p -> numbers.size() + 1);
            text.append(answer, position, match.start()).append('[').append(number).append(']');
            position = match.end();
        }
        text.append(answer, position, answer.length());

        List<Reference> references = new ArrayList<>();
        numbers.forEach((page, number) -> references.add(reference(number, page, link)));
        return new Cited(tidy(text.toString()), List.copyOf(references));
    }

    /** "statement ([1], [2])." becomes "statement [1][2]."; repeats of a marker are dropped. */
    static String tidy(String text) {
        Matcher group = MARKER_GROUP.matcher(text);
        StringBuilder out = new StringBuilder();
        while (group.find()) {
            Set<String> markers = new LinkedHashSet<>();
            Matcher marker = MARKER.matcher(group.group(1));
            while (marker.find()) {
                markers.add(marker.group());
            }
            group.appendReplacement(out, Matcher.quoteReplacement(String.join("", markers)));
        }
        group.appendTail(out);
        String joined = MARKER_SEPARATOR.matcher(out).replaceAll("$1");
        return REPEATED_MARKER.matcher(joined).replaceAll("$1");
    }

    /** A readable document name: "Booking_and_Cancellation_Policy.pdf" is "Booking and Cancellation Policy". */
    static String title(String document) {
        String name = document.replaceFirst("(?i)\\.pdf$", "").replace('_', ' ').replaceAll("\\s+", " ").strip();
        return name.isEmpty() ? document : name;
    }

    private static Reference reference(int number, Page page, Function<Page, String> link) {
        return new Reference(number, page.document(), title(page.document()), page.page(), link.apply(page));
    }

    private static List<Page> distinctPages(List<RetrievedChunk> chunks) {
        Map<String, Page> pages = new LinkedHashMap<>();
        for (RetrievedChunk chunk : chunks) {
            pages.putIfAbsent(chunk.documentName().toLowerCase(Locale.ROOT) + "#" + chunk.pageNumber(),
                new Page(chunk.documentId(), chunk.documentName(), chunk.pageNumber()));
        }
        return List.copyOf(pages.values());
    }

    private static Pattern pattern(Page page) {
        return Pattern.compile(Pattern.quote(page.document()) + "\\s*[—–,-]?\\s*(?:pages?|p\\.)\\s*"
            + page.page() + "(?!\\d)", Pattern.CASE_INSENSITIVE);
    }

    private record Match(int start, int end, Page page) {
    }
}
