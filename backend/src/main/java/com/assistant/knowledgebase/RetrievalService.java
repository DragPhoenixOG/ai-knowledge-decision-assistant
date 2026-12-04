package com.assistant.knowledgebase;

import com.assistant.config.AppProperties;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Hybrid retrieval over one organization's chunks.
 *
 * <ol>
 *   <li>Embed the question with the same model as the chunks.</li>
 *   <li>Vector similarity: pgvector cosine distance ({@code <=>}), turned into a similarity
 *       ({@code 1 - distance}).</li>
 *   <li>Keyword relevance: Postgres full-text search. The question goes through
 *       {@code plainto_tsquery} (stemming, stop words), and its terms are then OR-ed instead
 *       of AND-ed, so a chunk matching some of the terms still scores. Ranked with
 *       {@code ts_rank_cd(..., 32)}, which scales the rank into [0, 1).</li>
 *   <li>Hybrid score = 0.7 × vector + 0.3 × keyword (configurable); top-k (default 5).</li>
 *   <li>If the best score is below the minimum (by default the embedding model's, e.g. 0.20 for
 *       Titan), the result is flagged as not relevant, and the pipeline answers "not in the
 *       knowledge base".</li>
 * </ol>
 *
 * <p><b>Tenant isolation is enforced inside the SQL</b>: the {@code WHERE} clause filters both
 * {@code chunks.organization_id} and {@code documents.organization_id}, so another
 * organization's rows are never read, let alone returned. Nothing is filtered afterwards in
 * Java. Only READY documents are searched.
 *
 * <p>Every chunk of the organization is scored (no approximate index): an organization holds at
 * most 10 documents x 20 pages, so this exact scan is fast and never misses a match.
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    static final String SEARCH_SQL = """
        WITH query AS (
            SELECT CAST(:embedding AS vector) AS embedding,
                   to_tsquery('english',
                       replace(plainto_tsquery('english', :question)::text, ' & ', ' | ')) AS terms
        ),
        scored AS (
            SELECT c.id, c.document_id, d.filename, c.page_number, c.chunk_text,
                   1 - (c.embedding <=> query.embedding)       AS vector_score,
                   ts_rank_cd(c.text_search, query.terms, 32)  AS keyword_score
              FROM chunks c
              JOIN documents d ON d.id = c.document_id
             CROSS JOIN query
             WHERE c.organization_id = :organizationId
               AND d.organization_id = :organizationId
               AND d.status = 'READY'
        )
        SELECT id, document_id, filename, page_number, chunk_text, vector_score, keyword_score,
               :vectorWeight * vector_score + :keywordWeight * keyword_score AS score
          FROM scored
         ORDER BY score DESC, id
         LIMIT :topK
        """;

    /** Earlier questions added to a follow-up's search; more would drown out the new question. */
    static final int FOLLOW_UP_CONTEXT_QUESTIONS = 2;

    private final EmbeddingClient embeddingClient;
    private final NamedParameterJdbcTemplate jdbc;
    private final AppProperties.Retrieval settings;
    private final double minScore;

    public RetrievalService(EmbeddingClient embeddingClient, NamedParameterJdbcTemplate jdbc, AppProperties props) {
        this.embeddingClient = embeddingClient;
        this.jdbc = jdbc;
        this.settings = props.retrieval();
        // Each embedding model has its own similarity range, so the threshold defaults per model.
        this.minScore = settings.minScore() != null ? settings.minScore() : embeddingClient.defaultMinScore();
        log.info("Retrieval: top {} chunks, \"not in the knowledge base\" below a score of {}{}", settings.topK(),
            minScore, settings.minScore() != null ? " (RETRIEVAL_MIN_SCORE)" : " (embedding model default)");
    }

    public RetrievalResult search(UUID organizationId, String question) {
        float[] queryEmbedding = embeddingClient.embedQuery(question).vector();

        MapSqlParameterSource params = new MapSqlParameterSource()
            .addValue("organizationId", organizationId)
            .addValue("embedding", toVectorLiteral(queryEmbedding))
            .addValue("question", question)
            .addValue("vectorWeight", settings.vectorWeight())
            .addValue("keywordWeight", settings.keywordWeight())
            .addValue("topK", settings.topK());

        List<RetrievedChunk> chunks = jdbc.query(SEARCH_SQL, params, (rs, i) -> new RetrievedChunk(
            rs.getObject("id", UUID.class),
            rs.getObject("document_id", UUID.class),
            rs.getString("filename"),
            rs.getInt("page_number"),
            rs.getString("chunk_text"),
            rs.getDouble("vector_score"),
            rs.getDouble("keyword_score"),
            rs.getDouble("score")));

        double topScore = chunks.isEmpty() ? 0 : chunks.get(0).score();
        boolean relevant = !chunks.isEmpty() && topScore >= minScore;
        log.debug("Retrieval for org {}: {} candidates, top score {} (min {}), relevant={}",
            organizationId, chunks.size(), topScore, minScore, relevant);
        return new RetrievalResult(chunks, relevant, topScore, minScore);
    }

    /**
     * Retrieval for a question asked after earlier ones in a chat. A follow-up such as "what do
     * they do?" means little on its own, so it is searched twice: alone, and after the visitor's
     * last {@value #FOLLOW_UP_CONTEXT_QUESTIONS} earlier questions. Each chunk keeps the better of
     * its two scores, and the top-k of the union is returned. A question on a new topic still
     * finds its chunks through the first search; a follow-up finds them through the second.
     *
     * @param earlierQuestions the visitor's earlier questions, oldest first; empty for a first question
     */
    public RetrievalResult search(UUID organizationId, String question, List<String> earlierQuestions) {
        RetrievalResult alone = search(organizationId, question);
        if (earlierQuestions.isEmpty()) {
            return alone;
        }
        List<String> recent = earlierQuestions.subList(
            Math.max(0, earlierQuestions.size() - FOLLOW_UP_CONTEXT_QUESTIONS), earlierQuestions.size());
        RetrievalResult inContext = search(organizationId, String.join("\n", recent) + "\n" + question);

        Map<UUID, RetrievedChunk> best = new LinkedHashMap<>();
        Stream.concat(alone.candidates().stream(), inContext.candidates().stream())
            .forEach(chunk -> best.merge(chunk.chunkId(), chunk, (a, b) -> a.score() >= b.score() ? a : b));
        List<RetrievedChunk> chunks = best.values().stream()
            .sorted(Comparator.comparingDouble(RetrievedChunk::score).reversed()
                .thenComparing(RetrievedChunk::chunkId))
            .limit(settings.topK())
            .toList();
        double topScore = chunks.isEmpty() ? 0 : chunks.get(0).score();
        boolean relevant = !chunks.isEmpty() && topScore >= minScore;
        log.debug("Follow-up retrieval for org {}: top score {} alone, {} in context, relevant={}",
            organizationId, alone.topScore(), inContext.topScore(), relevant);
        return new RetrievalResult(chunks, relevant, topScore, minScore);
    }

    /** pgvector's text input format: {@code [0.1,0.2,...]}. */
    static String toVectorLiteral(float[] vector) {
        StringBuilder literal = new StringBuilder(vector.length * 12).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(vector[i]);
        }
        return literal.append(']').toString();
    }
}
