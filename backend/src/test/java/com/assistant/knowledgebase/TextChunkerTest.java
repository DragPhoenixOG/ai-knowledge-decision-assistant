package com.assistant.knowledgebase;

import static org.assertj.core.api.Assertions.assertThat;

import com.assistant.knowledgebase.TextChunker.TextChunk;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Chunking rules, with the production defaults: target 400, min 300, max 500, 15% overlap. */
class TextChunkerTest {

    private final TextChunker chunker = new TextChunker(new TextChunker.Settings(400, 300, 500, 0.15));

    @Test
    void longPageBecomesBoundedOverlappingChunksSplitOnSentenceBoundaries() {
        // 4 paragraphs x 25 sentences of ~22 tokens each: ~2,200 tokens on one page.
        String page = IntStream.range(0, 4)
            .mapToObj(p -> IntStream.range(0, 25)
                .mapToObj(s -> sentence(p * 25 + s))
                .collect(Collectors.joining(" ")))
            .collect(Collectors.joining("\n\n"));

        List<TextChunk> chunks = chunker.chunk(List.of(new PageText(1, page)));

        assertThat(chunks).hasSizeGreaterThan(4);
        for (int i = 0; i < chunks.size(); i++) {
            TextChunk chunk = chunks.get(i);
            assertThat(chunk.estimatedTokens()).isLessThanOrEqualTo(500);
            if (i < chunks.size() - 1) {
                assertThat(chunk.estimatedTokens()).isGreaterThanOrEqualTo(300);
            }
            assertThat(chunk.text()).startsWith("Sentence ").endsWith(".");
        }
        // Each chunk repeats the previous chunk's last sentence (overlap), but not most of it.
        for (int i = 1; i < chunks.size(); i++) {
            String previous = chunks.get(i - 1).text();
            String lastSentence = previous.substring(previous.lastIndexOf("Sentence "));
            assertThat(chunks.get(i).text()).contains(lastSentence);
            assertThat(chunks.get(i).text()).doesNotContain(previous.substring(0, previous.length() / 2));
        }
        // Nothing is lost.
        String all = chunks.stream().map(TextChunk::text).collect(Collectors.joining(" "));
        IntStream.range(0, 100).forEach(n -> assertThat(all).contains(sentence(n)));
    }

    @Test
    void chunksNeverSpanPagesAndKeepTheirPageNumber() {
        List<PageText> pages = List.of(
            new PageText(1, "Alpha rules apply to undergraduates. Alpha forms are due in May."),
            new PageText(2, "   \n  "),                       // page with no extractable text
            new PageText(3, "Gamma rules apply to staff. Gamma forms are due in June."));

        List<TextChunk> chunks = chunker.chunk(pages);

        assertThat(chunks).extracting(TextChunk::pageNumber).containsExactly(1, 3);
        assertThat(chunks.get(0).text()).contains("Alpha").doesNotContain("Gamma");
        assertThat(chunks.get(1).text()).contains("Gamma").doesNotContain("Alpha");
    }

    @Test
    void sentenceTooLongForAChunkIsSplitAtWordBoundaries() {
        List<String> words = new ArrayList<>();
        IntStream.range(0, 600).forEach(i -> words.add("word" + i));   // ~4,000 chars, no punctuation
        String runOn = String.join(" ", words);

        List<TextChunk> chunks = chunker.chunk(List.of(new PageText(1, runOn)));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks).allSatisfy(c -> assertThat(c.estimatedTokens()).isLessThanOrEqualTo(500));
        String all = chunks.stream().map(TextChunk::text).collect(Collectors.joining(" "));
        assertThat(all).contains("word0 ").contains(" word599");
    }

    private static String sentence(int n) {
        return "Sentence " + n + " explains rule " + n + " of the scholarship policy in enough detail to test.";
    }
}
