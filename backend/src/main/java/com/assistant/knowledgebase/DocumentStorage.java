package com.assistant.knowledgebase;

import java.io.IOException;
import java.util.UUID;

/**
 * Where uploaded PDFs are kept. The local-disk implementation is enough for this
 * assignment; an S3 implementation would replace it in production without touching callers.
 */
public interface DocumentStorage {

    void store(UUID organizationId, UUID documentId, byte[] content) throws IOException;

    /** Deletes the stored file; does nothing if it is already gone. */
    void delete(UUID organizationId, UUID documentId) throws IOException;

    boolean exists(UUID organizationId, UUID documentId);

    /** The stored PDF. */
    byte[] read(UUID organizationId, UUID documentId) throws IOException;
}
