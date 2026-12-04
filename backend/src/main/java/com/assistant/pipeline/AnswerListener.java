package com.assistant.pipeline;

import com.assistant.pipeline.AskDtos.Reference;
import java.util.List;

/** Receives an answer while it is being written, for streaming it to the visitor. */
@FunctionalInterface
public interface AnswerListener {

    /**
     * The answer so far, as the visitor should see it: citation labels are already numbered
     * markers such as [1], and {@code references} lists the pages cited so far. Each call
     * replaces the previous text. The final answer comes as the pipeline's response.
     *
     * <p>Must not throw: a visitor who has gone away is the listener's business.
     */
    void answerSoFar(String text, List<Reference> references);
}
