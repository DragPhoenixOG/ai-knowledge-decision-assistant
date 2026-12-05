package com.assistant.pipeline;

import com.assistant.knowledgebase.RetrievedChunk;
import com.assistant.llm.LlmClient;
import java.util.List;
import java.util.function.Function;

/**
 * One answer as it is being written, and what of it the visitor may see so far.
 *
 * <p>The model's raw text is collected piece by piece ({@link #append}). Nothing is shown until
 * the pipeline knows this answer will be used ({@link #open}): an answer started before the
 * decisions were known stays hidden, and is thrown away if decisions turn out to be needed.
 *
 * <p>What is shown is the raw text with:
 * <ul>
 *   <li>a leading {@code <think>} block removed, and nothing at all while it is still open;</li>
 *   <li>nothing while the text could still be {@link LlmClient#NOT_IN_KNOWLEDGE_BASE}: that reply
 *       becomes the standard "not in the knowledge base" message, never the marker itself;</li>
 *   <li>the marker removed after a partial answer, as in the final answer, and a trailing word
 *       that may be growing into it held back;</li>
 *   <li>an unfinished citation held back from its "(" until it closes, so a label never shows
 *       half-written. Complete labels become numbered markers ({@link Citations}).</li>
 * </ul>
 * The final answer, sent when the pipeline finishes, replaces this view, so any difference
 * lasts only until then.
 */
final class LiveAnswer {

    /** An unclosed "(" this far back is not a citation in progress; show it. */
    static final int MAX_HELD_CITATION = 160;
    /** At most this often: the visitor can't read faster, and each update resends the whole text. */
    static final long MIN_MILLIS_BETWEEN_UPDATES = 40;

    private static final String THINK_OPEN = "<think>";
    private static final String THINK_CLOSE = "</think>";

    private final List<RetrievedChunk> chunks;
    private final Function<Citations.Page, String> link;
    private final AnswerListener listener;
    private final StringBuilder raw = new StringBuilder();
    private boolean open;
    private String shown = "";
    private long shownAt;

    LiveAnswer(List<RetrievedChunk> chunks, Function<Citations.Page, String> link, AnswerListener listener) {
        this.chunks = chunks;
        this.link = link;
        this.listener = listener;
    }

    /** The next piece of the model's text. Called from the thread making the LLM call. */
    synchronized void append(String piece) {
        raw.append(piece);
        if (open && System.nanoTime() - shownAt >= MIN_MILLIS_BETWEEN_UPDATES * 1_000_000) {
            show();
        }
    }

    /** This answer will be used: show what has been written so far, and from now on as it grows. */
    synchronized void open() {
        open = true;
        show();
    }

    private void show() {
        String visible = visible(raw.toString());
        if (visible.isBlank()) {
            return;
        }
        Citations.Cited cited = Citations.citeSoFar(visible, chunks, link);
        if (cited.answer().equals(shown)) {
            return;
        }
        shown = cited.answer();
        shownAt = System.nanoTime();
        listener.answerSoFar(cited.answer(), cited.references());
    }

    /** The part of the model's text so far that is safe to show. */
    static String visible(String raw) {
        String text = raw.stripLeading();
        if (text.startsWith(THINK_OPEN)) {
            int end = text.indexOf(THINK_CLOSE);
            if (end < 0) {
                return "";
            }
            text = text.substring(end + THINK_CLOSE.length()).stripLeading();
        } else if (THINK_OPEN.startsWith(text)) {
            return "";
        }

        String marker = LlmClient.NOT_IN_KNOWLEDGE_BASE;
        if (text.startsWith(marker) || marker.startsWith(text)) {
            return "";
        }
        text = text.replace(marker, "");
        int wordStart = Math.max(text.lastIndexOf(' '), text.lastIndexOf('\n')) + 1;
        String lastWord = text.substring(wordStart);
        if (!lastWord.isEmpty() && marker.startsWith(lastWord)) {
            text = text.substring(0, wordStart);
        }

        int bracket = text.lastIndexOf('(');
        if (bracket >= 0 && text.indexOf(')', bracket) < 0 && text.length() - bracket <= MAX_HELD_CITATION) {
            text = text.substring(0, bracket);
        }
        return text;
    }
}
