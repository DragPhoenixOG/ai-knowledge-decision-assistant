package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Splits page text into retrieval chunks.
 *
 * <p>Strategy:
 * <ul>
 *   <li><b>Page-bounded.</b> A chunk never spans two pages, so every chunk (and every
 *       citation) carries one exact page number.</li>
 *   <li><b>Sentence units.</b> Text is split into paragraphs (blank lines) and then into
 *       sentences ({@link BreakIterator}). Chunks are built from whole sentences; only a
 *       single sentence too long to fit in a chunk is split, at word boundaries.</li>
 *   <li><b>Size.</b> Sentences are added until the chunk reaches the target size
 *       (default 400 tokens), never exceeding the maximum (500). Once a chunk has the
 *       minimum size (300), it also ends at the next paragraph boundary.</li>
 *   <li><b>Overlap.</b> Each new chunk on a page starts with the last sentences of the
 *       previous one, about 15% of the target size, so a fact split across a boundary is
 *       still retrievable from one chunk.</li>
 *   <li><b>Small tails.</b> A leftover piece at the end of a page under a third of the
 *       minimum is appended to the previous chunk when that stays within the maximum.</li>
 * </ul>
 *
 * <p>Tokens are estimated as characters / 4 (a standard approximation for English); the
 * embedding model's exact count is stored once a chunk is embedded.
 */
@Component
public class TextChunker {

    public record Settings(int targetTokens, int minTokens, int maxTokens, double overlapRatio) {
    }

    public record TextChunk(int pageNumber, String text, int estimatedTokens) {
    }

    private record Unit(String text, int tokens, boolean paragraphStart) {
    }

    private final Settings settings;
    private final int overlapTokens;
    /** Longest single unit allowed; leaves room for the overlap within the maximum. */
    private final int maxUnitTokens;

    @Autowired
    public TextChunker(AppProperties props) {
        this(new Settings(props.chunking().targetTokens(), props.chunking().minTokens(),
            props.chunking().maxTokens(), props.chunking().overlapRatio()));
    }

    public TextChunker(Settings settings) {
        if (!(settings.minTokens() <= settings.targetTokens() && settings.targetTokens() <= settings.maxTokens())) {
            throw new IllegalArgumentException("Chunking requires min <= target <= max tokens: " + settings);
        }
        this.settings = settings;
        this.overlapTokens = (int) Math.round(settings.targetTokens() * settings.overlapRatio());
        this.maxUnitTokens = settings.maxTokens() - 2 * overlapTokens;
        if (maxUnitTokens < settings.targetTokens() / 4) {
            throw new IllegalArgumentException("Overlap ratio too large for the maximum chunk size: " + settings);
        }
    }

    public List<TextChunk> chunk(List<PageText> pages) {
        List<TextChunk> chunks = new ArrayList<>();
        for (PageText page : pages) {
            for (List<Unit> units : chunkPage(toUnits(page.text()))) {
                chunks.add(new TextChunk(page.pageNumber(), join(units), tokens(units)));
            }
        }
        return chunks;
    }

    static int estimateTokens(String text) {
        return Math.max(1, (int) Math.ceil(text.length() / 4.0));
    }

    // ------------------------------------------------------------------ packing

    private List<List<Unit>> chunkPage(List<Unit> units) {
        List<List<Unit>> chunks = new ArrayList<>();
        List<Unit> current = new ArrayList<>();
        int currentTokens = 0;
        int newUnits = 0;       // units in `current` that are not overlap
        int newTokens = 0;

        for (Unit unit : units) {
            int combined = currentTokens + unit.tokens();
            boolean mustSplit = combined > settings.maxTokens();
            boolean goodSplit = currentTokens >= settings.minTokens()
                && (combined > settings.targetTokens() || unit.paragraphStart());
            if (newUnits > 0 && (mustSplit || goodSplit)) {
                chunks.add(current);
                current = new ArrayList<>(overlapTail(current));
                currentTokens = tokens(current);
                newUnits = 0;
                newTokens = 0;
            }
            current.add(unit);
            currentTokens += unit.tokens();
            newUnits++;
            newTokens += unit.tokens();
        }

        if (newUnits > 0) {
            List<Unit> previous = chunks.isEmpty() ? null : chunks.get(chunks.size() - 1);
            if (previous != null && newTokens < settings.minTokens() / 3
                    && tokens(previous) + newTokens <= settings.maxTokens()) {
                previous.addAll(current.subList(current.size() - newUnits, current.size()));
            } else {
                chunks.add(current);
            }
        }
        return chunks;
    }

    /** Trailing sentences worth about {@code overlapTokens}, capped at twice that. */
    private List<Unit> overlapTail(List<Unit> chunk) {
        List<Unit> tail = new ArrayList<>();
        int sum = 0;
        for (int i = chunk.size() - 1; i >= 0 && sum < overlapTokens; i--) {
            Unit unit = chunk.get(i);
            if (sum + unit.tokens() > 2 * overlapTokens) {
                break;
            }
            tail.add(0, unit);
            sum += unit.tokens();
        }
        return tail;
    }

    // ------------------------------------------------------------------ splitting

    private List<Unit> toUnits(String pageText) {
        String normalized = pageText.replace("\r\n", "\n").replace('\r', '\n').replace(' ', ' ');
        List<Unit> units = new ArrayList<>();
        for (String paragraph : normalized.split("\\n\\s*\\n")) {
            String flat = paragraph
                .replaceAll("-\\n(?=\\p{L})", "-")      // keep hyphenated words joined
                .replaceAll("\\s*\\n\\s*", " ")         // unwrap hard line breaks
                .replaceAll("[ \\t\\x0B\\f]+", " ")
                .strip();
            if (flat.isEmpty()) {
                continue;
            }
            boolean first = true;
            for (String sentence : sentences(flat)) {
                for (String piece : splitOversized(sentence)) {
                    units.add(new Unit(piece, estimateTokens(piece), first));
                    first = false;
                }
            }
        }
        return units;
    }

    private static List<String> sentences(String text) {
        BreakIterator iterator = BreakIterator.getSentenceInstance(Locale.ENGLISH);
        iterator.setText(text);
        List<String> sentences = new ArrayList<>();
        int start = iterator.first();
        for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
            String sentence = text.substring(start, end).strip();
            if (!sentence.isEmpty()) {
                sentences.add(sentence);
            }
        }
        return sentences;
    }

    /** Splits a sentence longer than {@code maxUnitTokens} at word boundaries. */
    private List<String> splitOversized(String sentence) {
        if (estimateTokens(sentence) <= maxUnitTokens) {
            return List.of(sentence);
        }
        int pieceTokens = settings.targetTokens() / 2;
        List<String> pieces = new ArrayList<>();
        StringBuilder piece = new StringBuilder();
        for (String word : sentence.split(" ")) {
            if (piece.length() > 0 && estimateTokens(piece + " " + word) > pieceTokens) {
                pieces.add(piece.toString());
                piece.setLength(0);
            }
            if (piece.length() > 0) {
                piece.append(' ');
            }
            piece.append(word);
        }
        if (piece.length() > 0) {
            pieces.add(piece.toString());
        }
        return pieces;
    }

    private static String join(List<Unit> units) {
        StringBuilder text = new StringBuilder();
        for (Unit unit : units) {
            if (text.length() > 0) {
                text.append(unit.paragraphStart() ? "\n\n" : " ");
            }
            text.append(unit.text());
        }
        return text.toString();
    }

    private static int tokens(List<Unit> units) {
        return units.stream().mapToInt(Unit::tokens).sum();
    }
}
