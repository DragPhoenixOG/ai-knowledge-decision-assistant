package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Safety net so no document stays PROCESSING forever: if the server stops mid-upload, the
 * document is marked FAILED once its processing started longer ago than
 * {@code app.knowledge-base.stale-processing-after}. It can then be retried.
 */
@Component
public class StaleProcessingSweeper {

    private static final Logger log = LoggerFactory.getLogger(StaleProcessingSweeper.class);
    static final String REASON = "Processing was interrupted (the server restarted). Retry to process it again.";

    private final DocumentRepository documents;
    private final Duration staleAfter;

    public StaleProcessingSweeper(DocumentRepository documents, AppProperties props) {
        this.documents = documents;
        this.staleAfter = props.knowledgeBase().staleProcessingAfter();
    }

    @Scheduled(initialDelayString = "PT30S", fixedDelayString = "PT5M")
    @Transactional
    public void failStaleDocuments() {
        int failed = documents.failStaleProcessing(Instant.now().minus(staleAfter), REASON);
        if (failed > 0) {
            log.warn("Marked {} document(s) stuck in PROCESSING as FAILED", failed);
        }
    }
}
