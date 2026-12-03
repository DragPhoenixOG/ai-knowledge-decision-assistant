package com.assistant.knowledgebase;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Chunk persistence. Every method takes the organization id explicitly; similarity
 * search (native pgvector SQL) is added with the retrieval service.
 */
public interface ChunkRepository extends JpaRepository<Chunk, UUID> {

    List<Chunk> findAllByOrganizationIdAndDocumentIdOrderByChunkIndex(UUID organizationId, UUID documentId);

    long countByOrganizationIdAndDocumentId(UUID organizationId, UUID documentId);

    long countByOrganizationId(UUID organizationId);

    @Query("""
        select c.documentId as documentId, count(c) as chunkCount
          from Chunk c
         where c.organizationId = :organizationId
         group by c.documentId""")
    List<DocumentChunkCount> countChunksPerDocument(@Param("organizationId") UUID organizationId);

    @Modifying
    @Query("delete from Chunk c where c.organizationId = :organizationId and c.documentId = :documentId")
    int deleteByOrganizationIdAndDocumentId(@Param("organizationId") UUID organizationId,
                                            @Param("documentId") UUID documentId);

    interface DocumentChunkCount {
        UUID getDocumentId();

        long getChunkCount();
    }
}
